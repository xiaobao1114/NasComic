# NasComic

> **轻量、零转码、原画无损的自托管 NAS 漫画书库与原生 Android 阅读器**
>
> 单文件 Python 后端（零数据库运维） + 深色响应式 Web UI + 原生 Kotlin / Jetpack Compose Android 客户端

[English README](./README_EN.md) · [详细部署指南 (飞牛/群晖/Unraid/HTTPS)](./DEPLOY.md)

---

## 为什么做 NasComic？

对于习惯在 NAS 上收藏漫画/单行本的玩家来说，常见痛点是：**重型书库占内存、缩略图卡机械硬盘、阅读器强行二次压缩画质、手机端内外网切换麻烦**。

**NasComic** 专为自托管 NAS 场景打磨，开箱即用：

- **真·原画无损直出**：默认不缩放、不二次编码，直接将 `.cbz` / `.zip` / `.epub` / `.pdf` 中的原始图像流式传给客户端（Android 端 `ARGB_8888` + `Size.ORIGINAL` 全分辨率渲染；外出流量紧张时可一键开启 1600px 省流模式）。
- **单文件极简后端，极低资源占用**：核心服务端仅一个 `server/comic_server.py`，基于 Python 标准库 + SQLite WAL + Pillow/PyMuPDF，常驻内存约 30~60 MB，无 Java/JVM、无外部数据库依赖。
- **SSD 封面缓存 + SWR 毫秒级冷启动**：首次扫描后索引持久化到本地快照，封面自动生成 600px 高清 JPEG 缓存至 SSD；交互式读取时自动暂停后台预热，彻底告别机械盘卡顿。
- **多书库 & 只读保护**：在 `config.yaml` 中自由挂载任意多个目录，支持为精读书库开启 `readonly: true`（服务端 `403` 禁止删除 + 前端自动隐藏删除按钮）以及 `series_mode: true`（按目录自动归类系列与自然卷序排列）。
- **极速整理工作流（Triage）**：针对「待整理」等可写书库，支持阅读到底部一键「👍 喜欢 / ⭐ 收藏 / 🏷 贴标签 / 🗑 删并下一本」，释放空间后依然在历史中保留已删记录与封面，避免重复下载。
- **原生 Android 客户端 + 内外网自动切换**：Wi-Fi 下优先直连局域网，外出切 5G/蜂窝网络自动切换至公网 HTTPS 反代并附带 `API Token`；内置条漫竖滑 & 翻页横滑、双指缩放、后 5 页预加载及自托管 OTA 更新。

---

## 与 Komga / Kavita 对比

| 特性 | NasComic | Komga | Kavita |
| :--- | :--- | :--- | :--- |
| 运行时与内存占用 | **Python 单文件 (~50 MB)** | JVM (~500 MB–1.5 GB) | .NET (~200–500 MB) |
| 支持格式 | `.cbz` / `.zip` / `.epub` / `.pdf` | CBZ/CBR/PDF/EPUB | CBZ/CBR/PDF/EPUB |
| 原画无损直出 | **默认原字节直出** | 支持 | 支持 |
| 零配置快速指定目录 | **支持（挂目录或一行命令）** | 需网页初始化 | 需网页初始化 |
| 单本快速「删并下一本」整理 | **原生支持 + 只读库 403 保护** | 不支持 | 不支持 |
| 专属原生 Android App | **自带 Jetpack Compose 客户端** | 需第三方客户端 (Mihon 等) | 需第三方客户端 |
| 局域网免密 + 公网 Token 双模式 | **内置支持 + App 自动切换** | 需完整账号登录 | 需完整账号登录 |

---

## 3 分钟快速开始

### 方式一：Docker Compose（推荐，零配置）

1. 克隆仓库并编辑 `docker-compose.yml` 中的漫画目录挂载路径：

```bash
git clone https://github.com/xiaobao1114/NasComic.git
cd NasComic
```

修改 `docker-compose.yml` 中的这一行：

```yaml
    volumes:
      - /你的/漫画/目录:/comics
      - ./data:/data
```

2. 一键启动：

