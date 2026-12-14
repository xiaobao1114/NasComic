#!/usr/bin/env python3
"""NasComic — Lightweight, lossless self-hosted comic & manga server.

Features:
- Lossless original-image streaming for CBZ / ZIP / EPUB / PDF
- SSD cover thumbnail cache + Stale-While-Revalidate (SWR) index snapshot
- SQLite WAL persistent reading progress, likes, favorites, and custom tags
- Multi-library configuration via config.yaml or zero-config NASCOMIC_COMIC_DIR
- Per-library read-only protection (403 on delete attempts)
- Optional Token authentication with private-LAN bypass
- Built-in dark-mode responsive Web UI & optional Android OTA update hosting
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import html
import http.cookies
import http.server
import io
import ipaddress
import json
import mimetypes
import os
import posixpath
import queue
import re
import socketserver
import sqlite3
import threading
import time
import urllib.parse
import xml.etree.ElementTree as ET
import zipfile
from collections import Counter, OrderedDict
from datetime import datetime

from PIL import Image, ImageOps

try:
    import yaml
except ImportError:
    yaml = None

try:
    import pymupdf  # PyMuPDF >= 1.24
except ImportError:
    try:
        import fitz as pymupdf  # Fallback older PyMuPDF
    except ImportError:
        pymupdf = None


# ---------------------------------------------------------------------------
# Constants & Defaults
# ---------------------------------------------------------------------------
ZIP_EXTS = (".cbz", ".zip", ".epub")
COMIC_EXTS = (".cbz", ".zip", ".epub", ".pdf")
IMAGE_EXTS = (".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".avif")
IMAGE_MIME = {
    ".jpg": "image/jpeg",
    ".jpeg": "image/jpeg",
    ".png": "image/png",
    ".webp": "image/webp",
    ".gif": "image/gif",
    ".bmp": "image/bmp",
    ".avif": "image/avif",
}
JUNK_FILES = frozenset((".ds_store", "thumbs.db", "desktop.ini"))

# Crisp cover thumbnails (600px wide, q88, 4:4:4 subsampling=0)
THUMB_SALT = "v2:"
THUMB_MAX_WIDTH = 600
THUMB_QUALITY = 88
SCAN_CACHE_TTL = 300.0
PAGE_LIST_CACHE_MAX = 200
PDF_DOC_CACHE_MAX = 4
THUMB_KEY_RE = re.compile(r"^[0-9a-f]{16,64}$")
APK_SEMVER_RE = re.compile(r"^nas-?comic-v(\d+(?:\.\d+)*)\.apk$", re.I)

AUTH_COOKIE_NAME = "nascomic_token"
LEGACY_COOKIE_NAME = "nas_comic_token"

DEFAULT_TAG_CATALOG = ("精选", "待看", "神作", "重温")

DEFAULT_AUTO_TAGS: dict[str, list[str]] = {
    "全彩": ["全彩", "フルカラー", "full color", "full-color", "彩色"],
    "单行本": ["单行本", "單行本", "tankoubon", "vol.", "volume"],
    "合集": ["合集", "总集", "總集", "全集", "anthology", "collection", "omnibus"],
    "短篇": ["短篇", "短編", "oneshot", "one-shot"],
    "长篇": ["长篇", "長篇", "连载", "連載"],
    "完结": ["完结", "完結", "completed", "complete"],
    "汉化": ["汉化", "漢化", "中文", "chinese", "简体", "繁體", "繁体"],
    "画集": ["画集", "畫集", "artbook", "设定集", "插画集", "illustration"],
    "科幻": ["科幻", "sci-fi", "scifi", "赛博", "cyberpunk", "机甲", "mecha", "太空"],
    "悬疑": ["悬疑", "懸疑", "suspense", "mystery", "惊悚", "thriller"],
    "推理": ["推理", "侦探", "偵探", "detective"],
    "搞笑": ["搞笑", "喜剧", "喜劇", "comedy", "幽默", "日常搞笑"],
    "热血": ["热血", "熱血", "action", "战斗", "戰鬥", "少年", "shonen"],
    "日常": ["日常", "slice of life", "治愈", "治癒", "轻松"],
    "奇幻": ["奇幻", "fantasy", "魔法", "magic", "异世界", "異世界", "冒险", "冒險"],
    "历史": ["历史", "歷史", "historical", "战国", "三国", "时代剧"],
    "恋爱": ["恋爱", "戀愛", "romance", "爱情", "青春"],
    "校园": ["校园", "校園", "学园", "学園", "school"],
    "运动": ["运动", "運動", "sports", "篮球", "足球", "棒球", "排球"],
    "美食": ["美食", "料理", "cooking", "gourmet"],
    "经典": ["经典", "經典", "classic", "名作", "典藏"],
}

NON_AUTHOR_BRACKET_RE = re.compile(
    r"^(?:全彩.*|dl版|中文|chinese|简体.*|繁體.*|繁体.*|单行本|單行本|合集|全集|"
    r"汉化.*|漢化.*|完结|完結|完|全\d+[卷册话話]|\d+-\d+|digital|eng|english|raw|"
    r"扫图|掃圖|修正|重嵌|嵌字|润色|epub|pdf|cbz|zip|高清|hd)$",
    re.I,
)
BRACKET_SCAN_RE = re.compile(r"\[([^\[\]]+)\]|\(([^()]+)\)|【([^【】]+)】")
NATURAL_SPLIT_RE = re.compile(r"(\d+)")
IMG_SRC_RE = re.compile(r"""(?:src|xlink:href|href)\s*=\s*["']([^"']+)["']""", re.I)

# Runtime state populated by configure_runtime()
BASE_DIR = os.path.dirname(os.path.abspath(__file__))
HOST = "0.0.0.0"
PORT = 18890
API_TOKEN = ""
LAN_NO_AUTH = True
REMOTE_HOST = ""
DATA_DIR = os.path.join(BASE_DIR, "data")
CACHE_DIR = os.path.join(DATA_DIR, "cache")
THUMB_DIR = os.path.join(CACHE_DIR, "thumbs")
META_FILE = os.path.join(CACHE_DIR, "meta.json")
SNAPSHOT_FILE = os.path.join(CACHE_DIR, "comics_snapshot.json")
STATE_DB_FILE = os.path.join(DATA_DIR, "comic_state.db")
APKS_DIR = os.path.join(DATA_DIR, "apks")
APP_UPDATE_FILE = os.path.join(APKS_DIR, "app_update.json")

LIBRARIES: list[dict] = []
LIB_MAP: dict[str, dict] = {}
ROOT_MAP: dict[str, str] = {}
DELETABLE_SOURCES: frozenset[str] = frozenset()
SERIES_ALIASES: dict[str, str] = {}
KEYWORD_TAG_RULES: list[tuple[str, re.Pattern]] = []

_APK_HASH_LOCK = threading.Lock()
_APK_HASH_CACHE: dict[tuple[str, int, int], tuple[int, str]] = {}


# ---------------------------------------------------------------------------
# Configuration Loader (config.yaml + Environment Variable Overrides)
# ---------------------------------------------------------------------------
def _parse_bool(val, default: bool = False) -> bool:
    if isinstance(val, bool):
        return val
    if val is None:
        return default
    s = str(val).strip().lower()
    if s in ("1", "true", "yes", "on", "y"):
        return True
    if s in ("0", "false", "no", "off", "n"):
        return False
    return default


def _slugify_library_id(name: str, existing: set[str]) -> str:
    slug = re.sub(r"[^a-z0-9_-]+", "_", name.strip().lower()).strip("_-")
    if not slug:
        slug = "lib_" + hashlib.sha1(name.encode("utf-8")).hexdigest()[:6]
    cand = slug
    idx = 2
    while cand in existing:
        cand = f"{slug}_{idx}"
        idx += 1
    existing.add(cand)
    return cand


def _discover_libraries_from_dir(comic_dir: str, default_readonly: bool = False) -> list[dict]:
    """Zero-config library discovery: subfolders become libraries if root has no direct comic files."""
    if not comic_dir:
        return []
    abs_dir = os.path.abspath(comic_dir)
    if not os.path.isdir(abs_dir):
        return [
            {
                "id": "comics",
                "name": os.path.basename(abs_dir) or "Comics",
                "path": abs_dir,
                "readonly": default_readonly,
                "series_mode": False,
            }
        ]

    has_root_comics = False
    subdirs: list[tuple[str, str]] = []
    try:
        with os.scandir(abs_dir) as it:
            for entry in it:
                name = entry.name
                if name.startswith((".", "@")) or name == "__MACOSX":
                    continue
                try:
                    if entry.is_file(follow_symlinks=True) and name.lower().endswith(COMIC_EXTS):
                        has_root_comics = True
                    elif entry.is_dir(follow_symlinks=True):
                        subdirs.append((name, entry.path))
                except OSError:
                    continue
    except OSError:
        pass

    subdirs.sort(key=lambda x: x[0].lower())
    if subdirs and not has_root_comics:
        used_ids: set[str] = set()
        libs = []
        for name, full in subdirs:
            libs.append(
                {
                    "id": _slugify_library_id(name, used_ids),
                    "name": name,
                    "path": full,
                    "readonly": default_readonly,
                    "series_mode": False,
                }
            )
        return libs

    return [
        {
            "id": "comics",
            "name": os.path.basename(abs_dir) or "Comics",
            "path": abs_dir,
            "readonly": default_readonly,
            "series_mode": False,
        }
    ]


def _parse_env_libraries(raw: str) -> list[dict]:
    """Parse NASCOMIC_LIBRARIES from JSON array or semicolon format 'id:Name:/path[:ro|rw[:series]]'."""
    raw = raw.strip()
    if not raw:
        return []
    if raw.startswith("["):
        try:
            arr = json.loads(raw)
            if isinstance(arr, list):
                return arr
        except Exception:
            pass
    libs = []
    used_ids: set[str] = set()
    for chunk in raw.split(";"):
        chunk = chunk.strip()
        if not chunk:
            continue
        parts = chunk.split(":")
        if len(parts) == 1:
            p = parts[0].strip()
            name = os.path.basename(p.rstrip("/\\")) or "Comics"
            libs.append({"id": _slugify_library_id(name, used_ids), "name": name, "path": p, "readonly": False, "series_mode": False})
        elif len(parts) == 2:
            lid, p = parts[0].strip(), parts[1].strip()
            libs.append({"id": _slugify_library_id(lid, used_ids), "name": lid, "path": p, "readonly": False, "series_mode": False})
        else:
            lid = parts[0].strip()
            name = parts[1].strip() or lid
            path = parts[2].strip()
            flags = [x.strip().lower() for x in parts[3:]]
            ro = any(f in ("ro", "readonly", "true", "1") for f in flags)
            series_mode = any(f in ("series", "series_mode") for f in flags)
            libs.append(
                {
                    "id": _slugify_library_id(lid, used_ids),
                    "name": name,
                    "path": path,
                    "readonly": ro,
                    "series_mode": series_mode,
                }
            )
    return libs


def _compile_auto_tags(tag_map: dict | None) -> list[tuple[str, re.Pattern]]:
    rules: list[tuple[str, re.Pattern]] = []
    source = tag_map if isinstance(tag_map, dict) and tag_map else DEFAULT_AUTO_TAGS
    for tag_name, keywords in source.items():
        tname = str(tag_name).strip()
        if not tname:
            continue
        if isinstance(keywords, str):
            keywords = [keywords]
        if not isinstance(keywords, list):
            continue
        patterns = []
        for kw in keywords:
            s = str(kw).strip()
            if not s:
                continue
            if s.startswith("re:"):
                patterns.append(s[3:])
            else:
                patterns.append(re.escape(s))
        if not patterns:
            continue
        try:
            rules.append((tname, re.compile("|".join(patterns), re.I)))
        except re.error:
            continue
    return rules


def _find_default_config_path() -> str | None:
    candidates = [
        os.environ.get("NASCOMIC_CONFIG", "").strip(),
        os.path.join(os.getcwd(), "config.yaml"),
        os.path.join(BASE_DIR, "config.yaml"),
        os.path.join(os.path.dirname(BASE_DIR), "config.yaml"),
    ]
    for cand in candidates:
        if cand and os.path.isfile(cand):
            return cand
    return None


def configure_runtime(
    config_path: str | None = None,
    comic_dir_override: str | None = None,
    data_dir_override: str | None = None,
    host_override: str | None = None,
    port_override: int | None = None,
):
    global HOST, PORT, API_TOKEN, LAN_NO_AUTH, REMOTE_HOST
    global DATA_DIR, CACHE_DIR, THUMB_DIR, META_FILE, SNAPSHOT_FILE, STATE_DB_FILE, APKS_DIR, APP_UPDATE_FILE
    global LIBRARIES, LIB_MAP, ROOT_MAP, DELETABLE_SOURCES, SERIES_ALIASES, KEYWORD_TAG_RULES

    cfg: dict = {}
    cfg_file = config_path or _find_default_config_path()
    if cfg_file and os.path.isfile(cfg_file):
        if yaml is not None:
            try:
                with open(cfg_file, "r", encoding="utf-8") as f:
                    loaded = yaml.safe_load(f)
                if isinstance(loaded, dict):
                    cfg = loaded
                    print(f"[config] Loaded {cfg_file}", flush=True)
            except Exception as exc:
                print(f"[config] Warning: failed to parse {cfg_file}: {exc}", flush=True)
        else:
            print(f"[config] Warning: PyYAML not installed; ignoring {cfg_file}. Install with: pip install PyYAML", flush=True)

    srv_cfg = cfg.get("server") if isinstance(cfg.get("server"), dict) else {}
    sto_cfg = cfg.get("storage") if isinstance(cfg.get("storage"), dict) else {}

    HOST = str(host_override or os.environ.get("NASCOMIC_HOST") or srv_cfg.get("host") or "0.0.0.0").strip()
    port_raw = (
        port_override
        if port_override is not None
        else (os.environ.get("NASCOMIC_PORT") or os.environ.get("COMIC_PORT") or srv_cfg.get("port") or 18890)
    )
    PORT = int(port_raw)

    API_TOKEN = str(
        os.environ.get("NASCOMIC_API_TOKEN")
        or os.environ.get("MEDIA_REMOTE_TOKEN")
        or srv_cfg.get("api_token")
        or ""
    ).strip()

    if "NASCOMIC_LAN_NO_AUTH" in os.environ:
        LAN_NO_AUTH = _parse_bool(os.environ.get("NASCOMIC_LAN_NO_AUTH"), True)
    else:
        LAN_NO_AUTH = _parse_bool(srv_cfg.get("lan_no_auth"), True)

    REMOTE_HOST = str(os.environ.get("NASCOMIC_REMOTE_HOST") or srv_cfg.get("remote_host") or "").strip().lower()

    data_dir_raw = str(
        data_dir_override
        or os.environ.get("NASCOMIC_DATA_DIR")
        or sto_cfg.get("data_dir")
        or os.path.join(os.getcwd(), "data")
    ).strip()
    DATA_DIR = os.path.abspath(data_dir_raw)
    CACHE_DIR = os.path.join(DATA_DIR, "cache")
    THUMB_DIR = os.path.join(CACHE_DIR, "thumbs")
    META_FILE = os.path.join(CACHE_DIR, "meta.json")
    SNAPSHOT_FILE = os.path.join(CACHE_DIR, "comics_snapshot.json")
    STATE_DB_FILE = os.path.join(DATA_DIR, "comic_state.db")
    APKS_DIR = os.path.join(DATA_DIR, "apks")
    APP_UPDATE_FILE = os.path.join(APKS_DIR, "app_update.json")

    os.makedirs(THUMB_DIR, exist_ok=True)
    os.makedirs(APKS_DIR, exist_ok=True)

    # Libraries resolution priority:
    # 1. CLI --comic-dir
    # 2. NASCOMIC_LIBRARIES env var
    # 3. config.yaml libraries (unless NASCOMIC_COMIC_DIR is explicitly set and config has no libraries)
    # 4. NASCOMIC_COMIC_DIR env var (zero-config mode)
    # 5. /comics (if directory exists, e.g. Docker default volume)
    default_ro = _parse_bool(os.environ.get("NASCOMIC_READONLY"), False)
    raw_libs: list[dict] = []

    if comic_dir_override:
        raw_libs = _discover_libraries_from_dir(comic_dir_override, default_readonly=default_ro)
    elif os.environ.get("NASCOMIC_LIBRARIES", "").strip():
        raw_libs = _parse_env_libraries(os.environ.get("NASCOMIC_LIBRARIES", ""))
    elif isinstance(cfg.get("libraries"), list) and cfg.get("libraries"):
        raw_libs = cfg["libraries"]
    elif os.environ.get("NASCOMIC_COMIC_DIR", "").strip():
        raw_libs = _discover_libraries_from_dir(os.environ["NASCOMIC_COMIC_DIR"].strip(), default_readonly=default_ro)
    elif os.path.isdir("/comics"):
        raw_libs = _discover_libraries_from_dir("/comics", default_readonly=default_ro)

    normalized_libs: list[dict] = []
    used_ids: set[str] = set()
    for idx, entry in enumerate(raw_libs):
        if not isinstance(entry, dict):
            continue
        path = str(entry.get("path") or "").strip()
        if not path:
            continue
        raw_id = str(entry.get("id") or entry.get("name") or f"lib_{idx + 1}").strip()
        lid = _slugify_library_id(raw_id, used_ids)
        name = str(entry.get("name") or lid).strip()
        readonly = _parse_bool(entry.get("readonly"), False)
        series_mode = _parse_bool(entry.get("series_mode"), False)
        normalized_libs.append(
            {
                "id": lid,
                "name": name,
                "path": os.path.abspath(os.path.expanduser(path)),
                "readonly": readonly,
                "series_mode": series_mode,
            }
        )

    LIBRARIES = normalized_libs
    LIB_MAP = {lib["id"]: lib for lib in LIBRARIES}
    ROOT_MAP = {lib["id"]: lib["path"] for lib in LIBRARIES}
    DELETABLE_SOURCES = frozenset(lib["id"] for lib in LIBRARIES if not lib["readonly"])

    aliases = cfg.get("series_aliases")
    SERIES_ALIASES = {str(k): str(v) for k, v in aliases.items()} if isinstance(aliases, dict) else {}

    KEYWORD_TAG_RULES = _compile_auto_tags(cfg.get("auto_tags"))


def public_libraries() -> list[dict]:
    """Return library metadata safe to expose to clients (no host paths)."""
    return [
        {
            "id": lib["id"],
            "name": lib["name"],
            "readonly": bool(lib["readonly"]),
            "series_mode": bool(lib["series_mode"]),
        }
        for lib in LIBRARIES
    ]


def get_api_token() -> str:
    return API_TOKEN


# ---------------------------------------------------------------------------
# Path Safety, Sorting & Metadata Parsing
# ---------------------------------------------------------------------------
def thumb_key_for_rel(rel: str) -> str:
    return hashlib.sha1((THUMB_SALT + rel).encode("utf-8")).hexdigest()[:24]


def comic_id_for_rel(rel: str) -> str:
    return hashlib.sha1(rel.encode("utf-8")).hexdigest()[:16]


def natural_image_sort_key(name: str):
    base = os.path.basename(name)
    stem = os.path.splitext(base)[0].lower()
    is_cover = 0 if (stem == "cover" or stem.startswith(("cover_", "cover-", "000_cover", "00_cover"))) else 1
    parts = [int(c) if c.isdigit() else c.lower() for c in NATURAL_SPLIT_RE.split(name)]
    return (is_cover, parts)


def is_valid_image_entry(name: str) -> bool:
    if not name or name.endswith("/"):
        return False
    parts = name.replace("\\", "/").split("/")
    for p in parts:
        if not p or p.startswith(".") or p == "__MACOSX":
            return False
    ext = os.path.splitext(parts[-1])[1].lower()
    return ext in IMAGE_EXTS


def resolve_rel(rel: str):
    """Safely resolve '<library_id>/<subpath>' to (library_id, root_real, file_real)."""
    if not rel or "\x00" in rel or "\\" in rel:
        return None
    rel = rel.strip("/")
    if "/" not in rel:
        return None
    source, sub = rel.split("/", 1)
    root = ROOT_MAP.get(source)
    if not root or not sub:
        return None
    parts = sub.split("/")
    if any(p in ("", ".", "..") for p in parts):
        return None
    if not sub.lower().endswith(COMIC_EXTS):
        return None
    root_real = os.path.realpath(root)
    full = os.path.realpath(os.path.join(root_real, *parts))
    if not full.startswith(root_real + os.sep):
        return None
    return source, root_real, full


def clean_series_name(top_dir: str) -> str:
    if top_dir in SERIES_ALIASES:
        return SERIES_ALIASES[top_dir]
    s = html.unescape(top_dir).strip()
    s = re.sub(r"^\d{2}\s+", "", s)
    s = re.sub(r"\s*漫画$", "", s).strip()
    return s or top_dir


def extract_series(rel: str, author: str, title: str) -> str:
    parts = rel.split("/")
    source = parts[0]
    lib = LIB_MAP.get(source)
    if lib and lib.get("series_mode"):
        if len(parts) >= 3:
            return clean_series_name(parts[1])
        return title
    if author:
        return author
    if len(parts) >= 3:
        return clean_series_name(parts[1])
    return title


def parse_comic_metadata(rel: str, full_path: str, ci_meta: dict | None = None, pages: int = 0):
    """Parse title, author, series, and auto-tags from filename, parent dir, and optional ComicInfo/OPF."""
    raw_name = html.unescape(os.path.basename(full_path))
    stem = os.path.splitext(raw_name)[0]
    parent = html.unescape(os.path.basename(os.path.dirname(full_path)))
    source = rel.split("/", 1)[0]
    lib = LIB_MAP.get(source) or {}
    root_base = os.path.basename(ROOT_MAP.get(source, ""))
    if parent == root_base:
        parent = ""

    author = ""
    raw_tags = []

    brackets = []
    for m in BRACKET_SCAN_RE.finditer(stem):
        kind = "[]" if m.group(1) is not None else ("()" if m.group(2) is not None else "【】")
        val = (m.group(1) or m.group(2) or m.group(3) or "").strip()
        if val:
            brackets.append((kind, val, m.start(), m.end()))

    for kind, val, start, _ in brackets:
        if kind == "[]" and not author:
            if not NON_AUTHOR_BRACKET_RE.match(val):
                if start < max(20, len(stem) // 2) and not re.search(r"汉化|漢化|翻[译訳]|studio|嵌字|上色", val, re.I):
                    author = val
                    continue

    if not author and parent and " - " in parent:
        cand = parent.split(" - ", 1)[0].strip()
        if cand and len(cand) <= 60 and not NON_AUTHOR_BRACKET_RE.match(cand):
            author = cand

    title = stem
    title = re.sub(r"\[[^\[\]]+\]", " ", title)
    title = re.sub(r"\s+", " ", title).strip(" -_|｜︱~～")
    if not title:
        title = stem

    if ci_meta:
        if ci_meta.get("ci_title"):
            title = ci_meta["ci_title"]
        if ci_meta.get("ci_author"):
            author = ci_meta["ci_author"]
        for t in ci_meta.get("ci_tags") or ():
            if t:
                raw_tags.append(t)

    series = extract_series(rel, author, title)

    ext = os.path.splitext(full_path)[1].lower()
    if ext == ".epub":
        raw_tags.append("EPUB")
    elif ext == ".pdf":
        raw_tags.append("PDF")

    search_blob = f"{stem} {parent}"
    for tag_name, pattern in KEYWORD_TAG_RULES:
        if pattern.search(search_blob):
            raw_tags.append(tag_name)

    if pages > 0 and not lib.get("series_mode"):
        if pages <= 40 and "短篇" not in raw_tags:
            raw_tags.append("短篇")
        elif pages >= 120 and "长篇" not in raw_tags:
            raw_tags.append("长篇")

    seen = set()
    tags = []
    for t in raw_tags:
        t = t.strip()
        if t and t not in seen and len(t) <= 24:
            seen.add(t)
            tags.append(t)

    return title, author, series, tags


def parse_comicinfo_xml(raw_bytes: bytes) -> dict:
    out = {}
    try:
        root = ET.fromstring(raw_bytes)
        title = (root.findtext("Title") or "").strip()
        writer = (root.findtext("Writer") or root.findtext("Penciller") or "").strip()
        tags = []
        for field in ("Tags", "Genre"):
            txt = (root.findtext(field) or "").strip()
            if txt:
                for part in re.split(r"[,;，；/]+", txt):
                    p = part.strip()
                    if p:
                        tags.append(p)
        if title:
            out["ci_title"] = title
        if writer:
            out["ci_author"] = writer
        if tags:
            out["ci_tags"] = tags
    except Exception:
        pass
    return out


# ---------------------------------------------------------------------------
# EPUB Spine Ordering & PDF Thread-Safe Reader
# ---------------------------------------------------------------------------
def _norm_zip_path(base_dir: str, rel_href: str) -> str:
    href = urllib.parse.unquote(rel_href.split("#", 1)[0].split("?", 1)[0]).strip()
    if not href:
        return ""
    joined = posixpath.normpath(posixpath.join(base_dir, href)) if base_dir else posixpath.normpath(href)
    return joined.lstrip("/")


def parse_epub_pages_and_meta(zf: zipfile.ZipFile) -> tuple[list[str], dict]:
    """Extract ordered image list via EPUB OPF spine (+ title/author), falling back to natural sort."""
    names = zf.namelist()
    name_set = set(names)
    name_lower = {n.lower(): n for n in names}

    opf_path = None
    if "META-INF/container.xml" in name_set:
        try:
            croot = ET.fromstring(zf.read("META-INF/container.xml"))
            for el in croot.iter():
                if el.tag.endswith("rootfile") and el.attrib.get("full-path"):
                    cand = el.attrib["full-path"].lstrip("/")
                    if cand in name_set:
                        opf_path = cand
                        break
        except Exception:
            pass
    if not opf_path:
        for n in names:
            if n.lower().endswith(".opf"):
                opf_path = n
                break

    meta = {}
    ordered_imgs: list[str] = []
    seen_imgs: set[str] = set()

    def _add_img(candidate: str):
        if not candidate:
            return
        real = candidate if candidate in name_set else name_lower.get(candidate.lower())
        if real and real not in seen_imgs and is_valid_image_entry(real):
            seen_imgs.add(real)
            ordered_imgs.append(real)

    if opf_path:
        try:
            opf_dir = posixpath.dirname(opf_path)
            root = ET.fromstring(zf.read(opf_path))

            manifest: dict[str, tuple[str, str]] = {}
            cover_id = ""
            spine_ids: list[str] = []

            for el in root.iter():
                tag = el.tag.rsplit("}", 1)[-1].lower()
                if tag == "title" and el.text and not meta.get("ci_title"):
                    meta["ci_title"] = el.text.strip()
                elif tag == "creator" and el.text and not meta.get("ci_author"):
                    meta["ci_author"] = el.text.strip()
                elif tag == "meta" and el.attrib.get("name", "").lower() == "cover":
                    cover_id = el.attrib.get("content", "").strip()
                elif tag == "item":
                    iid = el.attrib.get("id", "")
                    href = el.attrib.get("href", "")
                    mtype = el.attrib.get("media-type", "")
                    props = el.attrib.get("properties", "")
                    if iid and href:
                        resolved = _norm_zip_path(opf_dir, href)
                        manifest[iid] = (resolved, mtype)
                        if "cover-image" in props and not cover_id:
                            cover_id = iid
                elif tag == "itemref":
                    idref = el.attrib.get("idref", "")
                    if idref:
                        spine_ids.append(idref)

            if cover_id and cover_id in manifest:
                _add_img(manifest[cover_id][0])

            for idref in spine_ids:
                item = manifest.get(idref)
                if not item:
                    continue
                href_path, mtype = item
                if is_valid_image_entry(href_path):
                    _add_img(href_path)
                    continue
                real_doc = href_path if href_path in name_set else name_lower.get(href_path.lower())
                if not real_doc:
                    continue
                if mtype.startswith("image/"):
                    _add_img(real_doc)
                    continue
                try:
                    doc_txt = zf.read(real_doc).decode("utf-8", "ignore")
                    doc_dir = posixpath.dirname(real_doc)
                    for m in IMG_SRC_RE.finditer(doc_txt):
                        cand = _norm_zip_path(doc_dir, m.group(1))
                        if is_valid_image_entry(cand):
                            _add_img(cand)
                except Exception:
                    continue
        except Exception:
            pass

    if not ordered_imgs:
        ordered_imgs = sorted((n for n in names if is_valid_image_entry(n)), key=natural_image_sort_key)
    return ordered_imgs, meta


# Thread-safe LRU cache for open PyMuPDF documents
PDF_CACHE_LOCK = threading.Lock()
PDF_DOC_CACHE: OrderedDict[tuple[str, int, int], tuple[threading.Lock, object]] = OrderedDict()


def _get_pdf_handle(full_path: str, mtime_i: int, size: int):
    if pymupdf is None:
        return None, None
    key = (full_path, mtime_i, size)
    evicted = []
    with PDF_CACHE_LOCK:
        hit = PDF_DOC_CACHE.get(key)
        if hit is not None:
            PDF_DOC_CACHE.move_to_end(key)
            return hit
    doc = pymupdf.open(full_path)
    doc_lock = threading.Lock()
    with PDF_CACHE_LOCK:
        hit = PDF_DOC_CACHE.get(key)
        if hit is not None:
            try:
                doc.close()
            except Exception:
                pass
            PDF_DOC_CACHE.move_to_end(key)
            return hit
        PDF_DOC_CACHE[key] = (doc_lock, doc)
        while len(PDF_DOC_CACHE) > PDF_DOC_CACHE_MAX:
            _, old = PDF_DOC_CACHE.popitem(last=False)
            evicted.append(old)
    for old_lock, old_doc in evicted:
        with old_lock:
            try:
                old_doc.close()
            except Exception:
                pass
    return doc_lock, doc


def _close_all_pdf_handles():
    with PDF_CACHE_LOCK:
        items = list(PDF_DOC_CACHE.values())
        PDF_DOC_CACHE.clear()
    for lk, doc in items:
        with lk:
            try:
                doc.close()
            except Exception:
                pass


def render_pdf_page_bytes(full_path: str, mtime_i: int, size: int, page_idx: int, dpi: int = 180) -> tuple[bytes, str] | tuple[None, None]:
    """Return (image_bytes, mime_type) for a PDF page — extracts lossless image when single upright image."""
    if pymupdf is None:
        return None, None
    doc_lock, doc = _get_pdf_handle(full_path, mtime_i, size)
    if doc is None:
        return None, None
    with doc_lock:
        if page_idx < 0 or page_idx >= doc.page_count:
            return None, None
        pg = doc[page_idx]
        try:
            imgs = pg.get_images(full=True)
            if len(imgs) == 1 and pg.rotation == 0:
                info = doc.extract_image(imgs[0][0])
                if info and info.get("image"):
                    ext = "." + info.get("ext", "").lower().lstrip(".")
                    if ext in (".jpg", ".jpeg", ".png", ".webp", ".gif"):
                        return info["image"], IMAGE_MIME[ext]
        except Exception:
            pass
        pix = pg.get_pixmap(dpi=dpi, alpha=False)
        img = Image.frombytes("RGB", (pix.width, pix.height), pix.samples)
        buf = io.BytesIO()
        img.save(buf, format="JPEG", quality=92, subsampling=0, optimize=True)
        return buf.getvalue(), "image/jpeg"


# ---------------------------------------------------------------------------
# SQLite WAL Persistent State
# ---------------------------------------------------------------------------
DB_LOCK = threading.Lock()


def _get_db() -> sqlite3.Connection:
    conn = sqlite3.connect(STATE_DB_FILE, timeout=15.0)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA journal_mode=WAL")
    conn.execute("PRAGMA synchronous=NORMAL")
    conn.execute("PRAGMA busy_timeout=5000")
    return conn


def init_db():
    os.makedirs(os.path.dirname(STATE_DB_FILE), exist_ok=True)
    with DB_LOCK:
        conn = _get_db()
        try:
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS likes (
                    rel TEXT PRIMARY KEY,
                    created_at REAL NOT NULL
                );
                CREATE TABLE IF NOT EXISTS favorites (
                    rel TEXT PRIMARY KEY,
                    created_at REAL NOT NULL
                );
                CREATE TABLE IF NOT EXISTS custom_tags (
                    rel TEXT NOT NULL,
                    tag TEXT NOT NULL,
                    created_at REAL NOT NULL,
                    PRIMARY KEY (rel, tag)
                );
                CREATE TABLE IF NOT EXISTS tag_catalog (
                    tag TEXT PRIMARY KEY,
                    created_at REAL NOT NULL
                );
                CREATE TABLE IF NOT EXISTS read_history (
                    rel TEXT PRIMARY KEY,
                    comic_id TEXT,
                    source TEXT,
                    title TEXT,
                    author TEXT,
                    tags_json TEXT,
                    pages INTEGER DEFAULT 0,
                    size_mb REAL DEFAULT 0,
                    thumb_key TEXT,
                    first_read_at REAL,
                    last_read_at REAL,
                    last_page INTEGER DEFAULT 0,
                    status TEXT DEFAULT 'active',
                    deleted_at REAL
                );
                CREATE INDEX IF NOT EXISTS idx_history_last_read ON read_history(last_read_at DESC);
                """
            )
            now = time.time()
            for tag in DEFAULT_TAG_CATALOG:
                conn.execute(
                    "INSERT OR IGNORE INTO tag_catalog(tag, created_at) VALUES (?, ?)",
                    (tag, now),
                )
            conn.commit()
        finally:
            conn.close()


