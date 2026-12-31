"""
MovieVerse Accounts, Cross-Device Sync, Kids Mode/Parental PIN, and TV Pairing Code service.
- Pure stdlib SQLite (WAL mode) + PBKDF2-SHA256 password/PIN hashing + opaque hashed session tokens
- Zero external dependencies; completely optional so anonymous streaming continues untouched
"""
import hashlib
import json
import os
import re
import secrets
import sqlite3
import threading
import time
from typing import Any, Dict, List, Optional, Tuple

DB_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)), "data", "accounts.db")
SESSION_TTL_SECONDS = 90 * 24 * 3600
PAIR_TTL_SECONDS = 600
PBKDF2_ITERS = 210_000

_EMAIL_RE = re.compile(r"^[^@\s]{1,64}@[^@\s]{1,190}\.[^@\s]{2,24}$")
_db_lock = threading.Lock()
_initialized = False


def _conn() -> sqlite3.Connection:
    os.makedirs(os.path.dirname(DB_PATH), exist_ok=True)
    c = sqlite3.connect(DB_PATH, timeout=15.0, check_same_thread=False)
    c.row_factory = sqlite3.Row
    c.execute("PRAGMA journal_mode=WAL")
    c.execute("PRAGMA foreign_keys=ON")
    return c


def ensure_db() -> None:
    global _initialized
    if _initialized:
        return
    with _db_lock:
        if _initialized:
            return
        c = _conn()
        try:
            c.executescript(
                """
                CREATE TABLE IF NOT EXISTS users (
                    id TEXT PRIMARY KEY,
                    email TEXT UNIQUE NOT NULL,
                    display_name TEXT NOT NULL,
                    pw_hash TEXT NOT NULL,
                    pin_hash TEXT,
                    created_at INTEGER NOT NULL
                );
                CREATE TABLE IF NOT EXISTS sessions (
                    token_hash TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL,
                    device_label TEXT,
                    created_at INTEGER NOT NULL,
                    expires_at INTEGER NOT NULL,
                    FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
                );
                CREATE TABLE IF NOT EXISTS user_sync (
                    user_id TEXT PRIMARY KEY,
                    watchlist_json TEXT NOT NULL DEFAULT '[]',
                    continue_json TEXT NOT NULL DEFAULT '[]',
                    preferred_audio_lang TEXT NOT NULL DEFAULT 'en',
                    subtitle_offset_sec REAL NOT NULL DEFAULT 0.0,
                    profiles_json TEXT NOT NULL DEFAULT '[]',
                    active_profile_id TEXT NOT NULL DEFAULT 'main',
                    updated_at INTEGER NOT NULL,
                    FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
                );
                CREATE TABLE IF NOT EXISTS tv_pairings (
                    code TEXT PRIMARY KEY,
                    poll_token_hash TEXT UNIQUE NOT NULL,
                    user_id TEXT,
                    issued_token TEXT,
                    expires_at INTEGER NOT NULL,
                    approved_at INTEGER
                );
                CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions(user_id);
                CREATE INDEX IF NOT EXISTS idx_pair_exp ON tv_pairings(expires_at);
                """
            )
            c.commit()
            _initialized = True
        finally:
            c.close()


def _hash_secret(secret: str) -> str:
    salt = secrets.token_hex(16)
    dk = hashlib.pbkdf2_hmac("sha256", secret.encode("utf-8"), salt.encode("ascii"), PBKDF2_ITERS)
    return f"pbkdf2_sha256${PBKDF2_ITERS}${salt}${dk.hex()}"


def _verify_secret(secret: str, stored: Optional[str]) -> bool:
    if not stored or not secret:
        return False
    parts = stored.split("$")
    if len(parts) != 4 or parts[0] != "pbkdf2_sha256":
        return False
    try:
        iters = int(parts[1])
        salt = parts[2]
        expected_hex = parts[3]
        dk = hashlib.pbkdf2_hmac("sha256", secret.encode("utf-8"), salt.encode("ascii"), iters)
        return secrets.compare_digest(dk.hex(), expected_hex)
    except Exception:
        return False


