# MovieVerse Standalone Stream Proxy (#1 Split Proxy Node)

Offloads `/api/proxy/stream` HTTP Range video traffic from the main API VM (`movieverse.click`) onto a dedicated node with high egress bandwidth.

## Option A — Dedicated VPS (Recommended: Hetzner / DigitalOcean / 2nd Oracle Region)
1. Point a DNS `A` record (e.g., `stream.movieverse.click`) to the new VPS IP (**DNS-only / grey cloud** in Cloudflare so video streams stay direct to your proxy node).
2. Copy this `stream-proxy/` folder to the new VPS and run:
   ```bash
   DOMAIN=stream.movieverse.click EMAIL=you@domain.com sudo -E bash setup.sh
   ```
3. Verify:
   ```bash
   curl -fsS https://stream.movieverse.click/health
   ```

## Option B — Fly.io (Docker)
```bash
cd stream-proxy
fly launch --copy-config --no-deploy
fly deploy
```
(Optionally attach your custom domain `stream.movieverse.click` with `fly certs add stream.movieverse.click`.)

## Activate on the Main API VM
Set `STREAM_PROXY_BASE` in the main MovieVerse systemd unit (no trailing slash) and restart:
```bash
# Example: add Environment=STREAM_PROXY_BASE=https://stream.movieverse.click
sudo systemctl edit movieverse
sudo systemctl daemon-reload && sudo systemctl restart movieverse
```
Verify live config:
```bash
curl -fsS https://movieverse.click/api/config/playback
# -> {"proxy_base_url":"https://stream.movieverse.click","split_proxy_enabled":true,...}
```

## Notes
- **Security:** Strictly allowlists upstream video CDN domains (`hakunaymatata.com`, `aoneroom.com`, etc.) and blocks private/loopback/link-local IPs with a 10-minute DNS cache.
- **Referer handling:** Tries `https://sflix.film/` first (avoids `HTTP 429` on `bcdnxw.hakunaymatata.com`) and falls back cleanly, returning `503` + `X-Stream-Expired: 1` when upstream tokens expire.
- **Rollback:** Clear `STREAM_PROXY_BASE` and restart `movieverse` — Web, Mobile, and TV automatically revert to `movieverse.click/api/proxy/stream`.