def db_get_all_state() -> dict:
    with DB_LOCK:
        conn = _get_db()
        try:
            likes = [r["rel"] for r in conn.execute("SELECT rel FROM likes ORDER BY created_at DESC")]
            favorites = [r["rel"] for r in conn.execute("SELECT rel FROM favorites ORDER BY created_at DESC")]
            like_set = set(likes)
            fav_set = set(favorites)

            custom_tags: dict[str, list[str]] = {}
            for r in conn.execute("SELECT rel, tag FROM custom_tags ORDER BY created_at ASC"):
                custom_tags.setdefault(r["rel"], []).append(r["tag"])

            all_custom_tags = [
                r["tag"]
                for r in conn.execute("SELECT tag FROM tag_catalog ORDER BY created_at ASC, tag ASC")
            ]

            history = []
            for r in conn.execute("SELECT * FROM read_history ORDER BY last_read_at DESC"):
                try:
                    tags = json.loads(r["tags_json"] or "[]")
                    if not isinstance(tags, list):
                        tags = []
                except Exception:
                    tags = []
                rel = r["rel"]
                history.append(
                    {
                        "rel": rel,
                        "id": r["comic_id"] or comic_id_for_rel(rel),
                        "source": r["source"] or rel.split("/", 1)[0],
                        "title": r["title"] or os.path.basename(rel),
                        "author": r["author"] or "",
                        "tags": tags,
                        "pages": int(r["pages"] or 0),
                        "size_mb": float(r["size_mb"] or 0.0),
                        "thumb_key": r["thumb_key"] or thumb_key_for_rel(rel),
                        "first_read_at": r["first_read_at"],
                        "last_read_at": r["last_read_at"],
                        "last_page": int(r["last_page"] or 0),
                        "status": r["status"] or "active",
                        "deleted_at": r["deleted_at"],
                        "is_liked": rel in like_set,
                        "is_favorited": rel in fav_set,
                    }
                )
            return {
                "likes": likes,
                "favorites": favorites,
                "like_set": like_set,
                "fav_set": fav_set,
                "custom_tags": custom_tags,
                "all_custom_tags": all_custom_tags,
                "history": history,
            }
        finally:
            conn.close()


