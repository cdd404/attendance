"""FastAPI application for the Acoustic Attendance System.

Supports multi-role authentication (Student, Employee, Factory Worker),
Android Keystore public-key registration, acoustic challenge sessions with 10-char nonces,
and biometric-authorized ECDSA P-256 attendance verification.
"""

from __future__ import annotations

import hmac
import os
from functools import lru_cache
from typing import Annotated

from dotenv import load_dotenv
from fastapi import Depends, FastAPI, Header, HTTPException, status
from fastapi.middleware.cors import CORSMiddleware
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import BaseModel, Field

from .session_service import (
    AccountNotFound,
    AttendanceRecord,
    AttendanceService,
    AttendanceSession,
    AuthenticationFailed,
    DuplicateAttendance,
    DuplicateSession,
    InvalidAttendanceSignature,
    InvalidChallenge,
    InvalidSession,
    KeyAlreadyRegistered,
    SessionExpired,
    SessionNotFound,
    User,
    UserKeyNotFound,
    hash_password,
)

load_dotenv()

app = FastAPI(
    title="Acoustic Attendance API",
    version="1.0.0",
    description="Backend API for acoustic attendance with Android Keystore & Biometric auth.",
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)

security = HTTPBearer(auto_error=False)


# --- Request & Response Models ---

class LoginRequest(BaseModel):
    user_id: str = Field(min_length=1, max_length=100)
    email: str = Field(min_length=3, max_length=150)
    password: str = Field(min_length=1, max_length=128)


class RegisterKeyRequest(BaseModel):
    public_key_pem: str = Field(min_length=50, max_length=2048)


class StartRequest(BaseModel):
    session_id: str = Field(min_length=36, max_length=36)
    nonce: str = Field(min_length=6, max_length=128)
    class_id: str = Field(min_length=1, max_length=100)
    title: str = Field(default="", max_length=150)
    created_at_ms: int
    expires_at_ms: int


class DemoSessionRequest(BaseModel):
    class_id: str = Field(default="CS-101", min_length=1, max_length=100)
    title: str = Field(default="Algorithms & Networks (Demo Session)", max_length=150)
    ttl_seconds: int = Field(default=1800, ge=15, le=3600)


class VerifyRequest(BaseModel):
    user_id: str = Field(min_length=1, max_length=100)
    session_id: str = Field(min_length=36, max_length=36)
    nonce: str = Field(min_length=6, max_length=128)
    expires_at_ms: int
    signature: str = Field(min_length=1, max_length=512)


# --- Storage Adapters ---