```bash
docker compose up -d
```

3. 浏览器打开 `http://<你的NAS-IP>:18890` 即可阅读！

> **零配置自动发现规则**：如果你没有提供 `config.yaml`，NasComic 会自动检查 `/comics`：
> - 若 `/comics` 下有多个子文件夹（如 `日漫`、`待整理`）且根目录没有直接散落的漫画文件，**每个子文件夹会自动成为一个独立书库 Tab**；
> - 若漫画文件直接放在 `/comics` 根目录，则整体作为一个书库挂载。

---

### 方式二：使用 `./deploy.sh` 快速指定路径部署

支持 `docker` 或纯 `python` 两种模式，自动生成 `config.yaml` 并启动：

```bash
# Docker 模式
./deploy.sh --comic-dir /mnt/nas/comics --port 18890 --mode docker

# 纯 Python 虚拟环境模式（适合无 Docker 的 Linux / macOS / 开发机）
./deploy.sh --comic-dir ~/Comics --port 18890 --mode python --readonly
```

常用参数：
- `--comic-dir <PATH>`：漫画根目录（必填）
- `--port <PORT>`：监听端口（默认 `18890`）
- `--mode docker|python`：运行方式（默认 `docker`）
- `--token <SECRET>`：可选，开启远程访问令牌保护
- `--readonly`：可选，设为只读保护模式（禁止通过网页/App 删除文件）

---

## 多书库配置与只读保护 (`config.yaml`)

如需精细管理多个目录、开启只读保护、自定义自动打标规则，复制模板文件：

```bash
cp config.example.yaml config.yaml
```

核心配置示例：

```yaml
server:
  host: "0.0.0.0"
  port: 18890
  api_token: ""          # 留空则免密访问；公网暴露时请填入高强度随机令牌
  lan_no_auth: true      # 开启 api_token 后，局域网内网 IP 仍可免密访问

storage:
  data_dir: "./data"     # 存放 comic_state.db、封面缓存 cache/ 与可选 OTA APK

libraries:
  - id: "manga"
    name: "日漫精读"
    path: "/comics/manga"
    readonly: true       # 只读保护：API 删除请求返回 403，前端隐藏删除按钮
    series_mode: true    # 系列分卷模式：按一级子目录归类，自动按卷号自然排序

  - id: "inbox"
    name: "待整理"
    path: "/comics/inbox"
    readonly: false      # 可写库：支持阅读完一键「删并下一本」
    series_mode: false

auto_tags:
  "全彩": ["全彩", "full color", "彩色"]
  "科幻": ["科幻", "sci-fi", "赛博", "机甲"]
  "悬疑": ["悬疑", "推理", "侦探"]
```

> 使用 Docker Compose 时，取消 `docker-compose.yml` 中 `- ./config.yaml:/app/config.yaml:ro` 的注释，并按需把多个宿主机目录挂载到容器内路径即可。

### 环境变量覆盖

除 `config.yaml` 外，所有核心选项均支持环境变量（优先级高于配置文件）：

| 环境变量 | 说明 | 默认值 |
| :--- | :--- | :--- |
| `NASCOMIC_CONFIG` | 指定 `config.yaml` 路径 | 自动查找 `./config.yaml` |
| `NASCOMIC_PORT` | 监听端口 | `18890` |
| `NASCOMIC_DATA_DIR` | 数据库与缓存目录 | `./data` |
| `NASCOMIC_COMIC_DIR` | 零配置模式漫画目录 | `/comics`（若存在） |
| `NASCOMIC_LIBRARIES` | 快捷定义多库，格式 `id:名称:/路径:ro;id2:名称2:/路径2:rw` | 空 |
| `NASCOMIC_API_TOKEN` | 远程访问令牌 | 空 |
| `NASCOMIC_LAN_NO_AUTH` | 内网 IP 是否免密（`true`/`false`） | `true` |
| `NASCOMIC_READONLY` | 零配置发现书库默认是否只读 | `false` |

---

## Android 客户端使用与编译

Android 客户端位于 [`android/`](./android/) 目录（Kotlin + Jetpack Compose + Coil + Material 3）。

