# NasComic

> **Lightweight, zero-transcode, lossless self-hosted comic & manga reader for NAS — Python backend + Dark Web UI + Native Android (Kotlin / Jetpack Compose) client.**

[中文文档](./README.md) · [Detailed Deployment Guide (fnOS / Synology / Unraid / HTTPS)](./DEPLOY.md)

---

## Highlights

- **True Lossless Original Streaming**: Streams raw original image bytes directly from `.cbz`, `.zip`, `.epub` (OPF spine ordered), and `.pdf` (embedded raster extraction via PyMuPDF) with zero re-encoding or downscaling. Optional `w=1600` data-saver mode on cellular connections.
- **Ultra-Lightweight Single-File Backend**: One Python script (`server/comic_server.py`) backed by SQLite WAL — ~30–60 MB RAM, no JVM, no external database server.
- **SSD Cover Cache + Stale-While-Revalidate (SWR)**: Instant cold-start library listing backed by a persisted snapshot and crisp 600px SSD cover thumbnails. Background warmer pauses automatically whenever interactive requests hit storage.
- **Multi-Library & Read-Only Protection**: Configure arbitrary folders in `config.yaml` (or zero-config `NASCOMIC_COMIC_DIR`). Mark curated libraries `readonly: true` (enforced with HTTP `403` on the backend and hidden delete buttons in Web/Android UI) and enable `series_mode: true` for natural volume sorting.
- **Fast Triage Workflow**: For writable inbox libraries, enjoy one-tap **Like / Favorite / Custom Tag / Delete & Next** while preserving cover thumbnails and history entries so you never re-download removed items.
- **Native Android App with LAN/WAN Auto-Switch**: Built with Kotlin + Jetpack Compose + Coil (`ARGB_8888`, `Size.ORIGINAL`). Automatically connects over LAN on Wi-Fi and switches to your remote HTTPS endpoint with token auth on cellular networks.

---

## 3-Minute Quickstart

### Option 1: Docker Compose (Zero-Config)

1. Clone the repo and point `/comics` in `docker-compose.yml` to your comic folder:

```yaml
    volumes:
      - /path/to/your/comics:/comics
      - ./data:/data
```

2. Start the container:

```bash
docker compose up -d
```

3. Open `http://<YOUR-NAS-IP>:18890` in your browser!

> **Auto-Discovery**: Without `config.yaml`, if `/comics` contains subfolders (and no comic files directly at root), each subfolder automatically becomes a library tab. Otherwise `/comics` itself is served as one library.

### Option 2: Quick Deploy Script (`./deploy.sh`)

```bash
# Docker mode
./deploy.sh --comic-dir /mnt/nas/comics --port 18890 --mode docker

# Pure Python venv mode
./deploy.sh --comic-dir ~/Comics --port 18890 --mode python --readonly
```

---

## Multi-Library Configuration (`config.yaml`)

Copy `config.example.yaml` to `config.yaml`:

```yaml
server:
  host: "0.0.0.0"
  port: 18890
  api_token: ""          # Optional Bearer/Header token; leave empty for LAN-only open access
  lan_no_auth: true      # Allow passwordless access from private LAN CIDRs when api_token is set

storage:
  data_dir: "./data"     # Stores comic_state.db, cache/, apks/

libraries:
  - id: "manga"
    name: "Manga"
    path: "/comics/manga"
    readonly: true       # Protected: API returns 403 on delete
    series_mode: true    # Group by subfolder & natural volume order

  - id: "inbox"
    name: "Inbox"
    path: "/comics/inbox"
    readonly: false      # Supports one-tap Delete & Next
```

Environment variables (`NASCOMIC_CONFIG`, `NASCOMIC_PORT`, `NASCOMIC_DATA_DIR`, `NASCOMIC_COMIC_DIR`, `NASCOMIC_LIBRARIES`, `NASCOMIC_API_TOKEN`, `NASCOMIC_LAN_NO_AUTH`, `NASCOMIC_READONLY`) override `config.yaml`.

---

## Android Client Setup & Build

- Download the prebuilt APK from **GitHub Releases**, or build locally with JDK 17 + Android SDK:

```bash
cd android
./gradlew assembleDebug
```

- Open the app → **Me (我的) → Server & Settings**, enter your LAN URL (e.g. `http://192.168.1.100:18890`), optional Remote HTTPS URL, and optional API Token, then tap **Save & Reconnect**.

---

## License

[MIT License](./LICENSE)
