"""Attendance session, authentication, and signature rules, independent from Firebase and HTTP."""

from __future__ import annotations

import base64
import binascii
import hashlib
import os
import re
import secrets
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Protocol

import jwt
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


@dataclass(frozen=True)
class User:
    user_id: str
    email: str
    password_hash: str
    salt: str
    name: str
    account_type: str  # "student", "employee", "worker"
    department: str
    public_key: str | None = None
    account_status: str = "active"

    def to_profile_dict(self) -> dict:
        return {
            "user_id": self.user_id,
            "email": self.email,
            "name": self.name,
            "account_type": self.account_type,
            "department": self.department,
            "has_registered_key": bool(self.public_key),
            "account_status": self.account_status,
        }


@dataclass(frozen=True)
class AttendanceSession:
    session_id: str
    nonce: str
    class_id: str
    title: str
    created_at: datetime
    expires_at: datetime
    status: str = "active"

    def response(self) -> dict:
        return {
            "session_id": self.session_id,
            "nonce": self.nonce,
            "class_id": self.class_id,
            "title": self.title,
            "created_at": self.created_at.isoformat(),
            "expires_at": self.expires_at.isoformat(),
            "expires_at_ms": int(self.expires_at.timestamp() * 1000),
            "status": self.current_status(),
        }

    def current_status(self, now: datetime | None = None) -> str:
        now = now or datetime.now(timezone.utc)
        return "active" if self.status == "active" and self.expires_at > now else "expired"


@dataclass(frozen=True)
class AttendanceRecord:
    user_id: str
    session_id: str
    timestamp: datetime
    period_or_shift: str = ""
    verification_status: str = "verified"

    def to_dict(self) -> dict:
        return {
            "user_id": self.user_id,
            "session_id": self.session_id,
            "period_or_shift": self.period_or_shift,
            "timestamp": self.timestamp.isoformat(),
            "verification_status": self.verification_status,
        }


class AttendanceStore(Protocol):
    def create_session(self, session: AttendanceSession) -> bool: ...
    def get_session(self, session_id: str) -> AttendanceSession | None: ...
    def list_sessions_for_class(self, class_id: str) -> list[AttendanceSession]: ...
    def get_user(self, user_id: str) -> User | None: ...
    def get_user_by_email(self, email: str) -> User | None: ...
    def create_user(self, user: User) -> bool: ...
    def update_user_public_key(self, user_id: str, public_key_pem: str) -> bool: ...
    def record_attendance(self, record: AttendanceRecord) -> bool: ...
    def get_user_attendance_records(self, user_id: str) -> list[AttendanceRecord]: ...
    def get_user_record_for_session(self, user_id: str, session_id: str) -> AttendanceRecord | None: ...


class InvalidSession(ValueError):
    pass


class DuplicateSession(ValueError):
    pass


class SessionNotFound(LookupError):
    pass


class SessionExpired(ValueError):
    pass


class InvalidChallenge(ValueError):
    pass


class UserKeyNotFound(LookupError):
    pass


class KeyAlreadyRegistered(ValueError):
    pass


class InvalidAttendanceSignature(ValueError):
    pass


class DuplicateAttendance(ValueError):
    pass


class AuthenticationFailed(ValueError):
    pass


class AccountNotFound(LookupError):
    pass


SESSION_SECONDS_MIN = 15
SESSION_SECONDS_MAX = 3600
_SAFE_ID = re.compile(r"^[A-Za-z0-9_-]{1,100}$")
# Accept 6-character demo nonces as well as longer nonces for backward-compatibility
_SAFE_NONCE = re.compile(r"^[A-Za-z0-9_-]{6,128}$")

JWT_SECRET_DEFAULT = "acoustic-attendance-secure-jwt-key-32bytes-min-change-prod"
JWT_ALGORITHM = "HS256"


def hash_password(password: str, salt: str | None = None) -> tuple[str, str]:
    """Cryptographically secure PBKDF2-HMAC-SHA256 password hashing."""
    if not salt:
        salt = secrets.token_hex(16)
    pw_hash = hashlib.pbkdf2_hmac(
        "sha256", password.encode("utf-8"), salt.encode("utf-8"), 100_000
    ).hex()
    return pw_hash, salt


def verify_password(password: str, pw_hash: str, salt: str) -> bool:
    expected_hash, _ = hash_password(password, salt)
    return secrets.compare_digest(expected_hash, pw_hash)


def canonical_attendance_message(
    user_id: str,
    session_id: str,
    nonce: str,
    expires_at_ms: int,
) -> bytes:
    """Exact UTF-8 bytes signed by Android SHA256withECDSA (DER signature)."""
    if not _SAFE_ID.fullmatch(user_id):
        raise InvalidChallenge("Invalid user ID")
    try:
        if str(uuid.UUID(session_id)) != session_id.lower():
            raise ValueError
    except (ValueError, TypeError, AttributeError) as exc:
        raise InvalidChallenge("Invalid session ID") from exc
    if not _SAFE_NONCE.fullmatch(nonce):
        raise InvalidChallenge("Invalid nonce format")
    return f"attendance-v1\n{user_id}\n{session_id}\n{nonce}\n{expires_at_ms}\n".encode("utf-8")


