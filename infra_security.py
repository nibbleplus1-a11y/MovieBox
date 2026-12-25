import gzip
import hashlib
import hmac
import json
import logging
from logging.handlers import RotatingFileHandler
import os
import secrets
import threading
import time
from collections import defaultdict, deque
from typing import Any, Dict, Optional, Set

from fastapi import HTTPException, Request, Response

try:
    import brotli as _brotli
except ImportError:
    _brotli = None

try:
    import redis as _redis_lib
except ImportError:
    _redis_lib = None

try:
    from argon2 import PasswordHasher as _Argon2Hasher
    from argon2.exceptions import VerifyMismatchError as _Argon2VerifyError
    _ph = _Argon2Hasher(time_cost=2, memory_cost=65536, parallelism=2)
except ImportError:
    _ph = None
    _Argon2VerifyError = Exception


# ─── 1. AUTOMATED STRUCTURED ROTATING LOGGING ────────────────────────────────
def setup_logging(log_dir: str = "logs") -> logging.Logger:
    os.makedirs(log_dir, exist_ok=True)
    logger = logging.getLogger("movieverse")
    if logger.handlers:
        return logger
    logger.setLevel(logging.INFO)
    fmt = logging.Formatter("%(asctime)s [%(levelname)s] %(name)s: %(message)s")
    fh = RotatingFileHandler(
        os.path.join(log_dir, "moviebox.log"),
        maxBytes=10 * 1024 * 1024,
        backupCount=5,
        encoding="utf-8",
    )
    fh.setFormatter(fmt)
    sh = logging.StreamHandler()
    sh.setFormatter(fmt)
    logger.addHandler(fh)
    logger.addHandler(sh)
    return logger


logger = setup_logging()


# ─── 2. REDIS L2 CACHE ADAPTER (Safe fallback if Redis not running) ──────────
class RedisL2Adapter:
    def __init__(self, url: Optional[str] = None):
        self.url = (url or os.getenv("REDIS_URL") or "").strip()
        self._client = None
        self._lock = threading.Lock()
        self._last_fail = 0.0
        if self.url and _redis_lib:
            self._connect()

    def _connect(self):
        try:
            c = _redis_lib.from_url(
                self.url,
                decode_responses=True,
                socket_connect_timeout=1.0,
                socket_timeout=1.0,
            )
            c.ping()
            self._client = c
            logger.info("Redis L2 cache connected")
        except Exception as e:
            self._client = None
            self._last_fail = time.time()
            logger.warning(f"Redis unavailable, using local L1/SQLite cache: {e}")

    def _get_client(self):
        if not self.url or not _redis_lib:
            return None
        if self._client is None and (time.time() - self._last_fail) > 30:
            with self._lock:
                if self._client is None and (time.time() - self._last_fail) > 30:
                    self._connect()
        return self._client

    def get(self, key: str) -> Any:
        c = self._get_client()
        if not c:
            return None
        try:
            raw = c.get(f"mv:{key}")
            return json.loads(raw) if raw is not None else None
        except Exception:
            return None

    def set(self, key: str, value: Any, ttl: int = 300) -> None:
        c = self._get_client()
        if not c:
            return
        try:
            c.setex(f"mv:{key}", max(1, int(ttl)), json.dumps(value, ensure_ascii=False))
        except Exception:
            pass

    def delete(self, key: str) -> None:
        c = self._get_client()
        if not c:
            return
        try:
            c.delete(f"mv:{key}")
        except Exception:
            pass

    def delete_prefix(self, prefix: str) -> None:
        c = self._get_client()
        if not c:
            return
        try:
            keys = list(c.scan_iter(match=f"mv:{prefix}*", count=200))
            if keys:
                c.delete(*keys)
        except Exception:
            pass


# ─── 3. UPSTREAM CIRCUIT BREAKER ─────────────────────────────────────────────
class CircuitBreaker:
    def __init__(self, failure_threshold: int = 4, cooldown_seconds: float = 60.0):
        self.failure_threshold = failure_threshold
        self.cooldown_seconds = cooldown_seconds
        self._failures: Dict[str, int] = defaultdict(int)
        self._open_until: Dict[str, float] = {}
        self._lock = threading.Lock()

    def is_open(self, key: str) -> bool:
        with self._lock:
            until = self._open_until.get(key, 0.0)
            if until > time.time():
                return True
            if until > 0.0:
                self._open_until.pop(key, None)
                self._failures[key] = 0
            return False

    def record_success(self, key: str) -> None:
        with self._lock:
            self._failures.pop(key, None)
            self._open_until.pop(key, None)

    def record_failure(self, key: str) -> None:
        with self._lock:
            self._failures[key] += 1
            if self._failures[key] >= self.failure_threshold:
                self._open_until[key] = time.time() + self.cooldown_seconds
                logger.warning(f"Circuit breaker OPEN for '{key}' ({self.cooldown_seconds}s)")


upstream_breaker = CircuitBreaker(failure_threshold=4, cooldown_seconds=60.0)