def db_toggle_flag(table: str, rel: str, value=None) -> bool:
    assert table in ("likes", "favorites")
    with DB_LOCK:
        conn = _get_db()
        try:
            exists = conn.execute(f"SELECT 1 FROM {table} WHERE rel = ?", (rel,)).fetchone() is not None
            target = (not exists) if value is None else bool(value)
            if target:
                conn.execute(
                    f"INSERT OR REPLACE INTO {table}(rel, created_at) VALUES (?, ?)",
                    (rel, time.time()),
                )
            else:
                conn.execute(f"DELETE FROM {table} WHERE rel = ?", (rel,))
            conn.commit()
            return target
        finally:
            conn.close()


def db_toggle_tag(rel: str, tag: str, value=None) -> list[str]:
    tag = tag.strip()
    with DB_LOCK:
        conn = _get_db()
        try:
            exists = (
                conn.execute("SELECT 1 FROM custom_tags WHERE rel = ? AND tag = ?", (rel, tag)).fetchone()
                is not None
            )
            target = (not exists) if value is None else bool(value)
            now = time.time()
            if target:
                conn.execute(
                    "INSERT OR IGNORE INTO tag_catalog(tag, created_at) VALUES (?, ?)",
                    (tag, now),
                )
                conn.execute(
                    "INSERT OR REPLACE INTO custom_tags(rel, tag, created_at) VALUES (?, ?, ?)",
                    (rel, tag, now),
                )
            else:
                conn.execute("DELETE FROM custom_tags WHERE rel = ? AND tag = ?", (rel, tag))
            conn.commit()
            rows = conn.execute(
                "SELECT tag FROM custom_tags WHERE rel = ? ORDER BY created_at ASC", (rel,)
            ).fetchall()
            return [r["tag"] for r in rows]
        finally:
            conn.close()


def db_add_catalog_tag(tag: str) -> list[str]:
    tag = tag.strip()
    with DB_LOCK:
        conn = _get_db()
        try:
            conn.execute(
                "INSERT OR IGNORE INTO tag_catalog(tag, created_at) VALUES (?, ?)",
                (tag, time.time()),
            )
            conn.commit()
            return [
                r["tag"]
                for r in conn.execute("SELECT tag FROM tag_catalog ORDER BY created_at ASC, tag ASC")
            ]
        finally:
            conn.close()


def db_delete_catalog_tag(tag: str) -> list[str]:
    tag = tag.strip()
    with DB_LOCK:
        conn = _get_db()
        try:
            conn.execute("DELETE FROM tag_catalog WHERE tag = ?", (tag,))
            conn.execute("DELETE FROM custom_tags WHERE tag = ?", (tag,))
            conn.commit()
            return [
                r["tag"]
                for r in conn.execute("SELECT tag FROM tag_catalog ORDER BY created_at ASC, tag ASC")
            ]
        finally:
            conn.close()


def db_record_read(comic_info: dict, page=None) -> dict:
    rel = comic_info["rel"]
    now = time.time()
    with DB_LOCK:
        conn = _get_db()
        try:
            row = conn.execute("SELECT * FROM read_history WHERE rel = ?", (rel,)).fetchone()
            first_read_at = row["first_read_at"] if (row and row["first_read_at"]) else now
            if page is not None:
                last_page = max(0, int(page))
            elif row is not None and row["last_page"] is not None:
                last_page = int(row["last_page"])
            else:
                last_page = 0
            tags_json = json.dumps(comic_info.get("tags", []), ensure_ascii=False)
            conn.execute(
                """
                INSERT INTO read_history(
                    rel, comic_id, source, title, author, tags_json, pages, size_mb,
                    thumb_key, first_read_at, last_read_at, last_page, status, deleted_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'active', NULL)
                ON CONFLICT(rel) DO UPDATE SET
                    comic_id=excluded.comic_id,
                    source=excluded.source,
                    title=excluded.title,
                    author=excluded.author,
                    tags_json=excluded.tags_json,
                    pages=CASE WHEN excluded.pages > 0 THEN excluded.pages ELSE read_history.pages END,
                    size_mb=CASE WHEN excluded.size_mb > 0 THEN excluded.size_mb ELSE read_history.size_mb END,
                    thumb_key=excluded.thumb_key,
                    last_read_at=excluded.last_read_at,
                    last_page=excluded.last_page,
                    status='active',
                    deleted_at=NULL
                """,
                (
                    rel,
                    comic_info["id"],
                    comic_info["source"],
                    comic_info["title"],
                    comic_info["author"],
                    tags_json,
                    int(comic_info.get("pages", 0)),
                    float(comic_info.get("size_mb", 0.0)),
                    comic_info["thumb_key"],
                    first_read_at,
                    now,
                    last_page,
                ),
            )
            conn.commit()
            saved = conn.execute("SELECT * FROM read_history WHERE rel = ?", (rel,)).fetchone()
            is_liked = conn.execute("SELECT 1 FROM likes WHERE rel = ?", (rel,)).fetchone() is not None
            is_fav = conn.execute("SELECT 1 FROM favorites WHERE rel = ?", (rel,)).fetchone() is not None
            return {
                "rel": rel,
                "id": saved["comic_id"],
                "source": saved["source"],
                "title": saved["title"],
                "author": saved["author"],
                "tags": json.loads(saved["tags_json"] or "[]"),
                "pages": int(saved["pages"] or 0),
                "size_mb": float(saved["size_mb"] or 0.0),
                "thumb_key": saved["thumb_key"],
                "first_read_at": saved["first_read_at"],
                "last_read_at": saved["last_read_at"],
                "last_page": int(saved["last_page"] or 0),
                "status": saved["status"],
                "deleted_at": saved["deleted_at"],
                "is_liked": is_liked,
                "is_favorited": is_fav,
            }
        finally:
            conn.close()


def db_mark_deleted(comic_info: dict):
    rel = comic_info["rel"]
    now = time.time()
    tags_json = json.dumps(comic_info.get("tags", []), ensure_ascii=False)
    with DB_LOCK:
        conn = _get_db()
        try:
            row = conn.execute("SELECT first_read_at, last_read_at, last_page FROM read_history WHERE rel = ?", (rel,)).fetchone()
            first_read_at = row["first_read_at"] if (row and row["first_read_at"]) else now
            last_read_at = row["last_read_at"] if (row and row["last_read_at"]) else now
            last_page = int(row["last_page"] or 0) if row else 0
            conn.execute(
                """
                INSERT INTO read_history(
                    rel, comic_id, source, title, author, tags_json, pages, size_mb,
                    thumb_key, first_read_at, last_read_at, last_page, status, deleted_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'deleted_manual', ?)
                ON CONFLICT(rel) DO UPDATE SET
                    comic_id=excluded.comic_id,
                    source=excluded.source,
                    title=excluded.title,
                    author=excluded.author,
                    tags_json=excluded.tags_json,
                    pages=CASE WHEN excluded.pages > 0 THEN excluded.pages ELSE read_history.pages END,
                    size_mb=CASE WHEN excluded.size_mb > 0 THEN excluded.size_mb ELSE read_history.size_mb END,
                    thumb_key=excluded.thumb_key,
                    status='deleted_manual',
                    deleted_at=excluded.deleted_at
                """,
                (
                    rel,
                    comic_info["id"],
                    comic_info["source"],
                    comic_info["title"],
                    comic_info["author"],
                    tags_json,
                    int(comic_info.get("pages", 0)),
                    float(comic_info.get("size_mb", 0.0)),
                    comic_info["thumb_key"],
                    first_read_at,
                    last_read_at,
                    last_page,
                    now,
                ),
            )
            conn.commit()
        finally:
            conn.close()


def db_delete_history(rel: str | None = None, clear_deleted: bool = False) -> int:
    with DB_LOCK:
        conn = _get_db()
        try:
            if clear_deleted:
                cur = conn.execute("DELETE FROM read_history WHERE status != 'active'")
            elif rel:
                cur = conn.execute("DELETE FROM read_history WHERE rel = ?", (rel,))
            else:
                return 0
            conn.commit()
            return cur.rowcount
        finally:
            conn.close()


# ---------------------------------------------------------------------------
# SSD Meta Cache + Thumbnail Generator + Background Warmer
# ---------------------------------------------------------------------------
META_LOCK = threading.Lock()
META_CACHE: dict[str, dict] = {}
META_DIRTY = False

SCAN_LOCK = threading.Lock()
SCAN_CACHE: tuple[float, list[dict]] | None = None
SCAN_REFRESHING: threading.Event | None = None
THUMB_KEY_TO_REL: dict[str, str] = {}

PAGE_CACHE_LOCK = threading.Lock()
PAGE_LIST_CACHE: OrderedDict[tuple[str, int, int], list[str]] = OrderedDict()

THUMB_GEN_LOCKS_GUARD = threading.Lock()
THUMB_GEN_LOCKS: dict[str, threading.Lock] = {}

WARM_QUEUE: queue.Queue = queue.Queue()
WARM_QUEUED_LOCK = threading.Lock()
WARM_QUEUED: set[str] = set()

USER_IO_COND = threading.Condition()
ACTIVE_USER_IO = 0


class _UserIOGuard:
    """Pause background warmer while an interactive HTTP request accesses storage."""

    def __enter__(self):
        global ACTIVE_USER_IO
        with USER_IO_COND:
            ACTIVE_USER_IO += 1

    def __exit__(self, exc_type, exc, tb):
        global ACTIVE_USER_IO
        with USER_IO_COND:
            ACTIVE_USER_IO = max(0, ACTIVE_USER_IO - 1)
            if ACTIVE_USER_IO == 0:
                USER_IO_COND.notify_all()


