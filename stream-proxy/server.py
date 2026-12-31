"""
Standalone high-throughput HTTP Range video proxy for MovieVerse.

Run this on a dedicated VPS/node with good egress bandwidth so video streaming
does not saturate the main API server.

Environment variables:
  STREAM_PROXY_ALLOWED_ORIGINS  Comma-separated CORS origins (default: "*")
  STREAM_PROXY_CHUNK_SIZE       Streaming chunk size in bytes (default: 131072 / 128 KB)
  STREAM_PROXY_MAX_CONN         httpx max concurrent upstream connections (default: 500)
  STREAM_PROXY_DEFAULT_REFERER  Primary Referer sent to upstream CDN (default: https://sflix.film/)
  PORT                          Listening port (default: 8080)
"""

import asyncio
import ipaddress
import json
import os
import re
import socket
import threading
import time
from typing import Dict, List, Optional, Tuple
from urllib.parse import quote, urlparse, urlsplit

import httpx
from fastapi import FastAPI, HTTPException, Query, Request, Response
from fastapi.responses import StreamingResponse

ALLOWED_DOMAINS = {
    "hakunaymatata.com",
    "aoneroom.com",
    "inmoviebox.com",
    "movie-box.co",
    "moviebox01.com",
    "movieboxonline.net",
    "sflix.film",
    "123moviesfree.club",
    "netnaija.film",
    "moviebox.ph",
    "movieboxhd.net",
}

DEFAULT_REFERER = os.getenv("STREAM_PROXY_DEFAULT_REFERER", "https://sflix.film/").strip() or "https://sflix.film/"
CHUNK_SIZE = max(32768, min(524288, int(os.getenv("STREAM_PROXY_CHUNK_SIZE", "131072"))))
MAX_CONNECTIONS = max(50, min(2000, int(os.getenv("STREAM_PROXY_MAX_CONN", "500"))))
ALLOWED_ORIGINS_RAW = os.getenv("STREAM_PROXY_ALLOWED_ORIGINS", "*").strip()
ALLOWED_ORIGINS = [o.strip() for o in ALLOWED_ORIGINS_RAW.split(",") if o.strip()]

_DNS_CACHE: Dict[str, Tuple[bool, float]] = {}
_DNS_LOCK = threading.Lock()
_WORKING_REFERERS: Dict[str, str] = {
    "bcdnxw.hakunaymatata.com": DEFAULT_REFERER,
    "hakunaymatata.com": DEFAULT_REFERER,
}

_client: Optional[httpx.AsyncClient] = None

app = FastAPI(title="MovieVerse Stream Proxy", version="1.0.0", docs_url=None, redoc_url=None)


def get_client() -> httpx.AsyncClient:
    global _client
    if _client is None or _client.is_closed:
        timeout = httpx.Timeout(connect=8.0, read=None, write=30.0, pool=30.0)
        limits = httpx.Limits(
            max_keepalive_connections=min(200, MAX_CONNECTIONS),
            max_connections=MAX_CONNECTIONS,
            keepalive_expiry=120.0,
        )
        _client = httpx.AsyncClient(
            timeout=timeout,
            limits=limits,
            follow_redirects=True,
            http2=False,
        )
    return _client


@app.on_event("shutdown")
async def _shutdown_client() -> None:
    global _client
    if _client is not None and not _client.is_closed:
        await _client.aclose()
        _client = None


def _cors_origin(request: Request) -> str:
    if "*" in ALLOWED_ORIGINS:
        return "*"
    origin = (request.headers.get("origin") or "").strip()
    if origin and origin in ALLOWED_ORIGINS:
        return origin
    return ALLOWED_ORIGINS[0] if ALLOWED_ORIGINS else "*"


def _cors_headers(request: Request) -> Dict[str, str]:
    return {
        "Access-Control-Allow-Origin": _cors_origin(request),
        "Access-Control-Allow-Methods": "GET, HEAD, OPTIONS",
        "Access-Control-Allow-Headers": "*",
        "Access-Control-Expose-Headers": "Content-Range, Content-Length, Accept-Ranges, Content-Type, X-Stream-Expired",
    }


def _is_safe_url_sync(url: str) -> bool:
    if not url or not (url.startswith("http://") or url.startswith("https://")):
        return False
    try:
        hostname = (urlsplit(url).hostname or "").lower().strip()
        if not hostname:
            return False
        if not any(hostname == d or hostname.endswith("." + d) for d in ALLOWED_DOMAINS):
            return False
        now = time.monotonic()
        with _DNS_LOCK:
            cached = _DNS_CACHE.get(hostname)
            if cached is not None and cached[1] > now:
                return cached[0]
        safe = True
        for entry in socket.getaddrinfo(hostname, None):
            ip = ipaddress.ip_address(entry[4][0])
            if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_reserved or ip.is_multicast:
                safe = False
                break
        with _DNS_LOCK:
            if len(_DNS_CACHE) > 512:
                _DNS_CACHE.clear()
            _DNS_CACHE[hostname] = (safe, now + 600.0)
        return safe
    except Exception:
        return False