class FirestoreStore:
    """Production Firebase Admin Firestore storage adapter."""

    def __init__(self, db):
        self.db = db

    def get_user(self, user_id: str) -> User | None:
        doc = self.db.collection("users").document(user_id).get()
        if not doc.exists:
            # Fallback check legacy 'students' collection if migrating
            student_doc = self.db.collection("students").document(user_id).get()
            if student_doc.exists:
                data = student_doc.to_dict() or {}
                return User(
                    user_id=user_id,
                    email=data.get("email", f"{user_id}@acoustic.edu"),
                    password_hash=data.get("password_hash", ""),
                    salt=data.get("salt", ""),
                    name=data.get("name", user_id),
                    account_type="student",
                    department=data.get("class_id", "CS-101"),
                    public_key=data.get("public_key"),
                )
            return None
        data = doc.to_dict() or {}
        return User(
            user_id=user_id,
            email=data.get("email", ""),
            password_hash=data.get("password_hash", ""),
            salt=data.get("salt", ""),
            name=data.get("name", ""),
            account_type=data.get("account_type", "student"),
            department=data.get("department", "Default"),
            public_key=data.get("public_key"),
            account_status=data.get("account_status", "active"),
        )

    def get_user_by_email(self, email: str) -> User | None:
        docs = self.db.collection("users").where("email", "==", email.lower()).limit(1).get()
        for doc in docs:
            return self.get_user(doc.id)
        return None

    def create_user(self, user: User) -> bool:
        ref = self.db.collection("users").document(user.user_id)
        if ref.get().exists:
            return False
        ref.set({
            "user_id": user.user_id,
            "email": user.email.lower(),
            "password_hash": user.password_hash,
            "salt": user.salt,
            "name": user.name,
            "account_type": user.account_type,
            "department": user.department,
            "public_key": user.public_key,
            "account_status": user.account_status,
        })
        return True

    def update_user_public_key(self, user_id: str, public_key_pem: str) -> bool:
        ref = self.db.collection("users").document(user_id)
        if not ref.get().exists:
            return False
        ref.update({"public_key": public_key_pem})
        return True

    def create_session(self, session: AttendanceSession) -> bool:
        from google.cloud import firestore

        ref = self.db.collection("attendance_sessions").document(session.session_id)

        @firestore.transactional
        def create(transaction):
            if ref.get(transaction=transaction).exists:
                return False
            transaction.create(ref, {
                "session_id": session.session_id,
                "nonce": session.nonce,
                "class_id": session.class_id,
                "title": session.title,
                "created_at": session.created_at,
                "expires_at": session.expires_at,
                "status": "active",
            })
            return True

        return create(self.db.transaction())

    def get_session(self, session_id: str) -> AttendanceSession | None:
        snapshot = self.db.collection("attendance_sessions").document(session_id).get()
        if not snapshot.exists:
            return None
        data = snapshot.to_dict() or {}
        return AttendanceSession(
            session_id=session_id,
            nonce=data["nonce"],
            class_id=data["class_id"],
            title=data.get("title", f"Session {data.get('class_id')}"),
            created_at=data["created_at"],
            expires_at=data["expires_at"],
            status=data.get("status", "active"),
        )

    def list_sessions_for_class(self, class_id: str) -> list[AttendanceSession]:
        classes_to_query = list({class_id, "ALL", "DEMO", "demo", "CS-101"})
        try:
            snapshots = self.db.collection("attendance_sessions").where("class_id", "in", classes_to_query).get()
        except Exception:
            snapshots = self.db.collection("attendance_sessions").get()
        sessions = []
        for s in snapshots:
            d = s.to_dict() or {}
            c_id = d.get("class_id", "")
            if c_id in classes_to_query or not class_id:
                sessions.append(
                    AttendanceSession(
                        session_id=s.id,
                        nonce=d.get("nonce", ""),
                        class_id=c_id,
                        title=d.get("title", s.id),
                        created_at=d.get("created_at"),
                        expires_at=d.get("expires_at"),
                        status=d.get("status", "active"),
                    )
                )
        return sessions

    def record_attendance(self, record: AttendanceRecord) -> bool:
        from google.cloud import firestore

        session_ref = self.db.collection("attendance_sessions").document(record.session_id)
        record_id = f"{record.session_id}_{record.user_id}"
        record_ref = self.db.collection("attendance_records").document(record_id)

        @firestore.transactional
        def create(transaction):
            session_snapshot = session_ref.get(transaction=transaction)
            attendance_snapshot = record_ref.get(transaction=transaction)
            if not session_snapshot.exists or attendance_snapshot.exists:
                return False
            session_data = session_snapshot.to_dict() or {}
            expires_at = session_data.get("expires_at")
            if session_data.get("status") != "active" or not expires_at or expires_at <= record.timestamp:
                return False
            transaction.create(record_ref, {
                "user_id": record.user_id,
                "session_id": record.session_id,
                "period_or_shift": record.period_or_shift,
                "timestamp": record.timestamp,
                "verification_status": record.verification_status,
            })
            return True

        return create(self.db.transaction())

    def get_user_attendance_records(self, user_id: str) -> list[AttendanceRecord]:
        snapshots = self.db.collection("attendance_records").where("user_id", "==", user_id).get()
        records = []
        for s in snapshots:
            d = s.to_dict() or {}
            records.append(
                AttendanceRecord(
                    user_id=d.get("user_id", user_id),
                    session_id=d.get("session_id", ""),
                    timestamp=d.get("timestamp"),
                    period_or_shift=d.get("period_or_shift", ""),
                    verification_status=d.get("verification_status", "verified"),
                )
            )
        return records

    def get_user_record_for_session(self, user_id: str, session_id: str) -> AttendanceRecord | None:
        doc = self.db.collection("attendance_records").document(f"{session_id}_{user_id}").get()
        if not doc.exists:
            return None
        d = doc.to_dict() or {}
        return AttendanceRecord(
            user_id=d.get("user_id", user_id),
            session_id=d.get("session_id", session_id),
            timestamp=d.get("timestamp"),
            period_or_shift=d.get("period_or_shift", ""),
            verification_status=d.get("verification_status", "verified"),
        )