def _wait_for_idle_io():
    with USER_IO_COND:
        while ACTIVE_USER_IO > 0:
            USER_IO_COND.wait(timeout=1.0)


def _get_thumb_lock(thumb_key: str) -> threading.Lock:
    with THUMB_GEN_LOCKS_GUARD:
        lk = THUMB_GEN_LOCKS.get(thumb_key)
        if lk is None:
            lk = threading.Lock()
            THUMB_GEN_LOCKS[thumb_key] = lk
        return lk


def load_meta_cache():
    global META_CACHE
    if not os.path.exists(META_FILE):
        return
    try:
        with open(META_FILE, "r", encoding="utf-8") as f:
            data = json.load(f)
        if isinstance(data, dict):
            with META_LOCK:
                META_CACHE = data
    except Exception:
        pass


def save_meta_cache():
    global META_DIRTY
    with META_LOCK:
        if not META_DIRTY:
            return
        snapshot = dict(META_CACHE)
        META_DIRTY = False
    tmp = META_FILE + ".tmp"
    try:
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(snapshot, f, ensure_ascii=False, separators=(",", ":"))
        os.replace(tmp, META_FILE)
    except Exception:
        pass


def load_comics_snapshot():
    """Load persisted SSD comic index snapshot for instant cold-start response."""
    global SCAN_CACHE
    if not os.path.exists(SNAPSHOT_FILE):
        return
    try:
        with open(SNAPSHOT_FILE, "r", encoding="utf-8") as f:
            data = json.load(f)
        if isinstance(data, list) and data and "series" in data[0]:
            valid_ids = set(LIB_MAP.keys())
            filtered = [item for item in data if item.get("source") in valid_ids]
            for item in filtered:
                tk = item.get("thumb_key")
                rel = item.get("rel")
                if tk and rel:
                    THUMB_KEY_TO_REL[tk] = rel
            if filtered:
                with SCAN_LOCK:
                    SCAN_CACHE = (0.0, filtered)
    except Exception:
        pass


def save_comics_snapshot(items: list[dict]):
    tmp = SNAPSHOT_FILE + ".tmp"
    try:
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(items, f, ensure_ascii=False, separators=(",", ":"))
        os.replace(tmp, SNAPSHOT_FILE)
    except Exception:
        pass


def remove_rel_from_scan_cache(rel: str):
    """Instant in-memory removal on /api/delete + SSD snapshot update (no disk walk)."""
    global SCAN_CACHE
    snap_to_save = None
    with SCAN_LOCK:
        if SCAN_CACHE is not None:
            ts, items = SCAN_CACHE
            new_items = [it for it in items if it.get("rel") != rel]
            if len(new_items) != len(items):
                SCAN_CACHE = (ts, new_items)
                snap_to_save = list(new_items)
    if snap_to_save is not None:
        save_comics_snapshot(snap_to_save)


def _encode_thumb_jpeg(raw_bytes: bytes, max_width: int = THUMB_MAX_WIDTH, quality: int = THUMB_QUALITY) -> bytes:
    with Image.open(io.BytesIO(raw_bytes)) as img:
        img = ImageOps.exif_transpose(img)
        if getattr(img, "is_animated", False):
            img.seek(0)
        if img.mode not in ("RGB", "L"):
            if img.mode in ("RGBA", "LA") or (img.mode == "P" and "transparency" in img.info):
                bg = Image.new("RGB", img.size, (18, 18, 24))
                rgba = img.convert("RGBA")
                bg.paste(rgba, mask=rgba.split()[-1])
                img = bg
            else:
                img = img.convert("RGB")
        elif img.mode == "L":
            img = img.convert("RGB")
        w, h = img.size
        if w > max_width and w > 0:
            new_h = max(1, int(round(h * (max_width / float(w)))))
            img = img.resize((max_width, new_h), Image.Resampling.LANCZOS)
        buf = io.BytesIO()
        img.save(buf, format="JPEG", quality=quality, subsampling=0, optimize=True, progressive=True)
        return buf.getvalue()


def _save_thumb_bytes(raw_bytes: bytes, thumb_key: str, thumb_path: str) -> bool:
    lk = _get_thumb_lock(thumb_key)
    with lk:
        if os.path.exists(thumb_path):
            return True
        try:
            jpg = _encode_thumb_jpeg(raw_bytes)
            tmp = f"{thumb_path}.{threading.get_ident()}.tmp"
            with open(tmp, "wb") as f:
                f.write(jpg)
            os.replace(tmp, thumb_path)
            return True
        except Exception:
            return False


def _build_thumb_from_zip(zf: zipfile.ZipFile, cover_entry: str, thumb_key: str, thumb_path: str) -> bool:
    lk = _get_thumb_lock(thumb_key)
    with lk:
        if os.path.exists(thumb_path):
            return True
        try:
            raw = zf.read(cover_entry)
            jpg = _encode_thumb_jpeg(raw)
            tmp = f"{thumb_path}.{threading.get_ident()}.tmp"
            with open(tmp, "wb") as f:
                f.write(jpg)
            os.replace(tmp, thumb_path)
            return True
        except Exception:
            return False


def inspect_comic(rel: str, full_path: str, mtime_i: int, size: int, generate_thumb: bool = False) -> dict:
    """Inspect CBZ/ZIP/EPUB/PDF metadata, page count, and optionally generate crisp 600px cover."""
    global META_DIRTY
    thumb_key = thumb_key_for_rel(rel)
    thumb_path = os.path.join(THUMB_DIR, f"{thumb_key}.jpg")
    ext = os.path.splitext(full_path)[1].lower()
    entry = {
        "mtime": mtime_i,
        "size": size,
        "pages": 0,
        "cover_entry": "",
        "bad": False,
    }

    if ext == ".pdf":
        if pymupdf is None:
            entry["bad"] = True
        else:
            try:
                doc_lock, doc = _get_pdf_handle(full_path, mtime_i, size)
                with doc_lock:
                    page_cnt = int(doc.page_count)
                entry["pages"] = page_cnt
                entry["cover_entry"] = "0" if page_cnt > 0 else ""
                if generate_thumb and page_cnt > 0 and not os.path.exists(thumb_path):
                    raw, _ = render_pdf_page_bytes(full_path, mtime_i, size, 0, dpi=150)
                    if raw:
                        _save_thumb_bytes(raw, thumb_key, thumb_path)
            except Exception:
                entry["bad"] = True
    else:
        try:
            with zipfile.ZipFile(full_path, "r") as zf:
                if ext == ".epub":
                    images, epub_meta = parse_epub_pages_and_meta(zf)
                    entry.update(epub_meta)
                else:
                    names = zf.namelist()
                    images = sorted((n for n in names if is_valid_image_entry(n)), key=natural_image_sort_key)
                    for n in names:
                        if os.path.basename(n).lower() == "comicinfo.xml":
                            try:
                                entry.update(parse_comicinfo_xml(zf.read(n)))
                            except Exception:
                                pass
                            break

                entry["pages"] = len(images)
                entry["cover_entry"] = images[0] if images else ""

                if images:
                    with PAGE_CACHE_LOCK:
                        PAGE_LIST_CACHE[(rel, mtime_i, size)] = images
                        PAGE_LIST_CACHE.move_to_end((rel, mtime_i, size))
                        while len(PAGE_LIST_CACHE) > PAGE_LIST_CACHE_MAX:
                            PAGE_LIST_CACHE.popitem(last=False)

                if generate_thumb and entry["cover_entry"] and not os.path.exists(thumb_path):
                    _build_thumb_from_zip(zf, entry["cover_entry"], thumb_key, thumb_path)
        except (zipfile.BadZipFile, OSError, RuntimeError, ValueError):
            entry["bad"] = True

    with META_LOCK:
        META_CACHE[rel] = entry
        META_DIRTY = True
    return entry


def ensure_thumb_for_rel(rel: str) -> str | None:
    """Return path to SSD thumbnail for rel, generating on demand if active."""
    thumb_key = thumb_key_for_rel(rel)
    thumb_path = os.path.join(THUMB_DIR, f"{thumb_key}.jpg")
    if os.path.exists(thumb_path):
        return thumb_path
    resolved = resolve_rel(rel)
    if not resolved:
        return None
    _, _, full_path = resolved
    try:
        st = os.stat(full_path)
    except OSError:
        return None
    mtime_i, size = int(st.st_mtime), int(st.st_size)
    ext = os.path.splitext(full_path)[1].lower()

    with META_LOCK:
        cached = META_CACHE.get(rel)

    if cached and cached.get("mtime") == mtime_i and cached.get("size") == size and cached.get("cover_entry"):
        if ext == ".pdf":
            raw, _ = render_pdf_page_bytes(full_path, mtime_i, size, 0, dpi=150)
            if raw and _save_thumb_bytes(raw, thumb_key, thumb_path):
                return thumb_path
        else:
            try:
                with zipfile.ZipFile(full_path, "r") as zf:
                    if _build_thumb_from_zip(zf, cached["cover_entry"], thumb_key, thumb_path):
                        return thumb_path
            except Exception:
                return None

    inspect_comic(rel, full_path, mtime_i, size, generate_thumb=True)
    return thumb_path if os.path.exists(thumb_path) else None


def get_sorted_pages(rel: str) -> tuple[str | None, int, int, list[str]]:
    """Return (full_path, mtime_i, size, page_entries) for CBZ/ZIP/EPUB/PDF."""
    resolved = resolve_rel(rel)
    if not resolved:
        return None, 0, 0, []
    _, _, full_path = resolved
    try:
        st = os.stat(full_path)
    except OSError:
        return None, 0, 0, []
    mtime_i, size = int(st.st_mtime), int(st.st_size)
    ext = os.path.splitext(full_path)[1].lower()
    cache_key = (rel, mtime_i, size)

    with PAGE_CACHE_LOCK:
        cached = PAGE_LIST_CACHE.get(cache_key)
        if cached is not None:
            PAGE_LIST_CACHE.move_to_end(cache_key)
            return full_path, mtime_i, size, cached

    if ext == ".pdf":
        if pymupdf is None:
            return full_path, mtime_i, size, []
        try:
            doc_lock, doc = _get_pdf_handle(full_path, mtime_i, size)
            with doc_lock:
                page_cnt = int(doc.page_count)
            images = [f"page_{i + 1:04d}.jpg" for i in range(page_cnt)]
        except Exception:
            return full_path, mtime_i, size, []
    else:
        try:
            with zipfile.ZipFile(full_path, "r") as zf:
                if ext == ".epub":
                    images, _ = parse_epub_pages_and_meta(zf)
                else:
                    names = zf.namelist()
                    images = sorted((n for n in names if is_valid_image_entry(n)), key=natural_image_sort_key)
        except (zipfile.BadZipFile, OSError, RuntimeError):
            return full_path, mtime_i, size, []

    with PAGE_CACHE_LOCK:
        PAGE_LIST_CACHE[cache_key] = images
        PAGE_LIST_CACHE.move_to_end(cache_key)
        while len(PAGE_LIST_CACHE) > PAGE_LIST_CACHE_MAX:
            PAGE_LIST_CACHE.popitem(last=False)

    with META_LOCK:
        m = META_CACHE.get(rel)
        if not m or m.get("mtime") != mtime_i or m.get("size") != size or not m.get("pages"):
            global META_DIRTY
            META_CACHE[rel] = {
                **(m or {}),
                "mtime": mtime_i,
                "size": size,
                "pages": len(images),
                "cover_entry": ("0" if ext == ".pdf" else images[0]) if images else "",
                "bad": False,
            }
            META_DIRTY = True
    return full_path, mtime_i, size, images


def _enqueue_warm(rel: str, full_path: str, mtime_i: int, size: int):
    with WARM_QUEUED_LOCK:
        if rel in WARM_QUEUED:
            return
        WARM_QUEUED.add(rel)
    WARM_QUEUE.put((rel, full_path, mtime_i, size))


def _warmup_worker():
    time.sleep(1.5)
    processed = 0
    while True:
        try:
            rel, full_path, mtime_i, size = WARM_QUEUE.get(timeout=5.0)
        except queue.Empty:
            if processed > 0:
                save_meta_cache()
                with SCAN_LOCK:
                    snap = list(SCAN_CACHE[1]) if SCAN_CACHE is not None else None
                if snap:
                    save_comics_snapshot(snap)
                processed = 0
            continue
        try:
            _wait_for_idle_io()
            thumb_key = thumb_key_for_rel(rel)
            thumb_path = os.path.join(THUMB_DIR, f"{thumb_key}.jpg")
            with META_LOCK:
                cached = META_CACHE.get(rel)
            meta_ok = bool(cached and cached.get("mtime") == mtime_i and cached.get("size") == size)
            if meta_ok and (os.path.exists(thumb_path) or cached.get("bad")):
                continue
            if os.path.exists(full_path):
                entry = inspect_comic(rel, full_path, mtime_i, size, generate_thumb=True)
                pages_n = int(entry.get("pages") or 0)
                if pages_n > 0:
                    with SCAN_LOCK:
                        if SCAN_CACHE is not None:
                            for item in SCAN_CACHE[1]:
                                if item["rel"] == rel:
                                    item["pages"] = pages_n
                                    lib = LIB_MAP.get(item["source"]) or {}
                                    if not lib.get("series_mode"):
                                        if pages_n <= 40 and "短篇" not in item["tags"]:
                                            item["tags"].append("短篇")
                                        elif pages_n >= 120 and "长篇" not in item["tags"]:
                                            item["tags"].append("长篇")
                                    break
                processed += 1
                if processed >= 20:
                    save_meta_cache()
                    with SCAN_LOCK:
                        snap = list(SCAN_CACHE[1]) if SCAN_CACHE is not None else None
                    if snap:
                        save_comics_snapshot(snap)
                    processed = 0
                time.sleep(0.04)
        except Exception:
            pass
        finally:
            with WARM_QUEUED_LOCK:
                WARM_QUEUED.discard(rel)
            WARM_QUEUE.task_done()


def _scandir_comics(root_real: str):
    """Fast recursive scandir yielding (full_path, mtime_i, size)."""
    stack = [root_real]
    while stack:
        cur = stack.pop()
        try:
            with os.scandir(cur) as it:
                for entry in it:
                    name = entry.name
                    if name.startswith((".", "@")) or name == "__MACOSX":
                        continue
                    try:
                        if entry.is_dir(follow_symlinks=False):
                            stack.append(entry.path)
                        elif name.lower().endswith(COMIC_EXTS) and entry.is_file(follow_symlinks=True):
                            st = entry.stat(follow_symlinks=True)
                            yield entry.path, int(st.st_mtime), int(st.st_size)
                    except OSError:
                        continue
        except OSError:
            continue


