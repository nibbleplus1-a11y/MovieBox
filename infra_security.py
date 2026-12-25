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
from typing import Any, Callable, Dict, Optional, Set

from fastapi import HTTPException, Request, Response
from starlette.middleware.base import BaseHTTPMiddleware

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
    fmt = logging.Formatter(
        '{"ts":"%(asctime)s","level":"%(levelname)s","logger":"%(name)s","msg":%(message)s}'
        if False else "%(asctime)s [%(levelname)s] %(name)s: %(message)s"
    )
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
                socket_connect_timeout=1.5,
                socket_timeout=1.5,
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


# ─── 4. BROTLI + GZIP COMPRESSION MIDDLEWARE ─────────────────────────────────
_COMPRESSIBLE_TYPES = (
    "application/json",
    "text/html",
    "text/css",
    "application/javascript",
    "text/javascript",
    "text/plain",
    "image/svg+xml",
)


class BrotliCompressionMiddleware(BaseHTTPMiddleware):
    def __init__(self, app, skip_prefixes: tuple = (), minimum_size: int = 600):
        super().__init__(app)
        self.skip_prefixes = skip_prefixes
        self.minimum_size = minimum_size

    async def dispatch(self, request: Request, call_next: Callable):
        response = await call_next(request)
        path = request.url.path
        if any(path.startswith(p) for p in self.skip_prefixes):
            return response
        if response.headers.get("content-encoding"):
            return response
        ct = (response.headers.get("content-type") or "").split(";")[0].strip().lower()
        if ct not in _COMPRESSIBLE_TYPES:
            return response
        ae = (request.headers.get("accept-encoding") or "").lower()
        use_br = bool(_brotli and "br" in ae)
        use_gz = "gzip" in ae
        if not (use_br or use_gz):
            return response

        body = getattr(response, "body", None)
        if body is None:
            return response
        if len(body) < self.minimum_size:
            return response

        if use_br:
            compressed = _brotli.compress(body, quality=4)
            enc = "br"
        else:
            compressed = gzip.compress(body, compresslevel=5)
            enc = "gzip"

        headers = dict(response.headers)
        headers["content-encoding"] = enc
        headers["content-length"] = str(len(compressed))
        headers["vary"] = "Accept-Encoding"
        return Response(
            content=compressed,
            status_code=response.status_code,
            headers=headers,
            media_type=response.media_type,
        )


# ─── 5. SLIDING-WINDOW RATE LIMITER ──────────────────────────────────────────
class RateLimitMiddleware(BaseHTTPMiddleware):
    def __init__(self, app, skip_prefixes: tuple = ()):
        super().__init__(app)
        self.skip_prefixes = skip_prefixes
        self._hits: Dict[str, deque] = defaultdict(deque)
        self._lock = threading.Lock()

    def _get_limit(self, path: str, method: str) -> tuple[int, int]:
        # (max_requests, window_seconds)
        if path.startswith("/api/requests/submit") and method == "POST":
            return 10, 60
        if path.startswith("/admin"):
            return 40, 60
        if path.startswith("/search"):
            return 60, 60
        if path.startswith("/api/stream"):
            return 80, 60
        return 240, 60

    async def dispatch(self, request: Request, call_next: Callable):
        path = request.url.path
        if any(path.startswith(p) for p in self.skip_prefixes) or path.startswith("/static"):
            return await call_next(request)

        ip = (
            request.headers.get("cf-connecting-ip")
            or request.headers.get("x-real-ip")
            or (request.client.host if request.client else "unknown")
        )
        max_req, win = self._get_limit(path, request.method)
        bucket = f"{ip}:{path.split('/')[1] if '/' in path else 'root'}"
        now = time.time()

        with self._lock:
            q = self._hits[bucket]
            cutoff = now - win
            while q and q[0] < cutoff:
                q.popleft()
            if len(q) >= max_req:
                return Response(
                    content=json.dumps({"detail": "Rate limit exceeded. Please slow down."}),
                    status_code=429,
                    media_type="application/json",
                    headers={"Retry-After": str(win)},
                )
            q.append(now)

        return await call_next(request)


# ─── 6. IDEMPOTENCY KEY MIDDLEWARE ───────────────────────────────────────────
class IdempotencyMiddleware(BaseHTTPMiddleware):
    def __init__(self, app, ttl_seconds: int = 600):
        super().__init__(app)
        self.ttl_seconds = ttl_seconds
        self._store: Dict[str, tuple[float, int, bytes, str]] = {}
        self._lock = threading.Lock()

    async def dispatch(self, request: Request, call_next: Callable):
        if request.method != "POST":
            return await call_next(request)
        idem_key = (request.headers.get("idempotency-key") or "").strip()
        if not idem_key:
            return await call_next(request)

        cache_k = f"{request.url.path}:{idem_key}"
        now = time.time()
        with self._lock:
            hit = self._store.get(cache_k)
            if hit and hit[0] > now:
                _, status_code, body, media_type = hit
                return Response(
                    content=body,
                    status_code=status_code,
                    media_type=media_type,
                    headers={"X-Idempotent-Replay": "true"},
                )

        response = await call_next(request)
        body = getattr(response, "body", None)
        if body is not None and response.status_code < 500:
            with self._lock:
                if len(self._store) > 2000:
                    self._store.clear()
                self._store[cache_k] = (
                    now + self.ttl_seconds,
                    response.status_code,
                    bytes(body),
                    response.media_type or "application/json",
                )
        return response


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