class InMemoryStore:
    """In-memory storage adapter for testing and offline operation."""

    def __init__(self):
        self.users: dict[str, User] = {}
        self.sessions: dict[str, AttendanceSession] = {}
        self.records: dict[str, AttendanceRecord] = {}

    def get_user(self, user_id: str) -> User | None:
        return self.users.get(user_id)

    def get_user_by_email(self, email: str) -> User | None:
        for u in self.users.values():
            if u.email.lower() == email.strip().lower():
                return u
        return None

    def create_user(self, user: User) -> bool:
        if user.user_id in self.users:
            return False
        self.users[user.user_id] = user
        return True

    def update_user_public_key(self, user_id: str, public_key_pem: str) -> bool:
        user = self.users.get(user_id)
        if not user:
            return False
        self.users[user_id] = User(
            user_id=user.user_id,
            email=user.email,
            password_hash=user.password_hash,
            salt=user.salt,
            name=user.name,
            account_type=user.account_type,
            department=user.department,
            public_key=public_key_pem,
            account_status=user.account_status,
        )
        return True

    def create_session(self, session: AttendanceSession) -> bool:
        if session.session_id in self.sessions:
            return False
        self.sessions[session.session_id] = session
        return True

    def get_session(self, session_id: str) -> AttendanceSession | None:
        return self.sessions.get(session_id)

    def list_sessions_for_class(self, class_id: str) -> list[AttendanceSession]:
        allowed = {class_id.lower(), "all", "demo", "cs-101"}
        return [s for s in self.sessions.values() if s.class_id.lower() in allowed or s.class_id == class_id]

    def record_attendance(self, record: AttendanceRecord) -> bool:
        session = self.sessions.get(record.session_id)
        key = f"{record.session_id}_{record.user_id}"
        if not session or key in self.records:
            return False
        if session.status != "active" or session.expires_at <= record.timestamp:
            return False
        self.records[key] = record
        return True

    def get_user_attendance_records(self, user_id: str) -> list[AttendanceRecord]:
        return [r for r in self.records.values() if r.user_id == user_id]

    def get_user_record_for_session(self, user_id: str, session_id: str) -> AttendanceRecord | None:
        return self.records.get(f"{session_id}_{user_id}")


def seed_default_users(store: AttendanceStore) -> None:
    """Pre-populates demonstration accounts for student, employee, worker, and teacher."""
    demo_users = [
        # Student account
        ("1CE24IC002", "student@acoustic.edu", "Student@123", "Rahul Sharma", "student", "CS-101"),
        # Employee account
        ("EMP001", "employee@acoustic.corp", "Employee@123", "Ananya Verma", "employee", "Engineering"),
        # Factory worker account
        ("WRK001", "worker@acoustic.factory", "Worker@123", "Suresh Kumar", "worker", "Assembly-Line-1"),
        # Teacher account
        ("TEACHER001", "teacher@acoustic.edu", "Teacher@123", "Dr. Ramesh Rao", "teacher", "CS-101"),
    ]
    for uid, email, password, name, role, dept in demo_users:
        existing = store.get_user(uid)
        if not existing or not existing.password_hash:
            pw_hash, salt = hash_password(password)
            user = User(
                user_id=uid,
                email=email,
                password_hash=pw_hash,
                salt=salt,
                name=name,
                account_type=role,
                department=dept,
            )
            store.create_user(user)

    # If Firebase Admin is available and using FirestoreStore, sync to Firebase Auth and collections
    if isinstance(store, FirestoreStore):
        try:
            from firebase_admin import auth

            for uid, email, password, name, role, dept in demo_users:
                # Sync into Firebase Authentication
                try:
                    auth.get_user(uid)
                except Exception:
                    try:
                        auth.create_user(
                            uid=uid,
                            email=email,
                            password=password,
                            display_name=name,
                        )
                        print(f"[Backend Info] Created Firebase Auth user: {uid} ({email})")
                    except Exception as err:
                        print(f"[Backend Info] Firebase Auth user {uid}: {err}")

                # Sync into Firestore legacy collections (students/teachers)
                col = "students" if role == "student" else ("teachers" if role == "teacher" else "workers")
                doc_ref = store.db.collection(col).document(uid)
                if not doc_ref.get().exists:
                    doc_ref.set({
                        "id": uid,
                        "name": name,
                        "email": email,
                        "role": role,
                        "class_id": dept,
                        "department": dept,
                    })

            # Ensure demo class document exists
            class_ref = store.db.collection("classes").document("CS-101")
            if not class_ref.get().exists:
                class_ref.set({
                    "class_id": "CS-101",
                    "name": "Computer Science - Section 101",
                    "teacher_id": "TEACHER001",
                    "students": ["1CE24IC002"],
                })
        except Exception as exc:
            print(f"[Backend Warning] Firestore/Auth sync note: {exc}")