class AttendanceService:
    def __init__(self, store: AttendanceStore, jwt_secret: str = JWT_SECRET_DEFAULT):
        self.store = store
        self.jwt_secret = jwt_secret

    def create_token(self, user: User) -> str:
        payload = {
            "sub": user.user_id,
            "email": user.email,
            "role": user.account_type,
            "name": user.name,
            "dept": user.department,
            "iat": int(datetime.now(timezone.utc).timestamp()),
            "exp": int(datetime.now(timezone.utc).timestamp()) + 86400 * 7,  # 7-day token
        }
        return jwt.encode(payload, self.jwt_secret, algorithm=JWT_ALGORITHM)

    def verify_token(self, token: str) -> dict:
        try:
            return jwt.decode(token, self.jwt_secret, algorithms=[JWT_ALGORITHM])
        except (jwt.PyJWTError, Exception) as exc:
            raise AuthenticationFailed("Invalid or expired session token") from exc

    def authenticate_user(self, user_id: str, email: str, password: str) -> tuple[User, str]:
        user = self.store.get_user(user_id)
        if not user:
            raise AccountNotFound("Account with specified user ID does not exist")
        # Ensure email matches registered user ID
        if user.email.lower() != email.strip().lower():
            raise AuthenticationFailed("Registered ID does not match the provided email address")
        if not verify_password(password, user.password_hash, user.salt):
            raise AuthenticationFailed("Invalid password")
        if user.account_status != "active":
            raise AuthenticationFailed(f"Account is {user.account_status}")

        token = self.create_token(user)
        return user, token

    def register_public_key(self, user_id: str, public_key_pem: str, overwrite: bool = False) -> bool:
        user = self.store.get_user(user_id)
        if not user:
            raise AccountNotFound("User not found")
        if user.public_key and not overwrite:
            # If the user is submitting the exact same key, allow it idempotently
            if user.public_key.strip() != public_key_pem.strip():
                raise KeyAlreadyRegistered("A cryptographic key pair is already registered for this user")

        # Validate that the supplied public key is valid ECDSA P-256 PEM
        try:
            loaded_key = serialization.load_pem_public_key(public_key_pem.encode("utf-8"))
            if not isinstance(loaded_key, ec.EllipticCurvePublicKey) or not isinstance(
                loaded_key.curve, ec.SECP256R1
            ):
                raise ValueError("Public key must be ECDSA SECP256R1 (P-256)")
        except Exception as exc:
            raise ValueError(f"Invalid ECDSA P-256 public key PEM: {exc}") from exc

        return self.store.update_user_public_key(user_id, public_key_pem)

    def start(self, payload: dict, now: datetime | None = None) -> AttendanceSession:
        now = now or datetime.now(timezone.utc)
        session_id = payload.get("session_id", "")
        nonce = payload.get("nonce", "")
        class_id = payload.get("class_id", "")
        title = payload.get("title", f"Session {class_id}")
        created_at_ms = payload.get("created_at_ms")
        expires_at_ms = payload.get("expires_at_ms")

        if not isinstance(session_id, str):
            raise InvalidSession("session_id must be a UUID")
        try:
            parsed_id = str(uuid.UUID(session_id))
        except (ValueError, TypeError, AttributeError) as exc:
            raise InvalidSession("session_id must be a UUID") from exc
        if parsed_id != session_id:
            raise InvalidSession("session_id must use canonical UUID format")
        if not _SAFE_NONCE.fullmatch(nonce):
            raise InvalidSession("nonce must be an alphanumeric token of 10-128 characters")
        if not isinstance(class_id, str) or not _SAFE_ID.fullmatch(class_id):
            raise InvalidSession("class_id may contain only letters, numbers, '_' and '-'")
        if not isinstance(created_at_ms, int) or not isinstance(expires_at_ms, int):
            raise InvalidSession("created_at_ms and expires_at_ms must be integer milliseconds")

        try:
            created_at = datetime.fromtimestamp(created_at_ms / 1000, timezone.utc)
            expires_at = datetime.fromtimestamp(expires_at_ms / 1000, timezone.utc)
        except (OverflowError, OSError, ValueError) as exc:
            raise InvalidSession("session timestamps are out of range") from exc
        if abs((created_at - now).total_seconds()) > 60:
            raise InvalidSession("teacher clock is more than 60 seconds from backend time")
        duration = (expires_at - created_at).total_seconds()
        if not SESSION_SECONDS_MIN <= duration <= SESSION_SECONDS_MAX:
            raise InvalidSession(
                f"session duration must be {SESSION_SECONDS_MIN}–{SESSION_SECONDS_MAX} seconds"
            )

        session = AttendanceSession(
            session_id=session_id,
            nonce=nonce,
            class_id=class_id,
            title=title,
            created_at=created_at,
            expires_at=expires_at,
        )
        if not self.store.create_session(session):
            raise DuplicateSession("session_id already exists")
        return session

    def get_session(self, session_id: str) -> AttendanceSession:
        session = self.store.get_session(session_id)
        if session is None:
            raise SessionNotFound("attendance session not found")
        return session

    def get_user_schedule(self, user: User, now: datetime | None = None) -> list[dict]:
        """Returns today's schedule for user's class/department with attendance status."""
        now = now or datetime.now(timezone.utc)
        sessions = self.store.list_sessions_for_class(user.department)
        records = {r.session_id: r for r in self.store.get_user_attendance_records(user.user_id)}

        schedule = []
        for s in sessions:
            rec = records.get(s.session_id)
            if rec:
                status = "Present"
            elif s.expires_at < now:
                status = "Expired"
            else:
                status = "Available"

            schedule.append({
                "session_id": s.session_id,
                "title": s.title,
                "class_id": s.class_id,
                "start_time": s.created_at.strftime("%H:%M"),
                "end_time": s.expires_at.strftime("%H:%M"),
                "expires_at_ms": int(s.expires_at.timestamp() * 1000),
                "status": status,
                "can_mark": status == "Available",
            })
        return schedule

    def get_user_stats(self, user_id: str) -> dict:
        user = self.store.get_user(user_id)
        if not user:
            raise AccountNotFound("User not found")
        records = self.store.get_user_attendance_records(user_id)
        total_sessions = max(len(self.store.list_sessions_for_class(user.department)), len(records), 1)
        present_count = len(records)
        percentage = round((present_count / total_sessions) * 100.0, 1)

        return {
            "total_sessions": total_sessions,
            "present_count": present_count,
            "attendance_percentage": percentage,
        }

    def verify(
        self,
        user_id: str,
        session_id: str,
        nonce: str,
        expires_at_ms: int,
        signature_b64: str,
        now: datetime | None = None,
    ) -> AttendanceRecord:
        now = now or datetime.now(timezone.utc)
        session = self.get_session(session_id)
        if session.current_status(now) != "active":
            raise SessionExpired("attendance session has expired")
        stored_expiry_ms = int(session.expires_at.timestamp() * 1000)
        if not isinstance(nonce, str) or stored_expiry_ms != expires_at_ms or not secrets.compare_digest(session.nonce, nonce):
            raise InvalidChallenge("nonce or expiry does not match the stored session")

        user = self.store.get_user(user_id)
        if not user or not user.public_key:
            raise UserKeyNotFound("User has no registered cryptographic public key")

        public_key_pem = user.public_key
        try:
            public_key = serialization.load_pem_public_key(public_key_pem.encode("utf-8"))
            if not isinstance(public_key, ec.EllipticCurvePublicKey) or not isinstance(
                public_key.curve, ec.SECP256R1
            ):
                raise ValueError("registered key must be ECDSA P-256")
            signature = base64.b64decode(signature_b64, validate=True)
            message = canonical_attendance_message(user_id, session_id, nonce, expires_at_ms)
            
            # Diagnostic calculations for troubleshooting
            sha256_hash = hashlib.sha256(message).hexdigest()
            pubkey_der = public_key.public_bytes(
                serialization.Encoding.DER,
                serialization.PublicFormat.SubjectPublicKeyInfo
            )
            pubkey_fp = hashlib.sha256(pubkey_der).hexdigest()
            print("=== [BACKEND ECDSA VERIFICATION DIAGNOSTICS] ===")
            print(f"Student ID               : {user_id}")
            print(f"Session ID               : {session_id}")
            print(f"Nonce ({len(nonce)} chars)          : {nonce}")
            print(f"ExpiresAtMs              : {expires_at_ms}")
            print(f"Challenge Message Bytes  : {len(message)} bytes")
            print(f"Challenge SHA-256 Digest : {sha256_hash}")
            print(f"Firestore PubKey FP      : {pubkey_fp}")
            print(f"Signature Byte Length    : {len(signature)} bytes")
            print("================================================")

            # ECDSA(SHA-256) hashes the canonical message once. Do not pre-hash it.
            public_key.verify(signature, message, ec.ECDSA(hashes.SHA256()))
            print(f"[Backend Info] Signature verification PASSED for {user_id}")
        except (ValueError, TypeError, binascii.Error, InvalidSignature) as exc:
            diag_summary = f"(Backend SHA256: {sha256_hash[:16]}..., PubKeyFP: {pubkey_fp[:16]}...)" if 'sha256_hash' in locals() else ""
            err_msg = f"Digital signature is invalid or does not match challenge {diag_summary}".strip()
            print(f"[Backend Error] Verification FAILED for {user_id}: {exc} {diag_summary}")
            raise InvalidAttendanceSignature(err_msg) from exc

        record = AttendanceRecord(
            user_id=user_id,
            session_id=session_id,
            timestamp=now,
            period_or_shift=session.title,
            verification_status="verified",
        )
        if not self.store.record_attendance(record):
            raise DuplicateAttendance("Attendance has already been recorded for this session")
        return record