# ─── 4. PURE ASGI BROTLI COMPRESSION (Zero BaseHTTPMiddleware overhead) ──────
_COMPRESSIBLE_TYPES = (
    b"application/json",
    b"text/html",
    b"text/css",
    b"application/javascript",
    b"text/javascript",
    b"text/plain",
    b"image/svg+xml",
)


class BrotliCompressionMiddleware:
    """Pure ASGI Brotli compressor. Zero streaming/pipe overhead on video/image routes."""

    def __init__(self, app, skip_prefixes: tuple = (), minimum_size: int = 600):
        self.app = app
        self.skip_prefixes = skip_prefixes
        self.minimum_size = minimum_size

    async def __call__(self, scope, receive, send):
        if scope.get("type") != "http" or not _brotli:
            await self.app(scope, receive, send)
            return

        path = scope.get("path", "")
        if path.startswith(self.skip_prefixes):
            await self.app(scope, receive, send)
            return

        accept_br = False
        for k, v in scope.get("headers", []):
            if k == b"range":
                await self.app(scope, receive, send)
                return
            if k == b"accept-encoding" and b"br" in v.lower():
                accept_br = True

        if not accept_br:
            await self.app(scope, receive, send)
            return

        initial_message = None
        body_chunks = []
        passthrough = False

        async def send_wrapper(message):
            nonlocal initial_message, passthrough
            msg_type = message.get("type")
            if msg_type == "http.response.start":
                headers = dict(message.get("headers") or [])
                if b"content-encoding" in headers:
                    passthrough = True
                    await send(message)
                    return
                ct = headers.get(b"content-type", b"").split(b";")[0].strip().lower()
                if ct not in _COMPRESSIBLE_TYPES:
                    passthrough = True
                    await send(message)
                    return
                initial_message = message
                return

            if msg_type == "http.response.body":
                if passthrough or initial_message is None:
                    await send(message)
                    return
                more_body = message.get("more_body", False)
                chunk = message.get("body", b"")
                if more_body and not body_chunks:
                    # Streaming response: pass straight through without buffering
                    passthrough = True
                    await send(initial_message)
                    await send(message)
                    return
                body_chunks.append(chunk)
                if more_body:
                    return

                full_body = b"".join(body_chunks)
                if len(full_body) >= self.minimum_size:
                    compressed = _brotli.compress(full_body, quality=4)
                    hdrs = [
                        (k, v) for k, v in (initial_message.get("headers") or [])
                        if k.lower() not in (b"content-length", b"content-encoding")
                    ]
                    hdrs.append((b"content-encoding", b"br"))
                    hdrs.append((b"content-length", str(len(compressed)).encode("ascii")))
                    hdrs.append((b"vary", b"Accept-Encoding"))
                    initial_message["headers"] = hdrs
                    await send(initial_message)
                    await send({"type": "http.response.body", "body": compressed, "more_body": False})
                else:
                    await send(initial_message)
                    await send({"type": "http.response.body", "body": full_body, "more_body": False})
                return

            await send(message)

        await self.app(scope, receive, send_wrapper)


# ─── 5. PURE ASGI SLIDING-WINDOW RATE LIMITER ────────────────────────────────
class RateLimitMiddleware:
    """Pure ASGI rate limiter with zero streaming overhead."""

    def __init__(self, app, skip_prefixes: tuple = ()):
        self.app = app
        self.skip_prefixes = skip_prefixes
        self._hits: Dict[str, deque] = defaultdict(deque)
        self._lock = threading.Lock()

    def _get_limit(self, path: str, method: str) -> tuple[int, int]:
        if path.startswith("/api/requests/submit") and method == "POST":
            return 10, 60
        if path.startswith("/admin"):
            return 40, 60
        if path.startswith("/search"):
            return 90, 60
        if path.startswith("/api/stream"):
            return 120, 60
        return 300, 60

    async def __call__(self, scope, receive, send):
        if scope.get("type") != "http":
            await self.app(scope, receive, send)
            return
        path = scope.get("path", "")
        if path.startswith(self.skip_prefixes) or path.startswith("/static"):
            await self.app(scope, receive, send)
            return

        hdrs = dict(scope.get("headers") or [])
        ip = (
            hdrs.get(b"cf-connecting-ip", b"").decode("latin-1")
            or hdrs.get(b"x-real-ip", b"").decode("latin-1")
            or ((scope.get("client") or ("unknown", 0))[0])
        )
        method = scope.get("method", "GET")
        max_req, win = self._get_limit(path, method)
        bucket = f"{ip}:{path.split('/')[1] if '/' in path else 'root'}"
        now = time.time()

        blocked = False
        with self._lock:
            q = self._hits[bucket]
            cutoff = now - win
            while q and q[0] < cutoff:
                q.popleft()
            if len(q) >= max_req:
                blocked = True
            else:
                q.append(now)

        if blocked:
            body = json.dumps({"detail": "Rate limit exceeded. Please slow down."}).encode("utf-8")
            await send({
                "type": "http.response.start",
                "status": 429,
                "headers": [
                    (b"content-type", b"application/json"),
                    (b"retry-after", str(win).encode("ascii")),
                    (b"content-length", str(len(body)).encode("ascii")),
                ],
            })
            await send({"type": "http.response.body", "body": body, "more_body": False})
            return

        await self.app(scope, receive, send)