def _resolve_firebase_cred_path() -> str | None:
    candidates = [
        os.environ.get("GOOGLE_APPLICATION_CREDENTIALS"),
        "miniproject-588ba-firebase-adminsdk-fbsvc-da9cb354f6.json",
        os.path.join(os.path.dirname(__file__), "..", "..", "miniproject-588ba-firebase-adminsdk-fbsvc-da9cb354f6.json"),
        os.path.join(os.path.dirname(__file__), "..", "miniproject-588ba-firebase-adminsdk-fbsvc-da9cb354f6.json"),
        r"C:\Users\HP\Documents\Codex\attendance\miniproject-588ba-firebase-adminsdk-fbsvc-da9cb354f6.json",
    ]
    for c in candidates:
        if c and os.path.exists(c):
            return os.path.abspath(c)
    return None


def _init_store() -> AttendanceStore:
    # Try Firebase initialization if environment is configured
    project_id = os.environ.get("FIREBASE_PROJECT_ID", "miniproject-588ba")
    cred_file = _resolve_firebase_cred_path()
    if cred_file or project_id:
        try:
            import firebase_admin
            from firebase_admin import credentials, firestore

            if not firebase_admin._apps:
                if cred_file and os.path.exists(cred_file):
                    cred = credentials.Certificate(cred_file)
                    firebase_admin.initialize_app(cred, {"projectId": project_id})
                    print(f"[Backend Info] Connected to Firebase using credentials: {cred_file}")
                else:
                    firebase_admin.initialize_app(options={"projectId": project_id})
                    print(f"[Backend Info] Connected to Firebase with project ID: {project_id}")
            db = firestore.client()
            store = FirestoreStore(db)
            seed_default_users(store)
            return store
        except Exception as exc:
            print(f"[Backend Warning] Could not connect to Firestore ({exc}). Using in-memory store.")

    store = InMemoryStore()
    seed_default_users(store)
    return store


@lru_cache(maxsize=1)
def get_service() -> AttendanceService:
    store = _init_store()
    jwt_secret = os.environ.get("JWT_SECRET_KEY", "acoustic-attendance-secret-key-2026")
    return AttendanceService(store, jwt_secret=jwt_secret)


def require_teacher_key(x_teacher_key: Annotated[str | None, Header()] = None) -> None:
    expected = os.environ.get("TEACHER_API_KEY", "")
    if not expected:
        raise HTTPException(status_code=503, detail="TEACHER_API_KEY is not configured")
    if not x_teacher_key or not hmac.compare_digest(
        x_teacher_key.encode("utf-8"), expected.encode("utf-8")
    ):
        raise HTTPException(status_code=401, detail="Invalid teacher API key")


def get_current_user(
    credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(security)]
) -> User:
    if not credentials or not credentials.credentials:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Authorization token required (Bearer)",
        )
    service = get_service()
    try:
        payload = service.verify_token(credentials.credentials)
    except AuthenticationFailed as exc:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail=str(exc)) from exc

    user_id = payload.get("sub")
    user = service.store.get_user(user_id)
    if not user:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Authenticated user no longer exists")
    return user


# --- Authentication Endpoints ---

@app.post("/auth/login")
def login(payload: LoginRequest):
    service = get_service()
    try:
        user, token = service.authenticate_user(
            user_id=payload.user_id,
            email=payload.email,
            password=payload.password,
        )
    except AccountNotFound as exc:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=str(exc)) from exc
    except AuthenticationFailed as exc:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail=str(exc)) from exc

    return {
        "access_token": token,
        "token_type": "bearer",
        "user": user.to_profile_dict(),
    }


@app.get("/auth/me")
def get_current_user_profile(user: Annotated[User, Depends(get_current_user)]):
    return user.to_profile_dict()


