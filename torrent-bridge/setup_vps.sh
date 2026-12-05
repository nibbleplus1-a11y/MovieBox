#!/usr/bin/env bash
set -euo pipefail

echo "=== 1. Ensure 2GB Swapfile on / (for 1GB RAM VPS safety) ==="
if ! swapon --show | grep -q '/swapfile'; then
  sudo fallocate -l 2G /swapfile
  sudo chmod 600 /swapfile
  sudo mkswap /swapfile
  sudo swapon /swapfile
  if ! grep -q '/swapfile' /etc/fstab; then
    echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
  fi
fi

echo "=== 2. Install Node 20 and ffmpeg if missing ==="
if ! command -v node >/dev/null 2>&1; then
  curl -fsSL https://deb.nodesource.com/setup_20.x | sudo -E bash -
  sudo apt-get install -y nodejs
fi
if ! command -v ffmpeg >/dev/null 2>&1; then
  sudo apt-get update -y
  sudo apt-get install -y ffmpeg
fi

echo "=== 3. Install torrent-bridge dependencies ==="
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"
npm install --omit=dev

sudo mkdir -p /var/cache/mv_torrents
sudo chown -R ubuntu:ubuntu /var/cache/mv_torrents

echo "=== 4. Install systemd service ==="
sudo tee /etc/systemd/system/torrent-bridge.service >/dev/null <<EOF
[Unit]
Description=MovieVerse Torrent-to-HTTP Bridge
After=network.target

[Service]
Type=simple
User=ubuntu
WorkingDirectory=$SCRIPT_DIR
Environment=NODE_OPTIONS=--max-old-space-size=200
Environment=TORRENT_BRIDGE_PORT=4001
Environment=TORRENT_CACHE_DIR=/var/cache/mv_torrents
Nice=15
CPUQuota=40%
MemoryMax=220M
ExecStart=/usr/bin/node server.js
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF

sudo systemctl daemon-reload
sudo systemctl enable torrent-bridge
sudo systemctl restart torrent-bridge
sleep 2
curl -s http://127.0.0.1:4001/health
echo ""
echo "=== Setup complete! ==="
