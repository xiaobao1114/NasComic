FROM python:3.11-slim

LABEL org.opencontainers.image.title="NasComic" \
      org.opencontainers.image.description="Lightweight, lossless self-hosted comic & manga reader server" \
      org.opencontainers.image.licenses="MIT"

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    NASCOMIC_HOST=0.0.0.0 \
    NASCOMIC_PORT=18890 \
    NASCOMIC_DATA_DIR=/data \
    NASCOMIC_COMIC_DIR=/comics

WORKDIR /app

COPY server/requirements.txt /app/server/requirements.txt
RUN pip install --no-cache-dir -r /app/server/requirements.txt

COPY server/comic_server.py /app/server/comic_server.py
COPY config.example.yaml /app/config.example.yaml

RUN mkdir -p /comics /data

EXPOSE 18890

VOLUME ["/comics", "/data"]

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD python3 -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:18890/api/health', timeout=3)" || exit 1

ENTRYPOINT ["python3", "/app/server/comic_server.py"]