@app.post("/auth/register-key")
def register_public_key(
    payload: RegisterKeyRequest,
    user: Annotated[User, Depends(get_current_user)],
):
    service = get_service()
    try:
        service.register_public_key(user.user_id, payload.public_key_pem)
    except KeyAlreadyRegistered as exc:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc
    except AccountNotFound as exc:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=str(exc)) from exc

    return {"registered": True, "user_id": user.user_id, "message": "ECDSA P-256 public key registered successfully"}


# --- Attendance Schedule & Stats Endpoints ---

@app.get("/attendance/schedule")
def get_schedule(user: Annotated[User, Depends(get_current_user)]):
    service = get_service()
    schedule = service.get_user_schedule(user)
    stats = service.get_user_stats(user.user_id)
    return {
        "user_id": user.user_id,
        "account_type": user.account_type,
        "department": user.department,
        "attendance_percentage": stats["attendance_percentage"],
        "schedule": schedule,
    }


@app.get("/attendance/history")
def get_attendance_history(user: Annotated[User, Depends(get_current_user)]):
    service = get_service()
    records = service.store.get_user_attendance_records(user.user_id)
    return {
        "user_id": user.user_id,
        "records": [r.to_dict() for r in records],
    }


# --- Teacher / Controller Session Management ---

@app.post("/attendance/start")
def start_attendance(
    payload: StartRequest,
    _: Annotated[None, Depends(require_teacher_key)],
):
    service = get_service()
    try:
        session = service.start(payload.model_dump())
    except DuplicateSession as exc:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=str(exc)) from exc
    except InvalidSession as exc:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc
    return session.response()


@app.post("/attendance/demo-session")
def create_random_demo_session(
    payload: DemoSessionRequest = DemoSessionRequest(),
    x_teacher_key: Annotated[str | None, Header()] = None,
):
    """Creates an instant active attendance challenge (30 min duration, random 10-char nonce)."""
    expected = os.environ.get("TEACHER_API_KEY", "")
    if expected and x_teacher_key:
        if not hmac.compare_digest(x_teacher_key.encode("utf-8"), expected.encode("utf-8")):
            raise HTTPException(status_code=401, detail="Invalid teacher API key")

    import secrets
    import string
    import time
    import uuid

    alphabet = string.ascii_lowercase + string.digits
    nonce = "".join(secrets.choice(alphabet) for _ in range(6))
    session_id = str(uuid.uuid4())
    now_ms = int(time.time() * 1000)
    expires_at_ms = now_ms + payload.ttl_seconds * 1000

    service = get_service()
    try:
        session = service.start({

            
            "session_id": session_id,
            "nonce": nonce,
            "class_id": payload.class_id,
            "title": payload.title,
            "created_at_ms": now_ms,
            "expires_at_ms": expires_at_ms,
        })
    except Exception as exc:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc

    return {
        **session.response(),
        "ttl_seconds": payload.ttl_seconds,
        "message": "Demo attendance session created successfully in Firestore",
    }


@app.get("/attendance/session/{session_id}")
def get_attendance_session(
    session_id: str,
    _: Annotated[None, Depends(require_teacher_key)],
):
    service = get_service()
    try:
        return service.get_session(session_id).response()
    except SessionNotFound as exc:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=str(exc)) from exc


# --- Student / Worker Attendance Verification ---

@app.post("/attendance/verify")
def verify_attendance(
    payload: VerifyRequest,
    current_user: Annotated[User, Depends(get_current_user)],
):
    # Ensure authenticated user ID matches the payload user ID
    if current_user.user_id != payload.user_id:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Cannot mark attendance for another user ID",
        )

    service = get_service()
    try:
        record = service.verify(
            user_id=payload.user_id,
            session_id=payload.session_id,
            nonce=payload.nonce,
            expires_at_ms=payload.expires_at_ms,
            signature_b64=payload.signature,
        )
    except SessionNotFound as exc:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=str(exc)) from exc
    except UserKeyNotFound as exc:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc
    except DuplicateAttendance as exc:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=str(exc)) from exc
    except SessionExpired as exc:
        raise HTTPException(status_code=status.HTTP_410_GONE, detail=str(exc)) from exc
    except (InvalidChallenge, InvalidAttendanceSignature) as exc:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail=str(exc)) from exc

    return {
        "verified": True,
        "user_id": record.user_id,
        "session_id": record.session_id,
        "period_or_shift": record.period_or_shift,
        "verification_status": record.verification_status,
        "timestamp": record.timestamp.isoformat(),
    }
