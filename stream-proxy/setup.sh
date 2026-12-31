#!/usr/bin/env bash
set -euo pipefail

# One-command installer for Ubuntu 22.04/24.04 VPS.
# Usage:
#   DOMAIN=stream.movieverse.click EMAIL=you@example.com sudo -E bash setup.sh
#   (omit EMAIL to configure HTTP only until DNS/Certbot is ready)

DOMAIN="${DOMAIN:-stream.movieverse.click}"
EMAIL="${EMAIL:-}"
APP_DIR="/opt/movieverse-stream-proxy"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

echo "=== [1/4] Installing dependencies ==="
apt-get update -y
DEBIAN_FRONTEND=noninteractive apt-get install -y python3 python3-venv python3-pip nginx certbot python3-certbot-nginx curl

echo "=== [2/4] Setting up app at ${APP_DIR} ==="
mkdir -p "${APP_DIR}"
cp "${SCRIPT_DIR}/server.py" "${SCRIPT_DIR}/requirements.txt" "${APP_DIR}/"
python3 -m venv "${APP_DIR}/venv"
"${APP_DIR}/venv/bin/pip" install --upgrade pip
"${APP_DIR}/venv/bin/pip" install -r "${APP_DIR}/requirements.txt"

echo "=== [3/4] Installing systemd service ==="
cat >/etc/systemd/system/movieverse-stream-proxy.service <<'EOF'
[Unit]
Description=MovieVerse Standalone Stream Proxy
After=network.target

[Service]
Type=simple
WorkingDirectory=/opt/movieverse-stream-proxy
Environment=STREAM_PROXY_CHUNK_SIZE=131072
Environment=STREAM_PROXY_MAX_CONN=500
Environment=STREAM_PROXY_DEFAULT_REFERER=https://sflix.film/
ExecStart=/opt/movieverse-stream-proxy/venv/bin/uvicorn server:app --host 127.0.0.1 --port 8080 --workers 2 --http httptools --no-access-log
Restart=always
RestartSec=3
LimitNOFILE=65536

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable --now movieverse-stream-proxy

echo "=== [4/4] Configuring Nginx for ${DOMAIN} ==="
sed "s/stream\.movieverse\.click/${DOMAIN}/g" "${SCRIPT_DIR}/nginx.conf" >/etc/nginx/sites-available/movieverse-stream-proxy
ln -sf /etc/nginx/sites-available/movieverse-stream-proxy /etc/nginx/sites-enabled/movieverse-stream-proxy
rm -f /etc/nginx/sites-enabled/default
nginx -t && systemctl reload nginx

if [ -n "${EMAIL}" ]; then
  echo "=== Requesting TLS cert with Certbot ==="
  certbot --nginx -d "${DOMAIN}" --non-interactive --agree-tos -m "${EMAIL}" --redirect
fi

echo "=== Done! Local health check ==="
curl -fsS http://127.0.0.1:8080/health && echo