def _token_hash(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def _default_profiles(display_name: str) -> List[Dict[str, Any]]:
    return [
        {"id": "main", "name": display_name[:24] or "Primary", "is_kids": False, "avatar": "crimson"},
        {"id": "kids", "name": "Kids", "is_kids": True, "avatar": "teal"},
    ]


def _issue_session(c: sqlite3.Connection, user_id: str, device_label: str = "") -> str:
    now = int(time.time())
    token = f"mv_{secrets.token_urlsafe(32)}"
    c.execute(
        "INSERT INTO sessions(token_hash, user_id, device_label, created_at, expires_at) VALUES(?, ?, ?, ?, ?)",
        (_token_hash(token), user_id, (device_label or "")[:40], now, now + SESSION_TTL_SECONDS),
    )
    return token


def _public_user(row: sqlite3.Row) -> Dict[str, Any]:
    return {
        "id": row["id"],
        "email": row["email"],
        "display_name": row["display_name"],
        "has_parental_pin": bool(row["pin_hash"]),
        "created_at": row["created_at"],
    }


def register_user(email: str, password: str, display_name: str = "", device_label: str = "") -> Tuple[Optional[Dict[str, Any]], Optional[str]]:
    ensure_db()
    clean_email = (email or "").strip().lower()
    if not _EMAIL_RE.match(clean_email):
        return None, "Please enter a valid email address."
    if not password or len(password) < 6:
        return None, "Password must be at least 6 characters."
    clean_name = (display_name or clean_email.split("@")[0]).strip()[:32] or "Viewer"
    uid = f"u_{secrets.token_hex(12)}"
    now = int(time.time())
    pw_hash = _hash_secret(password)
    profiles = _default_profiles(clean_name)

    with _db_lock:
        c = _conn()
        try:
            exists = c.execute("SELECT id FROM users WHERE email = ?", (clean_email,)).fetchone()
            if exists:
                return None, "An account with this email already exists."
            c.execute(
                "INSERT INTO users(id, email, display_name, pw_hash, pin_hash, created_at) VALUES(?, ?, ?, ?, NULL, ?)",
                (uid, clean_email, clean_name, pw_hash, now),
            )
            c.execute(
                "INSERT INTO user_sync(user_id, watchlist_json, continue_json, preferred_audio_lang, subtitle_offset_sec, profiles_json, active_profile_id, updated_at) VALUES(?, '[]', '[]', 'en', 0.0, ?, 'main', ?)",
                (uid, json.dumps(profiles), now),
            )
            token = _issue_session(c, uid, device_label)
            c.commit()
            user = {"id": uid, "email": clean_email, "display_name": clean_name, "has_parental_pin": False, "created_at": now}
            return {"token": token, "user": user}, None
        finally:
            c.close()


def login_user(email: str, password: str, device_label: str = "") -> Tuple[Optional[Dict[str, Any]], Optional[str]]:
    ensure_db()
    clean_email = (email or "").strip().lower()
    if not clean_email or not password:
        return None, "Email and password are required."
    with _db_lock:
        c = _conn()
        try:
            row = c.execute("SELECT * FROM users WHERE email = ?", (clean_email,)).fetchone()
            if not row or not _verify_secret(password, row["pw_hash"]):
                return None, "Invalid email or password."
            token = _issue_session(c, row["id"], device_label)
            c.commit()
            return {"token": token, "user": _public_user(row)}, None
        finally:
            c.close()


def get_user_by_token(token: Optional[str]) -> Optional[Dict[str, Any]]:
    ensure_db()
    if not token or not token.startswith("mv_"):
        return None
    now = int(time.time())
    with _db_lock:
        c = _conn()
        try:
            row = c.execute(
                """
                SELECT u.* FROM sessions s
                JOIN users u ON u.id = s.user_id
                WHERE s.token_hash = ? AND s.expires_at > ?
                """,
                (_token_hash(token), now),
            ).fetchone()
            return _public_user(row) if row else None
        finally:
            c.close()


def revoke_token(token: Optional[str]) -> None:
    ensure_db()
    if not token:
        return
    with _db_lock:
        c = _conn()
        try:
            c.execute("DELETE FROM sessions WHERE token_hash = ?", (_token_hash(token),))
            c.commit()
        finally:
            c.close()


def _sanitize_cards(raw: Any, limit: int = 80) -> List[Dict[str, Any]]:
    if not isinstance(raw, list):
        return []
    out: List[Dict[str, Any]] = []
    seen = set()
    for it in raw:
        if not isinstance(it, dict):
            continue
        sid = str(it.get("subject_id") or it.get("id") or "").strip()[:48]
        if not sid or sid in seen:
            continue
        seen.add(sid)
        clean = {
            "subject_id": sid,
            "title": str(it.get("title") or "")[:120],
            "cover": str(it.get("cover") or it.get("posterUrl") or "")[:500],
            "type": str(it.get("type") or "Movie")[:24],
            "season": int(it.get("season") or it.get("resumeSeason") or 0),
            "episode": int(it.get("episode") or it.get("resumeEpisode") or 0),
            "currentTime": float(it.get("currentTime") or 0.0),
            "duration": float(it.get("duration") or 0.0),
            "progress": float(it.get("progress") or 0.0),
            "savedAt": int(it.get("savedAt") or int(time.time() * 1000)),
        }
        out.append(clean)
        if len(out) >= limit:
            break
    return out


def _sanitize_profiles(raw: Any, fallback_name: str) -> List[Dict[str, Any]]:
    if not isinstance(raw, list) or not raw:
        return _default_profiles(fallback_name)
    out: List[Dict[str, Any]] = []
    seen = set()
    for p in raw[:4]:
        if not isinstance(p, dict):
            continue
        pid = re.sub(r"[^a-zA-Z0-9_-]", "", str(p.get("id") or ""))[:20] or f"p_{len(out)+1}"
        if pid in seen:
            continue
        seen.add(pid)
        out.append({
            "id": pid,
            "name": str(p.get("name") or "Viewer").strip()[:24] or "Viewer",
            "is_kids": bool(p.get("is_kids", False)),
            "avatar": str(p.get("avatar") or "crimson")[:16],
        })
    return out or _default_profiles(fallback_name)


def get_sync_state(user_id: str) -> Dict[str, Any]:
    ensure_db()
    with _db_lock:
        c = _conn()
        try:
            u = c.execute("SELECT * FROM users WHERE id = ?", (user_id,)).fetchone()
            row = c.execute("SELECT * FROM user_sync WHERE user_id = ?", (user_id,)).fetchone()
            if not u:
                return {}
            if not row:
                profiles = _default_profiles(u["display_name"])
                return {
                    "watchlist": [],
                    "continue_watching": [],
                    "preferred_audio_lang": "en",
                    "subtitle_offset_sec": 0.0,
                    "profiles": profiles,
                    "active_profile_id": "main",
                    "has_parental_pin": bool(u["pin_hash"]),
                    "updated_at": int(time.time()),
                }
            return {
                "watchlist": json.loads(row["watchlist_json"] or "[]"),
                "continue_watching": json.loads(row["continue_json"] or "[]"),
                "preferred_audio_lang": row["preferred_audio_lang"] or "en",
                "subtitle_offset_sec": float(row["subtitle_offset_sec"] or 0.0),
                "profiles": json.loads(row["profiles_json"] or "[]") or _default_profiles(u["display_name"]),
                "active_profile_id": row["active_profile_id"] or "main",
                "has_parental_pin": bool(u["pin_hash"]),
                "updated_at": int(row["updated_at"] or 0),
            }
        finally:
            c.close()


def save_sync_state(user_id: str, patch: Dict[str, Any]) -> Dict[str, Any]:
    ensure_db()
    now = int(time.time())
    with _db_lock:
        c = _conn()
        try:
            u = c.execute("SELECT * FROM users WHERE id = ?", (user_id,)).fetchone()
            if not u:
                return {}
            cur = c.execute("SELECT * FROM user_sync WHERE user_id = ?", (user_id,)).fetchone()
            cur_wl = json.loads(cur["watchlist_json"] or "[]") if cur else []
            cur_cw = json.loads(cur["continue_json"] or "[]") if cur else []
            cur_lang = (cur["preferred_audio_lang"] if cur else "en") or "en"
            cur_sub_off = float(cur["subtitle_offset_sec"]) if cur else 0.0
            cur_profiles = json.loads(cur["profiles_json"] or "[]") if cur else _default_profiles(u["display_name"])
            cur_active = (cur["active_profile_id"] if cur else "main") or "main"

            if "watchlist" in patch:
                cur_wl = _sanitize_cards(patch["watchlist"], limit=100)
            if "continue_watching" in patch:
                cur_cw = _sanitize_cards(patch["continue_watching"], limit=50)
            if "preferred_audio_lang" in patch:
                lang = str(patch["preferred_audio_lang"] or "en").strip().lower()[:16]
                cur_lang = lang or "en"
            if "subtitle_offset_sec" in patch:
                try:
                    cur_sub_off = max(-5.0, min(5.0, float(patch["subtitle_offset_sec"])))
                except Exception:
                    pass
            if "profiles" in patch:
                cur_profiles = _sanitize_profiles(patch["profiles"], u["display_name"])
            if "active_profile_id" in patch:
                apid = str(patch["active_profile_id"] or "main").strip()[:20]
                if any(p.get("id") == apid for p in cur_profiles):
                    cur_active = apid

            c.execute(
                """
                INSERT INTO user_sync(user_id, watchlist_json, continue_json, preferred_audio_lang, subtitle_offset_sec, profiles_json, active_profile_id, updated_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(user_id) DO UPDATE SET
                    watchlist_json=excluded.watchlist_json,
                    continue_json=excluded.continue_json,
                    preferred_audio_lang=excluded.preferred_audio_lang,
                    subtitle_offset_sec=excluded.subtitle_offset_sec,
                    profiles_json=excluded.profiles_json,
                    active_profile_id=excluded.active_profile_id,
                    updated_at=excluded.updated_at
                """,
                (user_id, json.dumps(cur_wl), json.dumps(cur_cw), cur_lang, cur_sub_off, json.dumps(cur_profiles), cur_active, now),
            )
            c.commit()
        finally:
            c.close()
    return get_sync_state(user_id)


def manage_parental_pin(user_id: str, action: str, pin: str) -> Tuple[bool, str]:
    ensure_db()
    clean_pin = re.sub(r"\D", "", str(pin or ""))
    with _db_lock:
        c = _conn()
        try:
            u = c.execute("SELECT pin_hash FROM users WHERE id = ?", (user_id,)).fetchone()
            if not u:
                return False, "Account not found."
            if action == "set":
                if len(clean_pin) != 4:
                    return False, "Parental PIN must be 4 digits."
                c.execute("UPDATE users SET pin_hash = ? WHERE id = ?", (_hash_secret(clean_pin), user_id))
                c.commit()
                return True, "Parental PIN saved."
            if action == "verify":
                if not u["pin_hash"]:
                    return True, "No PIN set."
                ok = _verify_secret(clean_pin, u["pin_hash"])
                return ok, ("PIN verified." if ok else "Incorrect PIN.")
            if action == "clear":
                if u["pin_hash"] and not _verify_secret(clean_pin, u["pin_hash"]):
                    return False, "Enter your current 4-digit PIN to remove it."
                c.execute("UPDATE users SET pin_hash = NULL WHERE id = ?", (user_id,))
                c.commit()
                return True, "Parental PIN removed."
            return False, "Invalid action."
        finally:
            c.close()


def create_tv_pairing() -> Dict[str, Any]:
    ensure_db()
    now = int(time.time())
    poll_token = f"pair_{secrets.token_urlsafe(24)}"
    poll_hash = _token_hash(poll_token)
    with _db_lock:
        c = _conn()
        try:
            c.execute("DELETE FROM tv_pairings WHERE expires_at <= ?", (now,))
            code = ""
            for _ in range(12):
                cand = f"{secrets.randbelow(900000) + 100000:06d}"
                if not c.execute("SELECT 1 FROM tv_pairings WHERE code = ?", (cand,)).fetchone():
                    code = cand
                    break
            if not code:
                raise RuntimeError("Could not allocate pairing code")
            c.execute(
                "INSERT INTO tv_pairings(code, poll_token_hash, user_id, issued_token, expires_at, approved_at) VALUES(?, ?, NULL, NULL, ?, NULL)",
                (code, poll_hash, now + PAIR_TTL_SECONDS),
            )
            c.commit()
            return {"code": code, "poll_token": poll_token, "expires_in": PAIR_TTL_SECONDS}
        finally:
            c.close()


def approve_tv_pairing(user_id: str, code: str) -> Tuple[bool, str]:
    ensure_db()
    clean_code = re.sub(r"\D", "", str(code or ""))
    if len(clean_code) != 6:
        return False, "Enter the 6-digit code shown on your TV."
    now = int(time.time())
    with _db_lock:
        c = _conn()
        try:
            row = c.execute("SELECT * FROM tv_pairings WHERE code = ? AND expires_at > ?", (clean_code, now)).fetchone()
            if not row:
                return False, "Pairing code expired or not found."
            if row["approved_at"]:
                return False, "This code has already been used."
            token = _issue_session(c, user_id, device_label="CinemaTV")
            c.execute(
                "UPDATE tv_pairings SET user_id = ?, issued_token = ?, approved_at = ? WHERE code = ?",
                (user_id, token, now, clean_code),
            )
            c.commit()
            return True, "TV linked! Your watchlist and progress will sync shortly."
        finally:
            c.close()


def poll_tv_pairing(poll_token: str) -> Dict[str, Any]:
    ensure_db()
    if not poll_token:
        return {"status": "expired"}
    now = int(time.time())
    ph = _token_hash(poll_token)
    with _db_lock:
        c = _conn()
        try:
            row = c.execute("SELECT * FROM tv_pairings WHERE poll_token_hash = ?", (ph,)).fetchone()
            if not row or row["expires_at"] <= now:
                if row:
                    c.execute("DELETE FROM tv_pairings WHERE code = ?", (row["code"],))
                    c.commit()
                return {"status": "expired"}
            if not row["approved_at"] or not row["issued_token"] or not row["user_id"]:
                return {"status": "pending"}
            u = c.execute("SELECT * FROM users WHERE id = ?", (row["user_id"],)).fetchone()
            token = row["issued_token"]
            c.execute("DELETE FROM tv_pairings WHERE code = ?", (row["code"],))
            c.commit()
            if not u:
                return {"status": "expired"}
            return {"status": "approved", "token": token, "user": _public_user(u)}
        finally:
            c.close()