### 下载或自行编译

- **直接下载**：前往本仓库的 **GitHub Releases** 下载最新 `NasComic-v*.apk` 安装。
- **本地编译**（需要 JDK 17 与 Android SDK）：

```bash
cd android
./gradlew assembleDebug
# 输出 APK 位于 android/app/build/outputs/apk/debug/app-debug.apk
```

### App 配置指南（内外网自动切换）

1. 打开 App，进入底部「**我的 → 服务器与设置**」。
2. 填入 **内网地址**（例如 `http://192.168.1.100:18890`）。
3. 如配置了公网 HTTPS 反代，填入 **远程 HTTPS 地址**（例如 `https://comic.example.com`）以及与服务端一致的 **API Token**；若仅在家中局域网使用，留空即可。
4. 线路切换模式选择「**自动切换**」：
   - 连接 Wi-Fi 时自动毫秒探测内网地址，优先局域网满速直连；
   - 外出切 5G / 蜂窝网络或内网不可达时，自动无缝切换至远程 HTTPS。
5. 点击「**连接测速**」验证双路延迟，点击「**保存并重连**」完成配置。

---

## Web UI 与核心 API 概览

浏览器访问 `http://<IP>:18890` 即可使用内置深色响应式 Web UI（支持桌面端与手机浏览器，键盘支持 `←`/`→`/`Esc`）。

主要 REST API：

| 接口 | 说明 |
| :--- | :--- |
| `GET /api/health` | 健康检查（免鉴权，适合 Docker / 反代探活） |
| `GET /api/config` | 返回公开书库列表与认证开启状态 |
| `GET /api/comics[?refresh=1]` | 获取全部书库、漫画元数据、热门标签与用户状态 |
| `GET /api/pages?rel=<rel>` | 获取单本漫画的有序页面 URL 列表 |
| `GET /page/<idx>?rel=<rel>[&w=1600]` | 获取单页图像（不带 `w` 时原字节无损直出） |
| `GET /cover/<thumb_key>.jpg` | 获取 600px SSD 缓存封面图 |
| `GET /api/state` | 获取喜欢、收藏、自定义标签与完整阅读/删除历史 |
| `POST /api/read` | 记录阅读页码进度 |
| `POST /api/like` / `POST /api/favorite` | 切换喜欢 / 收藏状态 |
| `POST /api/tag` / `POST /api/tags/add` / `POST /api/tags/delete` | 管理自定义标签 |
| `POST /api/delete` | 删除可写书库中的单本文件（只读书库返回 `403`） |
| `GET /api/app-update` / `GET /download-apk` | 可选：托管 `data/apks/` 中的 Android APK 以支持应用内 OTA |

---

## 常见问题 (FAQ)

**Q: 支持 `.cbr` / `.rar` 吗？**
当前专注免外部二进制依赖的通用格式（`.cbz` / `.zip` / `.epub` / `.pdf`），建议将老旧 `.cbr` 批量重打包为 `.cbz` 以获得最佳随机页读取性能。

**Q: 首次扫描大书库很慢怎么办？**
NasComic 采用 **SWR 快照 + 后台空闲预热** 架构：列表扫描只需读取文件名和 `stat` 信息（数千本通常 1~3 秒完成），封面缩略图和页数会在后台线程按需生成并持久化到 `data/cache/`；建议将 `data_dir` 放在 SSD 上以获得极速冷启动。

**Q: 为什么点击删除提示 `403` 或看不到删除按钮？**
该书库在 `config.yaml` 中设置了 `readonly: true`（或环境变量 `NASCOMIC_READONLY=true`），服务端会强制拒绝任何删除请求以保护精读藏书。

**Q: 如何把 NasComic 安全暴露到公网？**
切勿将未加密的 HTTP 端口直接裸奔到公网。请参考 [DEPLOY.md](./DEPLOY.md) 使用 Caddy / Nginx 配置 HTTPS 反向代理，并在 `config.yaml` 中配置高强度 `api_token`。

---

## License

[MIT License](./LICENSE)