async def is_safe_url(url: str) -> bool:
    if not url or not (url.startswith("http://") or url.startswith("https://")):
        return False
    try:
        hostname = (urlsplit(url).hostname or "").lower().strip()
    except Exception:
        return False
    if not hostname or not any(hostname == d or hostname.endswith("." + d) for d in ALLOWED_DOMAINS):
        return False
    now = time.monotonic()
    with _DNS_LOCK:
        cached = _DNS_CACHE.get(hostname)
        if cached is not None and cached[1] > now:
            return cached[0]
    return await asyncio.to_thread(_is_safe_url_sync, url)


def _candidate_referers(url: str, url_domain: str, referer: Optional[str]) -> List[str]:
    refs: List[str] = []
    known = _WORKING_REFERERS.get(url_domain)
    if known:
        refs.append(known)
    if DEFAULT_REFERER not in refs:
        refs.append(DEFAULT_REFERER)
    if referer and "aoneroom.com" not in referer and referer not in refs:
        refs.append(referer)
    if "hakunaymatata.com" in url or "hakunaymatata.com" in url_domain:
        fallbacks = [
            "https://sflix.film/",
            "https://movie-box.co/",
            "https://movieboxonline.net/",
            "https://123moviesfree.club/",
            "https://moviebox.ph/",
        ]
    else:
        fallbacks = [
            "https://sflix.film/",
            "https://movie-box.co/",
            "https://movieboxonline.net/",
            "https://api3.aoneroom.com/",
        ]
    for fb in fallbacks:
        if fb not in refs:
            refs.append(fb)
    return refs


def _origin_from_ref(ref: str) -> str:
    clean = ref.rstrip("/")
    if "://" in clean:
        scheme, rest = clean.split("://", 1)
        return f"{scheme}://{rest.split('/', 1)[0]}"
    return clean


@app.get("/health")
async def health():
    return {
        "status": "healthy",
        "service": "MovieVerse Stream Proxy",
        "chunk_size": CHUNK_SIZE,
        "timestamp": int(time.time()),
    }


@app.api_route("/api/proxy/stream", methods=["GET", "HEAD", "OPTIONS"])
async def proxy_stream(
    request: Request,
    url: str = Query(...),
    referer: Optional[str] = None,
    download: bool = False,
    filename: Optional[str] = None,
    subject_id: Optional[str] = None,
):
    if request.method == "OPTIONS":
        hdrs = _cors_headers(request)
        hdrs["Access-Control-Max-Age"] = "86400"
        return Response(status_code=204, headers=hdrs)

    if not await is_safe_url(url):
        raise HTTPException(status_code=400, detail="Stream host not permitted or untrusted")

    url_domain = urlparse(url).netloc.lower()
    range_header = request.headers.get("range")
    client = get_client()
    resp: Optional[httpx.Response] = None

    for ref in _candidate_referers(url, url_domain, referer):
        headers = {
            "User-Agent": (
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            ),
            "Referer": ref,
            "Origin": _origin_from_ref(ref),
        }
        if range_header:
            headers["Range"] = range_header
        try:
            req_method = "HEAD" if request.method == "HEAD" else "GET"
            req = client.build_request(req_method, url, headers=headers)
            r = await client.send(req, stream=True)
            if r.status_code not in (429, 403):
                resp = r
                _WORKING_REFERERS[url_domain] = ref
                break
            await r.aclose()
        except Exception:
            continue

    if resp is None or resp.status_code in (429, 403):
        err_msg = (
            "Stream token expired — please retry to refresh fresh URLs."
            if (resp is not None and resp.status_code == 429)
            else "CDN blocked (403) — please try another server."
        )
        hdrs = _cors_headers(request)
        hdrs.update({
            "Content-Type": "application/json",
            "X-Stream-Expired": "1",
            "Retry-After": "2",
        })
        if resp is not None:
            await resp.aclose()
        return Response(content=json.dumps({"detail": err_msg}), status_code=503, headers=hdrs)

    response_headers = _cors_headers(request)
    response_headers.update({
        "X-Accel-Buffering": "no",
        "Cache-Control": "no-cache, no-transform",
    })
    for h in ("content-range", "content-length", "content-type", "accept-ranges", "etag", "last-modified"):
        if h in resp.headers:
            response_headers[h] = resp.headers[h]
    response_headers.setdefault("accept-ranges", "bytes")
    response_headers.setdefault("content-type", "video/mp4")

    raw_fn = filename or re.sub(r"[^a-zA-Z0-9_\-\. ]", "_", subject_id or "Movie").strip()
    safe_fn = re.sub(r"[^a-zA-Z0-9_\-\. ]", "_", raw_fn).strip() or "Movie"
    if not safe_fn.lower().endswith(".mp4"):
        safe_fn += ".mp4"
    disp = "attachment" if download else "inline"
    response_headers["Content-Disposition"] = f'{disp}; filename="{safe_fn}"; filename*=UTF-8\'\'{quote(safe_fn)}'

    if request.method == "HEAD":
        await resp.aclose()
        return Response(status_code=resp.status_code, headers=response_headers)

    async def body_stream():
        try:
            async for chunk in resp.aiter_bytes(chunk_size=CHUNK_SIZE):
                yield chunk
        except Exception:
            pass
        finally:
            try:
                await resp.aclose()
            except Exception:
                pass

    return StreamingResponse(body_stream(), status_code=resp.status_code, headers=response_headers)
