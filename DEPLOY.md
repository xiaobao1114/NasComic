# NasComic 详细部署指南

本文档涵盖常见 NAS 系统（**飞牛 fnOS / 群晖 Synology / Unraid**）、通用 Docker / 裸机 Linux 的部署步骤，以及 **HTTPS 反向代理与远程 Token 安全配置**。

---

## 一、推荐目录结构

为了获得最佳体验，建议将**大体积漫画库**放在机械硬盘（HDD）存储池，将**数据库与封面缩略图缓存 (`data/`)** 放在固态硬盘（SSD）上：

```text
/ssd-pool/docker/nascomic/
├── config.yaml          # 配置文件（可选）
├── docker-compose.yml
└── data/                # 自动生成：comic_state.db + cache/thumbs/ + apks/

/hdd-pool/comics/
├── manga/               # 日漫单行本（建议设为 readonly: true, series_mode: true）
├── comics/              # 精品收藏（建议设为 readonly: true）
└── inbox/               # 新下载待整理（设为 readonly: false，支持一键删并下一本）
```

---

## 二、各平台部署方式

### 1. 飞牛 fnOS（Docker Compose）

1. 打开飞牛 Web 管理端 → **Docker → Compose → 新增项目**。
2. 项目路径选择 SSD 存储空间下的目录（例如 `/vol1/docker/nascomic`）。
3. 拉取仓库代码或将 `Dockerfile`、`server/`、`docker-compose.yml` 放入该目录，并修改 `volumes` 映射：

```yaml
services:
  nascomic:
    build: .
    container_name: nascomic
    restart: unless-stopped
    ports:
      - "18890:18890"
    environment:
      - TZ=Asia/Shanghai
      - NASCOMIC_DATA_DIR=/data
      - NASCOMIC_COMIC_DIR=/comics
    volumes:
      - /vol1/comics:/comics
      - ./data:/data
      # 如需多库只读保护，挂载 config.yaml：
      # - ./config.yaml:/app/config.yaml:ro
```

4. 点击构建并启动，访问 `http://<飞牛内网IP>:18890`。

---

### 2. 群晖 Synology（Container Manager）

1. 在 File Station 中创建 `/docker/nascomic` 文件夹与 `/docker/nascomic/data` 子文件夹。
2. 将本项目文件上传至 `/docker/nascomic`。
3. 打开 **Container Manager → 项目 → 新增**，选择 `/docker/nascomic`，在 `docker-compose.yml` 中将宿主机漫画共享文件夹路径（如 `/volume1/Comics`）挂载到 `/comics`。
4. 若需要对「待整理」书库使用删除功能，确保容器对宿主机目录有写权限（只读书库也可直接在 Docker 卷末尾加 `:ro` 双重保险，如 `- /volume1/Comics/Manga:/comics/manga:ro`）。

---

### 3. Unraid

可通过 Unraid 的 **Compose Manager** 插件直接导入 `docker-compose.yml`，常见路径映射：

- 漫画库：`/mnt/user/media/comics:/comics`
- 缓存与数据库（推荐放缓存盘）：`/mnt/cache/appdata/nascomic:/data`

---

### 4. 裸机 Linux + systemd 常驻服务

适合不使用 Docker 的轻量设备（树莓派 / 迷你主机 / Debian / Ubuntu）：

```bash
# 1. 克隆项目并准备环境
git clone https://github.com/xiaobao1114/NasComic.git /opt/nascomic
cd /opt/nascomic
python3 -m venv .venv
.venv/bin/pip install -r server/requirements.txt

# 2. 创建配置文件
cp config.example.yaml config.yaml
nano config.yaml
```

创建 `/etc/systemd/system/nascomic.service`：

```ini
[Unit]
Description=NasComic Lossless Comic Server
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
WorkingDirectory=/opt/nascomic
ExecStart=/opt/nascomic/.venv/bin/python /opt/nascomic/server/comic_server.py --config /opt/nascomic/config.yaml
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
```

启用并启动：

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now nascomic
sudo systemctl status nascomic
```

---

## 三、公网安全访问（HTTPS 反向代理 + API Token）

> [!IMPORTANT]
> 请勿将 `18890` 明文 HTTP 端口直接暴露到公网。公网远程访问必须搭配 **HTTPS 反向代理** 与高强度 **API Token**。

### 第 1 步：生成高强度随机 Token

```bash
openssl rand -hex 24
```

将其填入 `config.yaml`（或环境变量 `NASCOMIC_API_TOKEN`）：

```yaml
server:
  host: "0.0.0.0"
  port: 18890
  api_token: "替换为刚生成的48位随机字符串"
  lan_no_auth: true                  # 内网直连仍免密；外部来源强制校验 Token
  remote_host: "comic.example.com"   # 可选：明确指定公网反代域名，命中即强制鉴权
```

> **安全说明**：当你将 `remote_host` 设为公网域名时，即使反向代理和 NasComic 运行在同一台机器（来源 IP 为 `127.0.0.1`），只要请求头 `Host` 或 `X-Forwarded-Host` 命中公网域名，NasComic 也会强制要求 Token 验证（Fail-Closed）。

---

### 第 2 步：配置 Caddy 反向代理（自动 HTTPS，推荐）

```caddyfile
comic.example.com {
    reverse_proxy 127.0.0.1:18890 {
        header_up X-Forwarded-Host {host}
        header_up X-Forwarded-Proto {scheme}
        header_up X-Forwarded-For {remote_host}
    }
}
```

---

### 第 3 步：或配置 Nginx 反向代理

```nginx
server {
    listen 443 ssl http2;
    server_name comic.example.com;

    ssl_certificate     /etc/nginx/certs/comic.example.com.pem;
    ssl_certificate_key /etc/nginx/certs/comic.example.com.key;

    client_max_body_size 20m;

    location / {
        proxy_pass http://127.0.0.1:18890;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Host $host;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_read_timeout 60s;
    }
}
```

---

### 第 4 步：Web 与 Android 认证使用

- **Web 浏览器**：访问 `https://comic.example.com`，会自动弹出简洁的暗色令牌登录页；输入 Token 后将写入 30 天 `HttpOnly; Secure; SameSite=Lax` Cookie。
- **Android App**：在「我的 → 服务器与设置」中填入远程 HTTPS 地址和 API Token，开启「自动切换」即可享受在家内网直连、外出自动切远程加密访问。

---

## 四、可选：自托管 Android App 应用内 OTA 更新

NasComic 内置轻量级 APK OTA 接口（`/api/app-update` 与 `/download-apk`），可在 App 内自动校验 SHA-256 并覆盖安装：

1. 将编译或下载的新版 APK 放入 `data/apks/` 目录（例如 `data/apks/nascomic-v1.1.0.apk`）。
2. 在同目录创建 `data/apks/app_update.json`：

```json
{
  "app_id": "com.nascomic.app",
  "version_code": 2,
  "version_name": "1.1.0",
  "apk_file": "nascomic-v1.1.0.apk",
  "changelog": "- 新增功能说明\n- 问题修复"
}
```

3. 服务端会自动计算文件大小与 SHA-256，App 下次启动或在设置页点「检查更新」即可一键升级。