def _do_scan_disk() -> list[dict]:
    global SCAN_CACHE
    with META_LOCK:
        meta_snap = dict(META_CACHE)
    try:
        existing_thumbs = set(os.listdir(THUMB_DIR))
    except OSError:
        existing_thumbs = set()

    items = []
    need_warm_priority = []
    need_warm_series = []

    with _UserIOGuard():
        for lib in LIBRARIES:
            source = lib["id"]
            root = lib["path"]
            if not root or not os.path.isdir(root):
                continue
            root_real = os.path.realpath(root)
            is_series_lib = bool(lib.get("series_mode"))
            for full_path, mtime_i, size in _scandir_comics(root_real):
                rel_sub = os.path.relpath(full_path, root_real).replace(os.sep, "/")
                rel = f"{source}/{rel_sub}"
                thumb_key = thumb_key_for_rel(rel)
                THUMB_KEY_TO_REL[thumb_key] = rel

                meta = meta_snap.get(rel)
                if meta and meta.get("mtime") == mtime_i and meta.get("size") == size:
                    if meta.get("bad"):
                        continue
                    pages = int(meta.get("pages") or 0)
                    ci_meta = meta
                    if f"{thumb_key}.jpg" not in existing_thumbs:
                        (need_warm_series if is_series_lib else need_warm_priority).append(
                            (mtime_i, rel, full_path, mtime_i, size)
                        )
                else:
                    pages = 0
                    ci_meta = None
                    (need_warm_series if is_series_lib else need_warm_priority).append(
                        (mtime_i, rel, full_path, mtime_i, size)
                    )

                title, author, series, tags = parse_comic_metadata(rel, full_path, ci_meta=ci_meta, pages=pages)
                items.append(
                    {
                        "rel": rel,
                        "id": comic_id_for_rel(rel),
                        "source": source,
                        "source_name": lib["name"],
                        "readonly": bool(lib["readonly"]),
                        "series": series,
                        "title": title,
                        "author": author,
                        "tags": tags,
                        "pages": pages,
                        "size_mb": round(size / 1048576.0, 2),
                        "mtime": mtime_i,
                        "date": datetime.fromtimestamp(mtime_i).strftime("%Y-%m-%d"),
                        "thumb_key": thumb_key,
                    }
                )

    items.sort(key=lambda x: x["mtime"], reverse=True)

    need_warm_priority.sort(key=lambda t: t[0], reverse=True)
    for _, rel, full_path, mtime_i, size in need_warm_priority:
        _enqueue_warm(rel, full_path, mtime_i, size)
    need_warm_series.sort(key=lambda t: t[1])
    for _, rel, full_path, mtime_i, size in need_warm_series:
        _enqueue_warm(rel, full_path, mtime_i, size)

    with SCAN_LOCK:
        SCAN_CACHE = (time.time(), items)
    save_comics_snapshot(items)
    return items


def _trigger_bg_scan() -> threading.Event:
    global SCAN_REFRESHING
    with SCAN_LOCK:
        if SCAN_REFRESHING is not None:
            return SCAN_REFRESHING
        ev = threading.Event()
        SCAN_REFRESHING = ev

    def _runner():
        global SCAN_REFRESHING
        try:
            _do_scan_disk()
        except Exception:
            pass
        finally:
            with SCAN_LOCK:
                SCAN_REFRESHING = None
            ev.set()

    threading.Thread(target=_runner, name="comic-scan", daemon=True).start()
    return ev


def scan_comics(force_refresh: bool = False) -> list[dict]:
    """Stale-while-revalidate comic scan backed by SSD snapshot."""
    now = time.time()
    with SCAN_LOCK:
        cached = SCAN_CACHE

    if cached is not None:
        ts, items = cached
        if not force_refresh and (now - ts) < SCAN_CACHE_TTL:
            return items
        ev = _trigger_bg_scan()
        if force_refresh:
            ev.wait(timeout=2.5)
            with SCAN_LOCK:
                return SCAN_CACHE[1] if SCAN_CACHE is not None else items
        return items

    return _do_scan_disk()


def build_single_comic_info(rel: str) -> dict | None:
    resolved = resolve_rel(rel)
    if not resolved:
        return None
    source, _, full_path = resolved
    if not os.path.isfile(full_path):
        return None
    try:
        st = os.stat(full_path)
    except OSError:
        return None
    mtime_i, size = int(st.st_mtime), int(st.st_size)
    with META_LOCK:
        meta = META_CACHE.get(rel)
    if not meta or meta.get("mtime") != mtime_i or meta.get("size") != size:
        meta = inspect_comic(rel, full_path, mtime_i, size, generate_thumb=True)
    pages = int(meta.get("pages") or 0)
    title, author, series, tags = parse_comic_metadata(rel, full_path, ci_meta=meta, pages=pages)
    lib = LIB_MAP.get(source) or {}
    return {
        "rel": rel,
        "id": comic_id_for_rel(rel),
        "source": source,
        "source_name": lib.get("name", source),
        "readonly": bool(lib.get("readonly", False)),
        "series": series,
        "title": title,
        "author": author,
        "tags": tags,
        "pages": pages,
        "size_mb": round(size / 1048576.0, 2),
        "mtime": mtime_i,
        "date": datetime.fromtimestamp(mtime_i).strftime("%Y-%m-%d"),
        "thumb_key": thumb_key_for_rel(rel),
    }


# ---------------------------------------------------------------------------
# Optional Android OTA Self-Update Hosting (reads <data_dir>/apks/)
# ---------------------------------------------------------------------------
def _read_app_update_manifest() -> dict:
    for path in (APP_UPDATE_FILE, os.path.join(DATA_DIR, "app_update.json")):
        if os.path.isfile(path):
            try:
                with open(path, "r", encoding="utf-8") as f:
                    data = json.load(f)
                if isinstance(data, dict):
                    return data
            except Exception:
                continue
    return {}


def _resolve_apk_target(manifest: dict | None = None) -> tuple[str, str] | None:
    """Resolve (filename, abs_path) from data/apks/ (or data/) preferring manifest apk_file, else highest semver."""
    if manifest is None:
        manifest = _read_app_update_manifest()

    search_dirs = [os.path.realpath(APKS_DIR), os.path.realpath(DATA_DIR)]
    req_name = str(manifest.get("apk_file") or "").strip()
    if req_name and "/" not in req_name and "\\" not in req_name and req_name == os.path.basename(req_name) and req_name.lower().endswith(".apk"):
        for d in search_dirs:
            cand = os.path.realpath(os.path.join(d, req_name))
            if cand.startswith(d + os.sep) and os.path.isfile(cand):
                return req_name, cand

    best = None
    for d in search_dirs:
        if not os.path.isdir(d):
            continue
        try:
            for fn in os.listdir(d):
                m = APK_SEMVER_RE.match(fn)
                if not m:
                    continue
                full = os.path.join(d, fn)
                if not os.path.isfile(full):
                    continue
                ver_tuple = tuple(int(x) for x in m.group(1).split("."))
                if best is None or ver_tuple > best[0]:
                    best = (ver_tuple, fn, full)
        except OSError:
            continue
    return (best[1], best[2]) if best else None


def _get_apk_stats_and_sha256(fpath: str) -> tuple[int, str, float] | None:
    try:
        st = os.stat(fpath)
    except OSError:
        return None
    cache_key = (fpath, int(st.st_mtime_ns), int(st.st_size))
    with _APK_HASH_LOCK:
        hit = _APK_HASH_CACHE.get(cache_key)
        if hit is not None:
            return hit[0], hit[1], st.st_mtime
    h = hashlib.sha256()
    try:
        with open(fpath, "rb") as f:
            while True:
                chunk = f.read(262144)
                if not chunk:
                    break
                h.update(chunk)
    except OSError:
        return None
    digest = h.hexdigest()
    size_bytes = int(st.st_size)
    with _APK_HASH_LOCK:
        _APK_HASH_CACHE.clear()
        _APK_HASH_CACHE[cache_key] = (size_bytes, digest)
    return size_bytes, digest, st.st_mtime


def build_app_update_payload() -> dict | None:
    manifest = _read_app_update_manifest()
    target = _resolve_apk_target(manifest)
    if not target:
        return None
    fname, fpath = target
    stats = _get_apk_stats_and_sha256(fpath)
    if not stats:
        return None
    size_bytes, sha256_hex, mtime = stats

    m_ver = APK_SEMVER_RE.match(fname)
    fallback_vname = m_ver.group(1) if m_ver else "1.0.0"
    if fallback_vname.count(".") == 1:
        fallback_vname += ".0"

    version_code = int(manifest.get("version_code") or 1)
    version_name = str(manifest.get("version_name") or fallback_vname)
    changelog = str(manifest.get("changelog") or "")
    published_at = str(
        manifest.get("published_at") or datetime.fromtimestamp(mtime).strftime("%Y-%m-%dT%H:%M:%S")
    )
    return {
        "ok": True,
        "app_id": str(manifest.get("app_id") or "com.nascomic.app"),
        "version_code": version_code,
        "version_name": version_name,
        "changelog": changelog,
        "size_bytes": size_bytes,
        "sha256": sha256_hex,
        "download_path": "/download-apk",
        "published_at": published_at,
    }


def _cleanup_empty_parent_dirs(start_dir: str, root_real: str):
    """Remove empty parent dirs strictly deeper than library root."""
    cur = os.path.realpath(start_dir)
    while cur != root_real and cur.startswith(root_real + os.sep):
        try:
            entries = os.listdir(cur)
        except OSError:
            break
        non_junk = [e for e in entries if e.lower() not in JUNK_FILES]
        if non_junk:
            break
        for e in entries:
            try:
                os.unlink(os.path.join(cur, e))
            except OSError:
                pass
        try:
            os.rmdir(cur)
        except OSError:
            break
        cur = os.path.dirname(cur)


