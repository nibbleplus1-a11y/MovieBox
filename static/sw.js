// MovieVerse Service Worker — Safe Offline Shell (never caches streams, ads, or APKs)
const SHELL_CACHE = 'movieverse-shell-v1';
const SHELL_ASSETS = [
    '/',
    '/static/manifest.json',
    '/static/icon-192.png',
    '/static/icon-512.png',
];

const BYPASS_PREFIXES = [
    '/api/proxy/',
    '/api/torrent/',
    '/api/sports/',
    '/api/ads/',
    '/api/qoe',
    '/api/admin/',
    '/api/feedback',
    '/download/',
    '/app.apk',
    '/tv.apk',
    '/movieverse.apk',
    '/cinescope.apk',
];

const OFFLINE_HTML = `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>MovieVerse — Offline</title>
<style>
  body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#080a0f;color:#f8fafc;font-family:system-ui,-apple-system,sans-serif;text-align:center;padding:24px}
  .card{max-width:380px;background:#121622;border:1px solid rgba(255,255,255,.1);border-radius:16px;padding:28px}
  h1{margin:0 0 8px;font-size:20px}
  p{margin:0 0 20px;color:#94a3b8;font-size:14px;line-height:1.5}
  button{background:#e50914;color:#fff;border:none;border-radius:999px;padding:10px 22px;font-weight:700;cursor:pointer}
</style>
</head>
<body>
  <div class="card">
    <h1>You're Offline</h1>
    <p>MovieVerse can't reach the server right now. Check your internet connection and tap Retry.</p>
    <button onclick="location.reload()">Retry</button>
  </div>
</body>
</html>`;

self.addEventListener('install', (event) => {
    event.waitUntil(
        caches.open(SHELL_CACHE).then((cache) => cache.addAll(SHELL_ASSETS).catch(() => {})).then(() => self.skipWaiting())
    );
});

self.addEventListener('activate', (event) => {
    event.waitUntil(
        caches.keys().then((keys) =>
            Promise.all(keys.filter((k) => k !== SHELL_CACHE).map((k) => caches.delete(k)))
        ).then(() => self.clients.claim())
    );
});

self.addEventListener('fetch', (event) => {
    const req = event.request;
    if (req.method !== 'GET') return;
    let url;
    try { url = new URL(req.url); } catch { return; }
    if (url.origin !== self.location.origin) return;
    if (BYPASS_PREFIXES.some((p) => url.pathname.startsWith(p))) return;

    // Navigation requests: network-first, fallback to cached shell or offline page
    if (req.mode === 'navigate') {
        event.respondWith(
            fetch(req)
                .then((res) => {
                    if (res && res.ok) {
                        const clone = res.clone();
                        caches.open(SHELL_CACHE).then((c) => c.put('/', clone)).catch(() => {});
                    }
                    return res;
                })
                .catch(async () => {
                    const cached = await caches.match('/');
                    return cached || new Response(OFFLINE_HTML, { headers: { 'Content-Type': 'text/html; charset=utf-8' } });
                })
        );
        return;
    }

    // Static assets (CSS/JS/icons/fonts): stale-while-revalidate
    if (url.pathname.startsWith('/static/') && !url.pathname.endsWith('ad_banner.html') && !url.pathname.includes('hilltop_banner')) {
        event.respondWith(
            caches.match(req).then((cached) => {
                const net = fetch(req).then((res) => {
                    if (res && res.ok) {
                        const clone = res.clone();
                        caches.open(SHELL_CACHE).then((c) => c.put(req, clone)).catch(() => {});
                    }
                    return res;
                }).catch(() => cached);
                return cached || net;
            })
        );
    }
});