# ─── 6. PURE ASGI IDEMPOTENCY KEY MIDDLEWARE ─────────────────────────────────
class IdempotencyMiddleware:
    """Pure ASGI Idempotency-Key cache for POST requests."""

    def __init__(self, app, ttl_seconds: int = 600):
        self.app = app
        self.ttl_seconds = ttl_seconds
        self._store: Dict[str, tuple[float, int, bytes, list]] = {}
        self._lock = threading.Lock()

    async def __call__(self, scope, receive, send):
        if scope.get("type") != "http" or scope.get("method") != "POST":
            await self.app(scope, receive, send)
            return

        idem_key = ""
        for k, v in scope.get("headers", []):
            if k == b"idempotency-key":
                idem_key = v.decode("latin-1").strip()
                break
        if not idem_key:
            await self.app(scope, receive, send)
            return

        cache_k = f"{scope.get('path', '')}:{idem_key}"
        now = time.time()
        with self._lock:
            hit = self._store.get(cache_k)
            if hit and hit[0] > now:
                _, status_code, body, hdrs = hit
                replay_hdrs = list(hdrs) + [(b"x-idempotent-replay", b"true")]
                await send({"type": "http.response.start", "status": status_code, "headers": replay_hdrs})
                await send({"type": "http.response.body", "body": body, "more_body": False})
                return

        resp_status = 200
        resp_headers = []
        resp_chunks = []

        async def send_wrapper(message):
            nonlocal resp_status, resp_headers
            if message.get("type") == "http.response.start":
                resp_status = message.get("status", 200)
                resp_headers = list(message.get("headers") or [])
            elif message.get("type") == "http.response.body":
                resp_chunks.append(message.get("body", b""))
                if not message.get("more_body", False) and resp_status < 500:
                    with self._lock:
                        if len(self._store) > 2000:
                            self._store.clear()
                        self._store[cache_k] = (
                            now + self.ttl_seconds,
                            resp_status,
                            b"".join(resp_chunks),
                            resp_headers,
                        )
            await send(message)

        await self.app(scope, receive, send_wrapper)


# ─── 7. ARGON2ID PASSWORD HASHING + RBAC + SECURE COOKIES ────────────────────
def hash_password(password: str) -> str:
    if _ph:
        return _ph.hash(password)
    salt = secrets.token_hex(16)
    dk = hashlib.scrypt(password.encode("utf-8"), salt=salt.encode("utf-8"), n=16384, r=8, p=1)
    return f"scrypt${salt}${dk.hex()}"


def verify_password(password: str, stored_hash: str) -> bool:
    if not stored_hash:
        return False
    if stored_hash.startswith("$argon2") and _ph:
        try:
            return _ph.verify(stored_hash, password)
        except _Argon2VerifyError:
            return False
    if stored_hash.startswith("scrypt$"):
        try:
            _, salt, hex_dk = stored_hash.split("$", 2)
            dk = hashlib.scrypt(password.encode("utf-8"), salt=salt.encode("utf-8"), n=16384, r=8, p=1)
            return hmac.compare_digest(dk.hex(), hex_dk)
        except Exception:
            return False
    return secrets.compare_digest(password, stored_hash)


_COOKIE_SECRET = os.getenv("SESSION_SECRET") or os.getenv("ADMIN_SECRET") or secrets.token_hex(32)


def sign_session_cookie(username: str, role: str = "admin", ttl_seconds: int = 86400) -> str:
    exp = int(time.time()) + ttl_seconds
    payload = f"{username}|{role}|{exp}"
    sig = hmac.new(_COOKIE_SECRET.encode("utf-8"), payload.encode("utf-8"), hashlib.sha256).hexdigest()
    return f"{payload}|{sig}"


def verify_session_cookie(token: str) -> Optional[Dict[str, Any]]:
    if not token:
        return None
    try:
        username, role, exp_str, sig = token.split("|", 3)
        payload = f"{username}|{role}|{exp_str}"
        expected = hmac.new(_COOKIE_SECRET.encode("utf-8"), payload.encode("utf-8"), hashlib.sha256).hexdigest()
        if not hmac.compare_digest(sig, expected):
            return None
        if int(exp_str) < int(time.time()):
            return None
        return {"username": username, "role": role, "exp": int(exp_str)}
    except Exception:
        return None


def set_secure_session_cookie(response: Response, username: str, role: str, is_https: bool = True) -> None:
    token = sign_session_cookie(username, role=role)
    response.set_cookie(
        key="mv_session",
        value=token,
        max_age=86400,
        httponly=True,
        secure=is_https,
        samesite="lax",
        path="/",
    )


def require_rbac_role(allowed_roles: Set[str]):
    def _dep(request: Request):
        cookie_val = request.cookies.get("mv_session")
        sess = verify_session_cookie(cookie_val) if cookie_val else None
        if sess and sess.get("role") in allowed_roles:
            return sess
        raise HTTPException(status_code=403, detail="Insufficient role permissions")
    return _dep