# ---------------------------------------------------------------------------
# Remote Login Page (401 HTML when API token authentication is active)
# ---------------------------------------------------------------------------
AUTH_LOGIN_HTML = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>NasComic · 访问验证</title>
<style>
body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#0B0B0F;color:#F2F3F7;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;padding:16px}
.box{width:100%;max-width:360px;background:#151621;border:1px solid #26283A;border-radius:16px;padding:24px}
h1{margin:0 0 8px;font-size:18px;color:#FB7299}
p{margin:0 0 16px;font-size:13px;color:#8C90A6}
input{width:100%;box-sizing:border-box;background:#0B0B0F;border:1px solid #26283A;border-radius:10px;padding:10px 12px;color:#fff;font-size:14px;outline:none;margin-bottom:12px}
input:focus{border-color:#FB7299}
button{width:100%;background:#FB7299;border:none;border-radius:10px;padding:10px;color:#fff;font-weight:700;font-size:14px;cursor:pointer}
</style>
</head>
<body>
<form class="box" method="GET" action="/">
  <h1>NasComic · 访问验证</h1>
  <p>请输入 API Token 以继续（将保存 30 天安全登录态）。</p>
  <input type="password" name="token" placeholder="输入 API Token" required autofocus>
  <button type="submit">验证并进入</button>
</form>
</body>
</html>
"""

# ---------------------------------------------------------------------------
# Dark-Mode Responsive Web UI (GET /) — Dynamic Multi-Library + Lossless Reader
# ---------------------------------------------------------------------------
INDEX_HTML = r"""<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>NasComic · 轻量无损漫画库</title>
<style>
:root{
  --bg:#0B0B0F;--card:#151621;--card2:#1D1F2E;--text:#F2F3F7;--muted:#8C90A6;
  --pink:#FB7299;--gold:#FFB020;--danger:#F04859;--border:#26283A;--ok:#2ECC71;
}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;background:var(--bg);color:var(--text);font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;overscroll-behavior:none}
button,input,select{font:inherit;color:inherit}
header{position:sticky;top:0;z-index:20;background:rgba(11,11,15,.92);backdrop-filter:blur(12px);border-bottom:1px solid var(--border);padding:10px 12px 8px}
.top-row{display:flex;gap:8px;align-items:center}
.brand{font-weight:800;font-size:16px;color:var(--pink);white-space:nowrap}
.search{flex:1;min-width:100px;background:var(--card);border:1px solid var(--border);border-radius:10px;padding:7px 11px;font-size:14px;outline:none}
.search:focus{border-color:var(--pink)}
.btn{background:var(--card2);border:1px solid var(--border);border-radius:10px;padding:7px 10px;font-size:13px;cursor:pointer;white-space:nowrap}
.btn:hover{border-color:#444866}
.btn.pink{background:var(--pink);border-color:var(--pink);color:#fff;font-weight:600}
.btn.danger{background:var(--danger);border-color:var(--danger);color:#fff;font-weight:600}
.tabs,.tags-bar{display:flex;gap:6px;overflow-x:auto;padding:8px 0 2px;scrollbar-width:none}
.tabs::-webkit-scrollbar,.tags-bar::-webkit-scrollbar{display:none}
.chip{background:var(--card);border:1px solid var(--border);border-radius:999px;padding:5px 11px;font-size:12px;color:var(--muted);cursor:pointer;white-space:nowrap;flex-shrink:0}
.chip.active{background:rgba(251,114,153,.18);border-color:var(--pink);color:#fff;font-weight:600}
.chip.custom{border-style:dashed}
.meta-bar{display:flex;justify-content:space-between;align-items:center;padding:6px 12px;font-size:12px;color:var(--muted)}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(160px,1fr));gap:10px;padding:6px 12px 80px}
@media(max-width:480px){.grid{grid-template-columns:repeat(2,1fr);gap:8px;padding:6px 8px 80px}}
.card{background:var(--card);border:1px solid var(--border);border-radius:12px;overflow:hidden;display:flex;flex-direction:column;position:relative;cursor:pointer;transition:transform .12s}
.card:active{transform:scale(.98)}
.thumb-wrap{position:relative;aspect-ratio:3/4;background:#10111A;overflow:hidden}
.thumb-wrap img{width:100%;height:100%;object-fit:cover;display:block}
.badge{position:absolute;font-size:11px;padding:2px 6px;border-radius:6px;background:rgba(0,0,0,.72);color:#fff;backdrop-filter:blur(4px)}
.badge.pages{right:6px;bottom:6px;font-weight:600}
.badge.src{left:6px;top:6px;color:#cfd3e6}
.badge.flags{right:6px;top:6px;display:flex;gap:4px;background:transparent;padding:0}
.flag-pill{background:rgba(0,0,0,.72);padding:2px 5px;border-radius:6px;font-size:11px}
.card-body{padding:8px;display:flex;flex-direction:column;gap:4px;flex:1}
.card-title{font-size:13px;font-weight:600;line-height:1.3;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.card-sub{font-size:11px;color:var(--muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.card-tags{display:flex;gap:4px;flex-wrap:wrap;margin-top:2px}
.mini-tag{font-size:10px;padding:1px 5px;border-radius:4px;background:var(--card2);color:#b9bdd4}
.card-actions{display:flex;border-top:1px solid var(--border);background:#12131d}
.card-actions button{flex:1;border:none;background:transparent;padding:6px 0;font-size:13px;cursor:pointer;color:var(--muted)}
.card-actions button.on-like{color:var(--pink)}
.card-actions button.on-fav{color:var(--gold)}
.card-actions button.del:hover{color:var(--danger)}

/* Reader overlay */
#reader{position:fixed;inset:0;z-index:100;background:#000;display:none;flex-direction:column}
#reader.open{display:flex}
.r-top,.r-bot{position:fixed;left:0;right:0;z-index:110;background:rgba(11,11,15,.88);backdrop-filter:blur(10px);transition:opacity .2s,transform .2s}
.r-top{top:0;display:flex;align-items:center;gap:8px;padding:10px 12px;border-bottom:1px solid var(--border)}
.r-bot{bottom:0;display:flex;align-items:center;justify-content:space-around;gap:6px;padding:8px 10px calc(8px + env(safe-area-inset-bottom));border-top:1px solid var(--border)}
#reader.hud-hidden .r-top{opacity:0;pointer-events:none;transform:translateY(-100%)}
#reader.hud-hidden .r-bot{opacity:0;pointer-events:none;transform:translateY(100%)}
.r-title{flex:1;min-width:0;font-size:13px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.r-progress{font-size:12px;color:var(--pink);font-weight:700;white-space:nowrap}
.r-stage{flex:1;overflow-y:auto;overflow-x:hidden;-webkit-overflow-scrolling:touch;display:flex;flex-direction:column;align-items:center}
.r-stage.pager{overflow:hidden;justify-content:center;position:relative}
.r-page{width:100%;max-width:1080px;display:block;min-height:240px;background:#0e0f15;object-fit:contain}
.r-stage.pager .r-page{max-height:100vh;width:auto;max-width:100vw;min-height:0}
.r-act{flex:1;display:flex;flex-direction:column;align-items:center;gap:2px;background:var(--card2);border:1px solid var(--border);border-radius:10px;padding:6px 4px;font-size:11px;cursor:pointer;color:var(--text)}
.r-act.active-like{border-color:var(--pink);color:var(--pink);background:rgba(251,114,153,.15)}
.r-act.active-fav{border-color:var(--gold);color:var(--gold);background:rgba(255,176,32,.15)}
.r-act.danger{border-color:rgba(240,72,89,.5);color:#ff6b7a}

/* Modal */
.modal-bg{position:fixed;inset:0;z-index:200;background:rgba(0,0,0,.72);display:none;align-items:flex-end;justify-content:center}
.modal-bg.open{display:flex}
.modal{width:100%;max-width:560px;max-height:80vh;background:var(--card);border:1px solid var(--border);border-radius:16px 16px 0 0;padding:14px;display:flex;flex-direction:column;gap:10px;overflow:hidden}
.modal-head{display:flex;justify-content:space-between;align-items:center;font-weight:700}
.modal-list{overflow-y:auto;display:flex;flex-direction:column;gap:8px}
.hist-item{display:flex;gap:10px;background:var(--card2);padding:8px;border-radius:10px;align-items:center}
.hist-item img{width:46px;height:62px;object-fit:cover;border-radius:6px;background:#0e0f15;flex-shrink:0}
.toast{position:fixed;top:64px;left:50%;transform:translateX(-50%);z-index:300;background:rgba(21,22,33,.95);border:1px solid var(--pink);color:#fff;padding:8px 14px;border-radius:999px;font-size:13px;display:none}
.toast.show{display:block}
</style>
</head>
<body>
<header>
  <div class="top-row">
    <div class="brand">NasComic</div>
    <input id="q" class="search" placeholder="搜索标题 / 作者 / 系列 / 标签..." autocomplete="off">
    <select id="sort" class="btn">
      <option value="mtime">最新</option>
      <option value="random">随机</option>
      <option value="pages_asc">页数少</option>
      <option value="size_desc">最大</option>
    </select>
    <button class="btn" id="btnRefresh" title="重新扫描">↻</button>
    <button class="btn" id="btnHist">历史</button>
  </div>
  <div class="tabs" id="sourceTabs"></div>
  <div class="tags-bar" id="tagsBar"></div>
</header>

<div class="meta-bar">
  <span id="countText">加载中...</span>
  <label style="display:flex;align-items:center;gap:4px;cursor:pointer">
    <input type="checkbox" id="fastDelToggle"> 极速免确认删
  </label>
</div>
<div class="grid" id="grid"></div>

<!-- Reader -->
<div id="reader">
  <div class="r-top">
    <button class="btn" id="rClose">←</button>
    <div class="r-title" id="rTitle"></div>
    <div class="r-progress" id="rProg">0/0</div>
    <button class="btn" id="rMode">竖滑</button>
  </div>
  <div class="r-stage" id="rStage"></div>
  <div class="r-bot">
    <button class="r-act" id="rLike"><span>👍</span><span>喜欢</span></button>
    <button class="r-act" id="rFav"><span>⭐</span><span>收藏</span></button>
    <button class="r-act" id="rTag"><span>🏷</span><span>标签</span></button>
    <button class="r-act danger" id="rDel"><span>🗑</span><span>删并下一本</span></button>
    <button class="r-act" id="rNext"><span>⏭</span><span>下一本</span></button>
  </div>
</div>

<!-- Tag Picker Modal -->
<div class="modal-bg" id="tagModal">
  <div class="modal">
    <div class="modal-head"><span>管理自定义标签</span><button class="btn" onclick="closeModal('tagModal')">关闭</button></div>
    <div style="display:flex;gap:6px">
      <input id="newTagInput" class="search" placeholder="输入新标签名...">
      <button class="btn pink" id="btnAddTag">添加</button>
    </div>
    <div id="tagPickerChips" style="display:flex;flex-wrap:wrap;gap:8px;padding:4px 0"></div>
  </div>
</div>

<!-- History Modal -->
<div class="modal-bg" id="histModal">
  <div class="modal">
    <div class="modal-head">
      <span>阅读与删除历史</span>
      <div style="display:flex;gap:6px">
        <button class="btn" id="btnClearDelHist">清理已删</button>
        <button class="btn" onclick="closeModal('histModal')">关闭</button>
      </div>
    </div>
    <div class="modal-list" id="histList"></div>
  </div>
</div>

<div class="toast" id="toast"></div>

<script>
let allComics = [], filtered = [], libraries = [], libMap = new Map(), topTags = [], allCustomTags = [];
let curSrc = 'all', selectedTags = new Set(), selectedSeries = '', curComic = null, curPages = [], curPageIdx = 0;
let readerMode = localStorage.getItem('comic_mode') || 'vertical';
let fastDelete = localStorage.getItem('comic_fast_del') === '1';
let savePageTimer = null;

const $ = id => document.getElementById(id);
$('fastDelToggle').checked = fastDelete;
$('fastDelToggle').onchange = e => { fastDelete = e.target.checked; localStorage.setItem('comic_fast_del', fastDelete ? '1' : '0'); };

function toast(msg){
  const t = $('toast'); t.textContent = msg; t.classList.add('show');
  clearTimeout(t._tm); t._tm = setTimeout(() => t.classList.remove('show'), 2200);
}
async function api(url, body){
  const opt = body ? {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(body)} : {};
  const r = await fetch(url, opt);
  return r.json();
}
function closeModal(id){ $(id).classList.remove('open'); }
function natCmp(a, b){ return a.localeCompare(b, 'zh-CN', {numeric:true, sensitivity:'base'}); }
function esc(s){ return String(s||'').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c])); }
function isReadOnly(c){ const lib = libMap.get(c.source); return Boolean(c.readonly || (lib && lib.readonly)); }
function isCurSeriesMode(){ const lib = libMap.get(curSrc); return Boolean(lib && lib.series_mode); }
function srcLabel(s){ const lib = libMap.get(s); return lib ? lib.name : s; }

function renderSourceTabs(){
  const tabs = [
    {id: 'all', label: '全部'},
    ...libraries.map(l => ({id: l.id, label: l.readonly ? `🔒 ${l.name}` : l.name})),
    {id: 'liked', label: '👍 喜欢'},
    {id: 'fav', label: '⭐ 收藏'},
  ];
  if(!tabs.some(t => t.id === curSrc)) curSrc = 'all';
  $('sourceTabs').innerHTML = tabs.map(t =>
    `<div class="chip ${curSrc===t.id?'active':''}" data-src="${esc(t.id)}">${esc(t.label)}</div>`
  ).join('');
}

async function loadComics(refresh=false){
  $('countText').textContent = refresh ? '重新扫描中...' : '加载中...';
  const data = await api('/api/comics' + (refresh ? '?refresh=1' : ''));
  if(!data.ok){ toast('加载失败'); return; }
  allComics = data.comics || [];
  libraries = data.libraries || [];
  libMap = new Map(libraries.map(l => [l.id, l]));
  topTags = data.top_tags || [];
  allCustomTags = data.all_custom_tags || [];
  renderSourceTabs();
  renderTagsBar();
  applyFilter();
}

function renderTagsBar(){
  const bar = $('tagsBar');
  if(isCurSeriesMode()){
    const map = new Map();
    const inLib = allComics.filter(c => c.source === curSrc);
    for(const c of inLib){ map.set(c.series || '其他', (map.get(c.series || '其他') || 0) + 1); }
    const seriesList = [...map.entries()].sort((a,b) => b[1] - a[1]);
    let html = `<div class="chip ${selectedSeries===''?'active':''}" onclick="pickSeries('')">全部 (${inLib.length})</div>`;
    for(const [s, cnt] of seriesList){
      html += `<div class="chip ${selectedSeries===s?'active':''}" onclick="pickSeries(${JSON.stringify(s)})">${esc(s)} <span style="opacity:.6">${cnt}</span></div>`;
    }
    bar.innerHTML = html;
    return;
  }
  let html = '';
  if(selectedTags.size > 0) html += `<div class="chip active" onclick="clearTags()">✕ 清除(${selectedTags.size})</div>`;
  for(const t of allCustomTags){
    const act = selectedTags.has(t) ? 'active' : '';
    html += `<div class="chip custom ${act}" onclick="toggleFilterTag(${JSON.stringify(t)})">🏷 ${esc(t)}</div>`;
  }
  for(const x of topTags.slice(0, 35)){
    const act = selectedTags.has(x.tag) ? 'active' : '';
    html += `<div class="chip ${act}" onclick="toggleFilterTag(${JSON.stringify(x.tag)})">${esc(x.tag)} <span style="opacity:.6">${x.count}</span></div>`;
  }
  bar.innerHTML = html;
}
function pickSeries(s){ selectedSeries = s; renderTagsBar(); applyFilter(); }
function toggleFilterTag(t){
  if(selectedTags.has(t)) selectedTags.delete(t); else selectedTags.add(t);
  renderTagsBar(); applyFilter();
}
function clearTags(){ selectedTags.clear(); renderTagsBar(); applyFilter(); }

function applyFilter(){
  const q = $('q').value.trim().toLowerCase();
  const sort = $('sort').value;
  const seriesMode = isCurSeriesMode();
  filtered = allComics.filter(c => {
    if(curSrc === 'liked'){ if(!c.is_liked) return false; }
    else if(curSrc === 'fav'){ if(!c.is_favorited) return false; }
    else if(curSrc !== 'all'){
      if(c.source !== curSrc) return false;
      if(seriesMode && selectedSeries && c.series !== selectedSeries) return false;
    }
    if(!seriesMode && selectedTags.size > 0){
      const allT = new Set([...(c.tags||[]), ...(c.custom_tags||[])]);
      for(const t of selectedTags){ if(!allT.has(t)) return false; }
    }
    if(q){
      const hay = `${c.title} ${c.author} ${c.series||''} ${srcLabel(c.source)} ${(c.tags||[]).join(' ')} ${(c.custom_tags||[]).join(' ')}`.toLowerCase();
      if(!hay.includes(q)) return false;
    }
    return true;
  });
  if(seriesMode && sort === 'mtime'){
    filtered.sort((a,b) => natCmp(a.series||'', b.series||'') || natCmp(a.rel, b.rel));
  } else if(sort === 'mtime') filtered.sort((a,b) => b.mtime - a.mtime);
  else if(sort === 'pages_asc') filtered.sort((a,b) => (a.pages||99999) - (b.pages||99999));
  else if(sort === 'size_desc') filtered.sort((a,b) => b.size_mb - a.size_mb);
  else if(sort === 'random') filtered.sort(() => Math.random() - 0.5);
  $('countText').textContent = `共 ${filtered.length} 本 (总库 ${allComics.length})`;
  renderGrid();
}

function renderGrid(){
  const g = $('grid');
  if(!filtered.length){
    g.innerHTML = `<div style="grid-column:1/-1;text-align:center;padding:48px 16px;color:var(--muted)">暂无匹配的漫画文件<br><small>支持 .cbz / .zip / .epub / .pdf</small></div>`;
    return;
  }
  const slice = filtered.slice(0, 260);
  g.innerHTML = slice.map((c, idx) => {
    const ro = isReadOnly(c);
    const lib = libMap.get(c.source);
    const sub = (lib && lib.series_mode) ? (c.series || c.author || c.date) : (c.author || c.date);
    return `
    <div class="card" onclick="openReader(${idx})">
      <div class="thumb-wrap">
        <img loading="lazy" src="/cover/${c.thumb_key}.jpg" alt="">
        <div class="badge src">${esc(srcLabel(c.source))}</div>
        <div class="badge flags">
          ${c.is_liked?'<span class="flag-pill">👍</span>':''}
          ${c.is_favorited?'<span class="flag-pill">⭐</span>':''}
          ${c.last_page>0?'<span class="flag-pill">已读</span>':''}
        </div>
        <div class="badge pages">${c.pages?c.pages+'P':'...'} · ${c.size_mb}M</div>
      </div>
      <div class="card-body">
        <div class="card-title">${esc(c.title)}</div>
        <div class="card-sub">${esc(sub)}</div>
        <div class="card-tags">${[...(c.custom_tags||[]), ...(c.tags||[])].slice(0,4).map(t=>`<span class="mini-tag">${esc(t)}</span>`).join('')}</div>
      </div>
      <div class="card-actions" onclick="event.stopPropagation()">
        <button class="${c.is_liked?'on-like':''}" onclick="quickLike(${idx})">👍</button>
        <button class="${c.is_favorited?'on-fav':''}" onclick="quickFav(${idx})">⭐</button>
        ${!ro?`<button class="del" onclick="quickDelete(${idx})">🗑</button>`:''}
      </div>
    </div>`;
  }).join('');
}

async function quickLike(idx){
  const c = filtered[idx]; if(!c) return;
  const r = await api('/api/like', {rel: c.rel, value: !c.is_liked});
  if(r.ok){ c.is_liked = r.liked; renderGrid(); if(curComic && curComic.rel===c.rel) syncReaderHud(); }
}
async function quickFav(idx){
  const c = filtered[idx]; if(!c) return;
  const r = await api('/api/favorite', {rel: c.rel, value: !c.is_favorited});
  if(r.ok){ c.is_favorited = r.favorited; renderGrid(); if(curComic && curComic.rel===c.rel) syncReaderHud(); }
}
async function quickDelete(idx){
  const c = filtered[idx]; if(!c || isReadOnly(c)) return;
  if(!fastDelete && !confirm(`确定永久删除？\n${c.title}`)) return;
  const r = await api('/api/delete', {rel: c.rel});
  if(r.ok){
    toast(`已删除，释放 ${r.freed_mb} MB`);
    allComics = allComics.filter(x => x.rel !== c.rel);
    applyFilter();
  } else toast(r.error || '删除失败');
}

async function openReader(idx){
  const c = filtered[idx]; if(!c) return;
  curComic = c;
  $('reader').classList.add('open');
  $('reader').classList.remove('hud-hidden');
  document.body.style.overflow = 'hidden';
  $('rTitle').textContent = c.title;
  $('rProg').textContent = '加载...';
  $('rStage').innerHTML = '<div style="padding:40px;color:#888">正在读取页面...</div>';
  syncReaderHud();
  const data = await api('/api/pages?rel=' + encodeURIComponent(c.rel));
  if(!data.ok || !data.pages.length){ $('rStage').innerHTML = '<div style="padding:40px;color:#f66">无法读取漫画页面</div>'; return; }
  curPages = data.pages;
  c.pages = curPages.length;
  curPageIdx = Math.min(c.last_page || 0, curPages.length - 1);
  api('/api/read', {rel: c.rel, page: curPageIdx});
  renderReaderPages();
}

function syncReaderHud(){
  if(!curComic) return;
  $('rLike').classList.toggle('active-like', !!curComic.is_liked);
  $('rFav').classList.toggle('active-fav', !!curComic.is_favorited);
  $('rDel').style.display = isReadOnly(curComic) ? 'none' : '';
  $('rMode').textContent = readerMode === 'vertical' ? '竖滑' : '翻页';
  $('rProg').textContent = curPages.length ? `${curPageIdx+1}/${curPages.length}` : '0/0';
}

function renderReaderPages(){
  const stage = $('rStage');
  stage.className = 'r-stage' + (readerMode === 'pager' ? ' pager' : '');
  if(readerMode === 'vertical'){
    stage.innerHTML = curPages.map(p => `<img class="r-page" data-idx="${p.index}" loading="lazy" src="${p.url}" alt="P${p.index+1}">`).join('');
    if(curPageIdx > 0){
      const el = stage.querySelector(`img[data-idx="${curPageIdx}"]`);
      if(el) setTimeout(() => el.scrollIntoView({behavior:'instant'}), 50);
    }
  } else {
    const p = curPages[curPageIdx];
    stage.innerHTML = `<img class="r-page" src="${p.url}" alt="P${p.index+1}">`;
    for(let k=1; k<=3; k++){
      if(curPages[curPageIdx+k]){ const im = new Image(); im.src = curPages[curPageIdx+k].url; }
    }
  }
  syncReaderHud();
}

function scheduleSavePage(p){
  if(!curComic) return;
  curComic.last_page = p;
  clearTimeout(savePageTimer);
  savePageTimer = setTimeout(() => { if(curComic) api('/api/read', {rel: curComic.rel, page: p}); }, 600);
}

$('rStage').addEventListener('scroll', () => {
  if(readerMode !== 'vertical' || !curPages.length) return;
  const imgs = $('rStage').querySelectorAll('img.r-page');
  const mid = window.innerHeight * 0.4;
  for(const im of imgs){
    const r = im.getBoundingClientRect();
    if(r.top <= mid && r.bottom >= mid){
      const idx = parseInt(im.dataset.idx, 10);
      if(idx !== curPageIdx){ curPageIdx = idx; $('rProg').textContent = `${idx+1}/${curPages.length}`; scheduleSavePage(idx); }
      break;
    }
  }
});

$('rStage').addEventListener('click', e => {
  if(readerMode === 'pager'){
    const x = e.clientX / window.innerWidth;
    if(x < 0.28){ if(curPageIdx > 0){ curPageIdx--; renderReaderPages(); scheduleSavePage(curPageIdx); } return; }
    if(x > 0.72){ if(curPageIdx < curPages.length - 1){ curPageIdx++; renderReaderPages(); scheduleSavePage(curPageIdx); } return; }
  }
  $('reader').classList.toggle('hud-hidden');
});

$('rClose').onclick = () => {
  if(curComic) api('/api/read', {rel: curComic.rel, page: curPageIdx});
  $('reader').classList.remove('open');
  document.body.style.overflow = '';
  curComic = null;
  renderGrid();
};
$('rMode').onclick = () => {
  readerMode = readerMode === 'vertical' ? 'pager' : 'vertical';
  localStorage.setItem('comic_mode', readerMode);
  renderReaderPages();
};
$('rLike').onclick = async () => {
  if(!curComic) return;
  const r = await api('/api/like', {rel: curComic.rel, value: !curComic.is_liked});
  if(r.ok){ curComic.is_liked = r.liked; syncReaderHud(); toast(r.liked ? '👍 已喜欢' : '取消喜欢'); }
};
$('rFav').onclick = async () => {
  if(!curComic) return;
  const r = await api('/api/favorite', {rel: curComic.rel, value: !curComic.is_favorited});
  if(r.ok){ curComic.is_favorited = r.favorited; syncReaderHud(); toast(r.favorited ? '⭐ 已收藏' : '取消收藏'); }
};
$('rNext').onclick = () => {
  if(!curComic) return;
  const idx = filtered.findIndex(x => x.rel === curComic.rel);
  if(idx >= 0 && idx + 1 < filtered.length) openReader(idx + 1);
  else toast('已经是最后一本了');
};
$('rDel').onclick = async () => {
  if(!curComic || isReadOnly(curComic)) return;
  if(!fastDelete && !confirm(`删除并跳下一本？\n${curComic.title}`)) return;
  const idx = filtered.findIndex(x => x.rel === curComic.rel);
  const rel = curComic.rel;
  const r = await api('/api/delete', {rel});
  if(!r.ok){ toast(r.error || '删除失败'); return; }
  toast(`🗑 已删 (-${r.freed_mb}MB)`);
  allComics = allComics.filter(x => x.rel !== rel);
  applyFilter();
  if(filtered.length > 0) openReader(Math.min(Math.max(0, idx), filtered.length - 1));
  else $('rClose').click();
};
$('rTag').onclick = () => {
  if(!curComic) return;
  renderTagPicker();
  $('tagModal').classList.add('open');
};

function renderTagPicker(){
  const cur = new Set(curComic.custom_tags || []);
  $('tagPickerChips').innerHTML = allCustomTags.map(t => `
    <div class="chip ${cur.has(t)?'active':''}" onclick="toggleComicTag(${JSON.stringify(t)})">${cur.has(t)?'✓ ':''}${esc(t)}</div>
  `).join('');
}
async function toggleComicTag(t){
  if(!curComic) return;
  const has = (curComic.custom_tags || []).includes(t);
  const r = await api('/api/tag', {rel: curComic.rel, tag: t, value: !has});
  if(r.ok){ curComic.custom_tags = r.tags; renderTagPicker(); renderGrid(); }
}
$('btnAddTag').onclick = async () => {
  const t = $('newTagInput').value.trim(); if(!t) return;
  const r = await api('/api/tags/add', {tag: t});
  if(r.ok){ allCustomTags = r.all_custom_tags; $('newTagInput').value = ''; renderTagsBar(); if(curComic) renderTagPicker(); }
};

$('btnHist').onclick = async () => {
  const d = await api('/api/state');
  const list = d.history || [];
  $('histList').innerHTML = list.length ? list.map(h => `
    <div class="hist-item">
      <img src="/cover/${h.thumb_key}.jpg" alt="">
      <div style="flex:1;min-width:0">
        <div style="font-size:13px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">${esc(h.title)}</div>
        <div style="font-size:11px;color:var(--muted)">${h.status==='active'?'在库':'已删除'} · P${(h.last_page||0)+1}/${h.pages||'?'} · ${h.size_mb}M</div>
      </div>
      ${h.status==='active'?`<button class="btn" onclick="openByRel(${JSON.stringify(h.rel)})">继续</button>`:''}
    </div>
  `).join('') : '<div style="padding:20px;color:var(--muted);text-align:center">暂无历史记录</div>';
  $('histModal').classList.add('open');
};
function openByRel(rel){
  closeModal('histModal');
  const idx = filtered.findIndex(x => x.rel === rel);
  if(idx >= 0) openReader(idx);
  else toast('该漫画不在当前筛选列表中');
}
$('btnClearDelHist').onclick = async () => {
  await api('/api/history/delete', {clear_deleted: true});
  toast('已清理已删除记录');
  $('btnHist').click();
};

$('sourceTabs').onclick = e => {
  const chip = e.target.closest('.chip'); if(!chip) return;
  curSrc = chip.dataset.src;
  selectedSeries = '';
  for(const el of $('sourceTabs').children) el.classList.toggle('active', el === chip);
  renderTagsBar();
  applyFilter();
};
$('q').oninput = () => applyFilter();
$('sort').onchange = () => applyFilter();
$('btnRefresh').onclick = () => loadComics(true);

document.addEventListener('keydown', e => {
  if(!$('reader').classList.contains('open')) return;
  if(e.key === 'Escape') $('rClose').click();
  else if(readerMode === 'pager' && e.key === 'ArrowRight' && curPageIdx < curPages.length - 1){ curPageIdx++; renderReaderPages(); scheduleSavePage(curPageIdx); }
  else if(readerMode === 'pager' && e.key === 'ArrowLeft' && curPageIdx > 0){ curPageIdx--; renderReaderPages(); scheduleSavePage(curPageIdx); }
});

loadComics(false);
</script>
</body>
</html>
"""


# ---------------------------------------------------------------------------
# HTTP Request Handler
# ---------------------------------------------------------------------------
class ComicHTTPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


class ComicHandler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        ts = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
        msg = fmt % args
        msg = re.sub(r"([?&]token=)[^&\s\"']+", r"\1***", msg)
        print(f"[{ts}] {self.address_string()} {msg}", flush=True)

    def _is_remote_host_match(self) -> bool:
        if not REMOTE_HOST:
            return False
        for hdr in ("X-Forwarded-Host", "Host"):
            val = (self.headers.get(hdr) or "").strip()
            if not val:
                continue
            host = val.split(",", 1)[0].strip().split(":", 1)[0].lower()
            if host == REMOTE_HOST:
                return True
        return False

    def _is_private_client(self) -> bool:
        xff = (self.headers.get("X-Forwarded-For") or "").strip()
        raw_ip = xff.split(",", 1)[0].strip() if xff else (self.client_address[0] if self.client_address else "")
        if not raw_ip:
            return False
        try:
            ip = ipaddress.ip_address(raw_ip)
            return bool(ip.is_private or ip.is_loopback or ip.is_link_local)
        except ValueError:
            return False

    def _requires_auth(self) -> bool:
        if not get_api_token():
            return False
        if self._is_remote_host_match():
            return True
        if LAN_NO_AUTH and self._is_private_client():
            return False
        return True

    def _extract_request_token(self, qs: dict) -> tuple[str, bool]:
        """Return (token, came_from_query)."""
        for hdr_name in ("X-API-Token", "X-Media-Token"):
            h_tok = (self.headers.get(hdr_name) or "").strip()
            if h_tok:
                return h_tok, False
        auth = (self.headers.get("Authorization") or "").strip()
        if auth.lower().startswith("bearer "):
            return auth[7:].strip(), False
        q_tok = (qs.get("token", [""])[0] or "").strip()
        if q_tok:
            return q_tok, True
        cookie_hdr = self.headers.get("Cookie") or ""
        if cookie_hdr:
            c = http.cookies.SimpleCookie()
            try:
                c.load(cookie_hdr)
                for cname in (AUTH_COOKIE_NAME, LEGACY_COOKIE_NAME):
                    if cname in c:
                        return c[cname].value.strip(), False
            except Exception:
                pass
        return "", False

    def _enforce_auth(self, path: str, qs: dict) -> bool:
        """Returns True if authorized to continue; sends 401/302 and returns False otherwise."""
        if not self._requires_auth():
            return True
        expected = get_api_token()
        provided, from_query = self._extract_request_token(qs)
        if expected and provided and hmac.compare_digest(provided, expected):
            if from_query and self.command == "GET" and path in ("/", "/index.html"):
                proto = (self.headers.get("X-Forwarded-Proto") or "").strip().lower()
                secure_flag = "; Secure" if proto == "https" else ""
                self.send_response(302)
                self.send_header(
                    "Set-Cookie",
                    f"{AUTH_COOKIE_NAME}={expected}; Path=/; Max-Age=2592000; HttpOnly{secure_flag}; SameSite=Lax",
                )
                self.send_header("Location", "/")
                self.send_header("Content-Length", "0")
                self.end_headers()
                return False
            return True

        self.close_connection = True
        if self.command == "GET" and path in ("/", "/index.html"):
            self._send_bytes(
                401,
                AUTH_LOGIN_HTML.encode("utf-8"),
                "text/html; charset=utf-8",
                {"Cache-Control": "no-store", "Connection": "close"},
            )
        else:
            self._send_json({"ok": False, "error": "unauthorized"}, 401, extra_headers={"Connection": "close"})
        return False

    def _send_bytes(self, status: int, data: bytes, content_type: str, extra_headers: dict | None = None):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, HEAD, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type, X-API-Token, X-Media-Token, Authorization")
        if extra_headers:
            for k, v in extra_headers.items():
                self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            try:
                self.wfile.write(data)
            except (BrokenPipeError, ConnectionResetError):
                pass

    def _send_json(self, obj: dict, status: int = 200, extra_headers: dict | None = None):
        raw = json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        hdrs = {"Cache-Control": "no-store"}
        if extra_headers:
            hdrs.update(extra_headers)
        self._send_bytes(status, raw, "application/json; charset=utf-8", hdrs)

    def _read_json_body(self) -> dict | None:
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0 or length > 2 * 1024 * 1024:
                return {} if length == 0 else None
            raw = self.rfile.read(length)
            data = json.loads(raw.decode("utf-8"))
            return data if isinstance(data, dict) else None
        except Exception:
            return None

    def do_OPTIONS(self):
        self._send_bytes(204, b"", "text/plain")

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        parsed = urllib.parse.urlsplit(self.path)
        path = parsed.path
        qs = urllib.parse.parse_qs(parsed.query, keep_blank_values=False)

        if path == "/api/health":
            with META_LOCK:
                meta_cnt = len(META_CACHE)
            self._send_json(
                {
                    "ok": True,
                    "port": PORT,
                    "libraries": len(LIBRARIES),
                    "cached_meta": meta_cnt,
                    "pymupdf": pymupdf is not None,
                }
            )
            return

        if not self._enforce_auth(path, qs):
            return

        if path == "/" or path == "/index.html":
            self._send_bytes(200, INDEX_HTML.encode("utf-8"), "text/html; charset=utf-8", {"Cache-Control": "no-cache"})
            return

        if path == "/api/config":
            self._send_json(
                {
                    "ok": True,
                    "libraries": public_libraries(),
                    "auth_enabled": bool(get_api_token()),
                }
            )
            return

        if path == "/api/app-update":
            payload = build_app_update_payload()
            if not payload:
                self._send_json({"ok": False, "error": "no apk available"}, 404)
                return
            self._send_json(payload)
            return

        if path == "/api/comics":
            if self.command == "HEAD":
                self._send_bytes(200, b"", "application/json; charset=utf-8", {"Cache-Control": "no-store"})
                return
            self._handle_get_comics(qs)
            return

        if path == "/api/state":
            self._handle_get_state()
            return

        if path == "/api/pages":
            self._handle_get_pages(qs)
            return

        if path.startswith("/cover/") and path.endswith(".jpg"):
            thumb_key = path[len("/cover/") : -len(".jpg")]
            self._handle_get_cover(thumb_key)
            return

        if path.startswith("/page/"):
            idx_str = path[len("/page/") :]
            self._handle_get_page(idx_str, qs)
            return

        if path == "/download-apk":
            self._handle_download_apk()
            return

        self._send_json({"ok": False, "error": "not found"}, 404)

    def do_POST(self):
        parsed = urllib.parse.urlsplit(self.path)
        path = parsed.path
        qs = urllib.parse.parse_qs(parsed.query, keep_blank_values=False)

        if not self._enforce_auth(path, qs):
            return

        body = self._read_json_body()
        if body is None:
            self.close_connection = True
            self._send_json({"ok": False, "error": "invalid json body"}, 400, extra_headers={"Connection": "close"})
            return

        if path == "/api/read":
            self._handle_post_read(body)
        elif path == "/api/like":
            self._handle_post_like_or_fav("likes", "liked", body)
        elif path == "/api/favorite":
            self._handle_post_like_or_fav("favorites", "favorited", body)
        elif path == "/api/tag":
            self._handle_post_tag(body)
        elif path == "/api/tags/add":
            self._handle_post_tags_add(body)
        elif path == "/api/tags/delete":
            self._handle_post_tags_delete(body)
        elif path == "/api/delete":
            self._handle_post_delete(body)
        elif path == "/api/history/delete":
            self._handle_post_history_delete(body)
        else:
            self.close_connection = True
            self._send_json({"ok": False, "error": "not found"}, 404, extra_headers={"Connection": "close"})

    # -- GET handlers --

    def _handle_get_comics(self, qs: dict):
        refresh = qs.get("refresh", ["0"])[0] in ("1", "true", "yes")
        base_items = scan_comics(force_refresh=refresh)
        state = db_get_all_state()
        like_set = state["like_set"]
        fav_set = state["fav_set"]
        custom_tags_map = state["custom_tags"]
        last_page_map = {h["rel"]: h["last_page"] for h in state["history"] if h.get("status") == "active"}
        read_set = set(last_page_map.keys())

        tag_counter: Counter = Counter()
        comics = []
        for item in base_items:
            rel = item["rel"]
            lib = LIB_MAP.get(item["source"]) or {}
            for t in item["tags"]:
                tag_counter[t] += 1
            comics.append(
                {
                    **item,
                    "source_name": lib.get("name", item["source"]),
                    "readonly": bool(lib.get("readonly", False)),
                    "custom_tags": custom_tags_map.get(rel, []),
                    "is_liked": rel in like_set,
                    "is_favorited": rel in fav_set,
                    "is_read": rel in read_set,
                    "last_page": last_page_map.get(rel, 0),
                }
            )

        top_tags = [{"tag": tag, "count": cnt} for tag, cnt in tag_counter.most_common(60)]
        self._send_json(
            {
                "ok": True,
                "libraries": public_libraries(),
                "comics": comics,
                "top_tags": top_tags,
                "all_custom_tags": state["all_custom_tags"],
            }
        )

    def _handle_get_state(self):
        state = db_get_all_state()
        self._send_json(
            {
                "ok": True,
                "likes": state["likes"],
                "favorites": state["favorites"],
                "custom_tags": state["custom_tags"],
                "all_custom_tags": state["all_custom_tags"],
                "history": state["history"],
            }
        )

    def _handle_get_cover(self, thumb_key: str):
        if not THUMB_KEY_RE.fullmatch(thumb_key):
            self._send_json({"ok": False, "error": "invalid thumb key"}, 400)
            return
        thumb_path = os.path.join(THUMB_DIR, f"{thumb_key}.jpg")
        if not os.path.exists(thumb_path):
            with _UserIOGuard():
                rel = THUMB_KEY_TO_REL.get(thumb_key)
                if not rel:
                    scan_comics(force_refresh=False)
                    rel = THUMB_KEY_TO_REL.get(thumb_key)
                if rel:
                    ensure_thumb_for_rel(rel)

        if not os.path.exists(thumb_path):
            self._send_json({"ok": False, "error": "cover not found"}, 404)
            return
        try:
            with open(thumb_path, "rb") as f:
                data = f.read()
        except OSError:
            self._send_json({"ok": False, "error": "cover read error"}, 404)
            return
        self._send_bytes(
            200,
            data,
            "image/jpeg",
            {"Cache-Control": "public, max-age=604800", "ETag": f'"{thumb_key}"'},
        )

    def _handle_get_pages(self, qs: dict):
        rel = (qs.get("rel", [""])[0] or "").strip()
        if not rel:
            self._send_json({"ok": False, "error": "missing rel"}, 400)
            return
        with _UserIOGuard():
            full_path, _, _, images = get_sorted_pages(rel)
        if not full_path:
            self._send_json({"ok": False, "error": "comic not found"}, 404)
            return
        encoded_rel = urllib.parse.quote(rel, safe="")
        pages = [
            {
                "index": i,
                "name": entry,
                "url": f"/page/{i}?rel={encoded_rel}",
            }
            for i, entry in enumerate(images)
        ]
        self._send_json({"ok": True, "rel": rel, "pages": pages})

    def _handle_get_page(self, idx_str: str, qs: dict):
        if not idx_str.isdigit():
            self._send_json({"ok": False, "error": "invalid page index"}, 400)
            return
        idx = int(idx_str)
        rel = (qs.get("rel", [""])[0] or "").strip()
        if not rel:
            self._send_json({"ok": False, "error": "missing rel"}, 400)
            return

        max_w = 0
        w_str = (qs.get("w", [""])[0] or "").strip()
        if w_str.isdigit():
            val = int(w_str)
            if val > 0:
                max_w = max(200, min(4096, val))

        with _UserIOGuard():
            full_path, mtime_i, size, images = get_sorted_pages(rel)
        if not full_path or idx < 0 or idx >= len(images):
            self._send_json({"ok": False, "error": "page not found"}, 404)
            return

        file_ext = os.path.splitext(full_path)[1].lower()
        if file_ext == ".pdf":
            with _UserIOGuard():
                raw, mime = render_pdf_page_bytes(full_path, mtime_i, size, idx, dpi=180)
            if not raw:
                self._send_json({"ok": False, "error": "failed to render pdf page"}, 500)
                return
            ext = ".jpg" if mime == "image/jpeg" else (".png" if mime == "image/png" else ".jpg")
        else:
            entry = images[idx]
            ext = os.path.splitext(entry)[1].lower()
            mime = IMAGE_MIME.get(ext, mimetypes.guess_type(entry)[0] or "application/octet-stream")
            try:
                with _UserIOGuard():
                    with zipfile.ZipFile(full_path, "r") as zf:
                        raw = zf.read(entry)
            except (zipfile.BadZipFile, KeyError, OSError, RuntimeError):
                self._send_json({"ok": False, "error": "failed to read page"}, 500)
                return

        # Default (max_w == 0): stream RAW ORIGINAL bytes with ZERO re-encoding and ZERO downscaling
        out_bytes = raw
        out_mime = mime
        if max_w > 0 and ext != ".gif":
            try:
                with Image.open(io.BytesIO(raw)) as img:
                    img = ImageOps.exif_transpose(img)
                    w, h = img.size
                    if w > max_w or ext in (".bmp", ".avif"):
                        if w > max_w:
                            new_h = max(1, int(round(h * (max_w / float(w)))))
                            img = img.resize((max_w, new_h), Image.Resampling.LANCZOS)
                        if img.mode != "RGB":
                            if img.mode in ("RGBA", "LA") or (img.mode == "P" and "transparency" in img.info):
                                bg = Image.new("RGB", img.size, (255, 255, 255))
                                rgba = img.convert("RGBA")
                                bg.paste(rgba, mask=rgba.split()[-1])
                                img = bg
                            else:
                                img = img.convert("RGB")
                        buf = io.BytesIO()
                        img.save(buf, format="JPEG", quality=92, subsampling=0, optimize=True)
                        out_bytes = buf.getvalue()
                        out_mime = "image/jpeg"
            except Exception:
                out_bytes = raw
                out_mime = mime

        etag = hashlib.md5(f"{rel}:{idx}:{max_w}:{len(out_bytes)}".encode("utf-8")).hexdigest()[:16]
        self._send_bytes(
            200,
            out_bytes,
            out_mime,
            {"Cache-Control": "public, max-age=86400", "ETag": f'"{etag}"'},
        )

    def _handle_download_apk(self):
        chosen = _resolve_apk_target()
        if not chosen:
            self._send_json({"ok": False, "error": "APK not available yet"}, 404)
            return
        fname, fpath = chosen
        try:
            st = os.stat(fpath)
            self.send_response(200)
            self.send_header("Content-Type", "application/vnd.android.package-archive")
            self.send_header("Content-Length", str(st.st_size))
            self.send_header("Content-Disposition", f'attachment; filename="{fname}"')
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Access-Control-Allow-Origin", "*")
            self.end_headers()
            if self.command != "HEAD":
                with open(fpath, "rb") as f:
                    while True:
                        chunk = f.read(262144)
                        if not chunk:
                            break
                        self.wfile.write(chunk)
        except (BrokenPipeError, ConnectionResetError):
            pass
        except OSError:
            self._send_json({"ok": False, "error": "APK read failed"}, 500)

    # -- POST handlers --

    def _handle_post_read(self, body: dict):
        rel = str(body.get("rel") or "").strip()
        if not rel:
            self._send_json({"ok": False, "error": "missing rel"}, 400)
            return
        info = build_single_comic_info(rel)
        if not info:
            self._send_json({"ok": False, "error": "comic not found"}, 404)
            return
        page = body.get("page")
        entry = db_record_read(info, page=page)
        self._send_json({"ok": True, "entry": entry})

    def _handle_post_like_or_fav(self, table: str, key_name: str, body: dict):
        rel = str(body.get("rel") or "").strip()
        if not rel:
            self._send_json({"ok": False, "error": "missing rel"}, 400)
            return
        val = body.get("value") if "value" in body else None
        result = db_toggle_flag(table, rel, val)
        self._send_json({"ok": True, "rel": rel, key_name: result})

    def _handle_post_tag(self, body: dict):
        rel = str(body.get("rel") or "").strip()
        tag = str(body.get("tag") or "").strip()
        if not rel or not tag:
            self._send_json({"ok": False, "error": "missing rel or tag"}, 400)
            return
        val = body.get("value") if "value" in body else None
        tags = db_toggle_tag(rel, tag, val)
        self._send_json({"ok": True, "rel": rel, "tags": tags})

    def _handle_post_tags_add(self, body: dict):
        tag = str(body.get("tag") or "").strip()
        if not tag:
            self._send_json({"ok": False, "error": "missing tag"}, 400)
            return
        all_tags = db_add_catalog_tag(tag)
        self._send_json({"ok": True, "all_custom_tags": all_tags})

    def _handle_post_tags_delete(self, body: dict):
        tag = str(body.get("tag") or "").strip()
        if not tag:
            self._send_json({"ok": False, "error": "missing tag"}, 400)
            return
        all_tags = db_delete_catalog_tag(tag)
        self._send_json({"ok": True, "all_custom_tags": all_tags})

    def _handle_post_delete(self, body: dict):
        rel = str(body.get("rel") or "").strip()
        if not rel:
            self._send_json({"ok": False, "error": "missing rel"}, 400)
            return
        resolved = resolve_rel(rel)
        if not resolved:
            self._send_json({"ok": False, "error": "invalid rel"}, 400)
            return
        source, root_real, full_path = resolved
        if source not in DELETABLE_SOURCES:
            self._send_json({"ok": False, "error": f"deletion forbidden for readonly library '{source}'"}, 403)
            return
        if not os.path.isfile(full_path):
            self._send_json({"ok": False, "error": "file not found"}, 404)
            return

        info = build_single_comic_info(rel)
        ensure_thumb_for_rel(rel)
        try:
            size_bytes = os.stat(full_path).st_size
        except OSError:
            size_bytes = 0
        freed_mb = round(size_bytes / 1048576.0, 2)

        try:
            os.unlink(full_path)
        except OSError as exc:
            self._send_json({"ok": False, "error": f"delete failed: {exc}"}, 500)
            return

        _cleanup_empty_parent_dirs(os.path.dirname(full_path), root_real)

        if info:
            db_mark_deleted(info)
        with META_LOCK:
            if rel in META_CACHE:
                del META_CACHE[rel]
                global META_DIRTY
                META_DIRTY = True
        with PAGE_CACHE_LOCK:
            for k in [k for k in PAGE_LIST_CACHE if k[0] == rel]:
                PAGE_LIST_CACHE.pop(k, None)
        remove_rel_from_scan_cache(rel)
        save_meta_cache()

        self._send_json({"ok": True, "rel": rel, "freed_mb": freed_mb})

    def _handle_post_history_delete(self, body: dict):
        clear_deleted = bool(body.get("clear_deleted"))
        rel = str(body.get("rel") or "").strip() or None
        if not clear_deleted and not rel:
            self._send_json({"ok": False, "error": "missing rel or clear_deleted"}, 400)
            return
        deleted = db_delete_history(rel=rel, clear_deleted=clear_deleted)
        self._send_json({"ok": True, "deleted": deleted})


def parse_cli_args():
    parser = argparse.ArgumentParser(description="NasComic — Lightweight lossless self-hosted comic server")
    parser.add_argument("-c", "--config", help="Path to config.yaml")
    parser.add_argument("--comic-dir", help="Quick zero-config comic directory path")
    parser.add_argument("--data-dir", help="Directory for SQLite DB, cover cache, and APKs")
    parser.add_argument("--host", help="Bind address (default: 0.0.0.0)")
    parser.add_argument("--port", type=int, help="Listen port (default: 18890)")
    return parser.parse_args()


def main():
    args = parse_cli_args()
    configure_runtime(
        config_path=args.config,
        comic_dir_override=args.comic_dir,
        data_dir_override=args.data_dir,
        host_override=args.host,
        port_override=args.port,
    )
    init_db()
    load_meta_cache()
    load_comics_snapshot()

    t = threading.Thread(target=_warmup_worker, name="comic-warmer-0", daemon=True)
    t.start()

    _trigger_bg_scan()

    server = ComicHTTPServer((HOST, PORT), ComicHandler)
    lib_summary = ", ".join(
        f"{l['id']}({'RO' if l['readonly'] else 'RW'}):{l['path']}" for l in LIBRARIES
    ) or "(no libraries configured — set NASCOMIC_COMIC_DIR or config.yaml)"
    print(
        f"NasComic Server listening on http://{HOST}:{PORT} | data={DATA_DIR} | "
        f"auth={'ON' if API_TOKEN else 'OFF'} | pymupdf={pymupdf is not None}",
        flush=True,
    )
    print(f"Libraries: {lib_summary}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        save_meta_cache()
        _close_all_pdf_handles()
        server.server_close()


if __name__ == "__main__":
    main()
