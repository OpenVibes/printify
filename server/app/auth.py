from __future__ import annotations

import hashlib
import re
import secrets
import threading
import time

from argon2 import PasswordHasher
from argon2.exceptions import InvalidHashError, VerificationError
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.db import Token, User, now
from app.errors import AppError

_ph = PasswordHasher()
EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")

SESSION_PREFIX = "pfs_"
API_PREFIX = "pfk_"


def hash_password(password: str) -> str:
    return _ph.hash(password)


def verify_password(password_hash: str, password: str) -> bool:
    try:
        return _ph.verify(password_hash, password)
    except (VerificationError, InvalidHashError):
        return False


def hash_token(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def issue_token(
    db: Session, user: User, kind: str, name: str = "", ttl_days: int | None = None
) -> tuple[str, Token]:
    prefix = SESSION_PREFIX if kind == "session" else API_PREFIX
    raw = prefix + secrets.token_urlsafe(32)
    row = Token(
        user_id=user.id,
        kind=kind,
        name=name[:120],
        token_hash=hash_token(raw),
        prefix=raw[:10],
        expires_at=(now() + ttl_days * 86400) if ttl_days else None,
    )
    db.add(row)
    db.flush()
    return raw, row


def normalize_email(email: str) -> str:
    email = (email or "").strip().lower()
    if not EMAIL_RE.match(email) or len(email) > 320:
        raise AppError(400, "invalid_email", "Enter a valid email address.")
    return email


def check_password_rules(password: str) -> None:
    if len(password or "") < 8:
        raise AppError(400, "weak_password", "Password must be at least 8 characters.")
    if len(password) > 256:
        raise AppError(400, "weak_password", "Password is too long.")


OWNER_EMAIL = "owner@printify.local"


def owner(db: Session) -> tuple[User, Token]:
    """The one user of a server without sign-in: the first admin, made on first use if needed."""
    user = db.scalar(select(User).where(User.is_admin.is_(True)).order_by(User.created_at)) or db.scalar(
        select(User).where(User.email == OWNER_EMAIL))
    if user is None:
        user = User(email=OWNER_EMAIL, name="Printify", password_hash="!", is_admin=True)  # "!" never verifies
        db.add(user)
        db.commit()
    return user, Token(id="open", user_id=user.id, kind="open", name="no sign-in", token_hash="", prefix="")


def authenticate(db: Session, auth_header: str | None, open_access: bool = False) -> tuple[User, Token]:
    """Who is calling. With open_access (AUTH=none) a request without a valid token is the owner."""
    if open_access:
        try:
            return authenticate(db, auth_header) if auth_header else owner(db)
        except AppError:
            return owner(db)
    if not auth_header:
        raise AppError(401, "unauthorized", "Sign in first (missing token).")
    parts = auth_header.split(None, 1)
    if len(parts) != 2 or parts[0].lower() != "bearer" or not parts[1].strip():
        raise AppError(401, "unauthorized", "Invalid Authorization header.")
    raw = parts[1].strip()
    if not (raw.startswith(SESSION_PREFIX) or raw.startswith(API_PREFIX)):
        raise AppError(401, "unauthorized", "Invalid token.")
    row = db.scalar(select(Token).where(Token.token_hash == hash_token(raw)))
    if row is None or (row.expires_at is not None and row.expires_at < now()):
        raise AppError(401, "unauthorized", "Your session has expired. Sign in again.")
    user = db.get(User, row.user_id)
    if user is None:
        raise AppError(401, "unauthorized", "Account no longer exists.")
    # Avoid a write on every request: update last_used at most once a minute.
    if row.last_used_at is None or now() - row.last_used_at > 60:
        row.last_used_at = now()
        db.commit()
    return user, row


class LoginThrottle:
    """Small in-memory brake on password guessing: 10 failures per email per 15 minutes."""

    def __init__(self, limit: int = 10, window: float = 900) -> None:
        self.limit, self.window = limit, window
        self._fails: dict[str, list[float]] = {}
        self._lock = threading.Lock()

    def check(self, key: str) -> None:
        with self._lock:
            t = time.time()
            fails = [x for x in self._fails.get(key, []) if t - x < self.window]
            self._fails[key] = fails
            if len(fails) >= self.limit:
                raise AppError(429, "too_many_attempts", "Too many failed sign-ins. Try again later.")

    def fail(self, key: str) -> None:
        with self._lock:
            self._fails.setdefault(key, []).append(time.time())

    def reset(self, key: str) -> None:
        with self._lock:
            self._fails.pop(key, None)
