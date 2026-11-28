import base64
import unittest
import uuid
from datetime import datetime, timedelta, timezone

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from app.session_service import (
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
    User,
    UserKeyNotFound,
    canonical_attendance_message,
    hash_password,
)


class MemoryStore:
    def __init__(self):
        self.users = {}
        self.sessions = {}
        self.records = {}

    def get_user(self, user_id):
        return self.users.get(user_id)

    def get_user_by_email(self, email):
        for u in self.users.values():
            if u.email.lower() == email.lower():
                return u
        return None

    def create_user(self, user):
        if user.user_id in self.users:
            return False
        self.users[user.user_id] = user
        return True

    def update_user_public_key(self, user_id, public_key_pem):
        u = self.users.get(user_id)
        if not u:
            return False
        self.users[user_id] = User(
            user_id=u.user_id,
            email=u.email,
            password_hash=u.password_hash,
            salt=u.salt,
            name=u.name,
            account_type=u.account_type,
            department=u.department,
            public_key=public_key_pem,
            account_status=u.account_status,
        )
        return True

    def create_session(self, session):
        if session.session_id in self.sessions:
            return False
        self.sessions[session.session_id] = session
        return True

    def get_session(self, session_id):
        return self.sessions.get(session_id)

    def list_sessions_for_class(self, class_id):
        return [s for s in self.sessions.values() if s.class_id == class_id]

    def record_attendance(self, record):
        key = (record.session_id, record.user_id)
        if key in self.records:
            return False
        session = self.sessions.get(record.session_id)
        if not session or session.expires_at <= record.timestamp:
            return False
        self.records[key] = record
        return True

    def get_user_attendance_records(self, user_id):
        return [r for r in self.records.values() if r.user_id == user_id]

    def get_user_record_for_session(self, user_id, session_id):
        return self.records.get((session_id, user_id))


class AttendanceServiceTest(unittest.TestCase):
    def setUp(self):
        self.store = MemoryStore()
        self.service = AttendanceService(self.store)
        self.now = datetime.now(timezone.utc)
        self.now_ms = int(self.now.timestamp() * 1000)
        self.session_id = str(uuid.uuid4())
        # 10-character alphanumeric nonce
        self.nonce = "A1B2C3D4E5"
        self.payload = {
            "session_id": self.session_id,
            "nonce": self.nonce,
            "class_id": "CS-101",
            "title": "Period 1: Algorithms",
            "created_at_ms": self.now_ms,
            "expires_at_ms": self.now_ms + 120_000,
        }

        # Generate P-256 test key
        self.private_key = ec.generate_private_key(ec.SECP256R1())
        self.public_key_pem = self.private_key.public_key().public_bytes(
            serialization.Encoding.PEM,
            serialization.PublicFormat.SubjectPublicKeyInfo,
        ).decode("ascii")

        # Create student user
        pw_hash, salt = hash_password("Student@123")
        self.student = User(
            user_id="1CE24IC002",
            email="student@acoustic.edu",
            password_hash=pw_hash,
            salt=salt,
            name="Rahul Sharma",
            account_type="student",
            department="CS-101",
            public_key=self.public_key_pem,
        )
        self.store.create_user(self.student)

        # Create employee user without key
        emp_hash, emp_salt = hash_password("Employee@123")
        self.employee = User(
            user_id="EMP001",
            email="emp@acoustic.corp",
            password_hash=emp_hash,
            salt=emp_salt,
            name="Ananya Verma",
            account_type="employee",
            department="Engineering",
            public_key=None,
        )
        self.store.create_user(self.employee)

        # Create worker user
        wrk_hash, wrk_salt = hash_password("Worker@123")
        self.worker = User(
            user_id="WRK001",
            email="worker@acoustic.factory",
            password_hash=wrk_hash,
            salt=wrk_salt,
            name="Suresh Kumar",
            account_type="worker",
            department="Assembly-Line-1",
            public_key=None,
        )
        self.store.create_user(self.worker)

    def start(self):
        return self.service.start(self.payload, now=self.now)

    def signed_request(self, *, user_id="1CE24IC002", nonce=None, expires_at_ms=None):
        session = self.store.get_session(self.session_id)
        nonce = nonce or session.nonce
        expires_at_ms = expires_at_ms or int(session.expires_at.timestamp() * 1000)
        message = canonical_attendance_message(
            user_id, self.session_id, nonce, expires_at_ms
        )
        signature = self.private_key.sign(message, ec.ECDSA(hashes.SHA256()))
        return {
            "user_id": user_id,
            "session_id": self.session_id,
            "nonce": nonce,
            "expires_at_ms": expires_at_ms,
            "signature_b64": base64.b64encode(signature).decode("ascii"),
        }

    def verify(self, request, now=None):
        return self.service.verify(**request, now=now or self.now)

    # --- Authentication Tests ---

    def test_successful_login_student(self):
        user, token = self.service.authenticate_user("1CE24IC002", "student@acoustic.edu", "Student@123")
        self.assertEqual(user.user_id, "1CE24IC002")
        self.assertEqual(user.account_type, "student")
        payload = self.service.verify_token(token)
        self.assertEqual(payload["sub"], "1CE24IC002")

    def test_login_rejects_wrong_password(self):
        with self.assertRaises(AuthenticationFailed):
            self.service.authenticate_user("1CE24IC002", "student@acoustic.edu", "WrongPassword")

    def test_login_rejects_mismatched_email(self):
        with self.assertRaises(AuthenticationFailed):
            self.service.authenticate_user("1CE24IC002", "other@acoustic.edu", "Student@123")

    def test_login_rejects_nonexistent_user(self):
        with self.assertRaises(AccountNotFound):
            self.service.authenticate_user("NONEXISTENT", "none@acoustic.edu", "Pass@123")

    # --- Public Key Registration Tests ---

    def test_register_public_key_success(self):
        self.service.register_public_key("EMP001", self.public_key_pem)
        updated = self.store.get_user("EMP001")
        self.assertEqual(updated.public_key, self.public_key_pem)

    def test_prevent_unauthorized_key_replacement(self):
        """Registering a *different* key without overwrite=True must raise KeyAlreadyRegistered."""
        different_key = ec.generate_private_key(ec.SECP256R1()).public_key().public_bytes(
            serialization.Encoding.PEM,
            serialization.PublicFormat.SubjectPublicKeyInfo,
        ).decode("ascii")
        with self.assertRaises(KeyAlreadyRegistered):
            self.service.register_public_key("1CE24IC002", different_key)

    def test_overwrite_key_replaces_existing(self):
        """Registering a different key with overwrite=True should succeed."""
        different_key = ec.generate_private_key(ec.SECP256R1()).public_key().public_bytes(
            serialization.Encoding.PEM,
            serialization.PublicFormat.SubjectPublicKeyInfo,
        ).decode("ascii")
        self.service.register_public_key("1CE24IC002", different_key, overwrite=True)
        updated = self.store.get_user("1CE24IC002")
        self.assertEqual(updated.public_key, different_key)

    def test_idempotent_same_key_registration(self):
        """Registering the same key (without overwrite) should succeed idempotently."""
        self.service.register_public_key("1CE24IC002", self.public_key_pem)
        user = self.store.get_user("1CE24IC002")
        self.assertEqual(user.public_key, self.public_key_pem)

    # --- Session & Demo Nonce Tests ---

    def test_creates_registered_session_with_6_char_nonce(self):
        self.payload["nonce"] = "cat123"
        session = self.start()
        self.assertEqual(session.session_id, self.session_id)
        self.assertEqual(session.nonce, "cat123")
        self.assertEqual(len(session.nonce), 6)
        self.assertEqual(session.class_id, "CS-101")
        self.assertIn(self.session_id, self.store.sessions)

    def test_creates_registered_session_with_10_char_nonce(self):
        session = self.start()
        self.assertEqual(session.session_id, self.session_id)
        self.assertEqual(session.nonce, "A1B2C3D4E5")
        self.assertEqual(len(session.nonce), 10)
        self.assertEqual(session.class_id, "CS-101")
        self.assertIn(self.session_id, self.store.sessions)

    def test_duplicate_session_id_is_rejected(self):
        self.start()
        with self.assertRaises(DuplicateSession):
            self.start()

    def test_rejects_expiry_outside_allowed_range(self):
        self.payload["expires_at_ms"] = self.now_ms + 4000_000
        with self.assertRaises(InvalidSession):
            self.start()

    # --- Attendance Verification Tests ---

    def test_valid_p256_signature_is_recorded(self):
        self.start()
        record = self.verify(self.signed_request())
        self.assertEqual(record.user_id, "1CE24IC002")
        self.assertEqual(record.verification_status, "verified")
        self.assertIn((self.session_id, "1CE24IC002"), self.store.records)

    def test_tampered_nonce_is_rejected(self):
        self.start()
        request = self.signed_request(nonce="TAMPERED10")
        with self.assertRaises(InvalidChallenge):
            self.verify(request)

    def test_invalid_signature_is_rejected(self):
        self.start()
        request = self.signed_request()
        request["signature_b64"] = base64.b64encode(b"invalid_der_signature_bytes").decode("ascii")
        with self.assertRaises(InvalidAttendanceSignature):
            self.verify(request)

    def test_duplicate_attendance_is_rejected(self):
        self.start()
        request = self.signed_request()
        self.verify(request)
        with self.assertRaises(DuplicateAttendance):
            self.verify(request)

    def test_expired_session_is_rejected(self):
        session = self.start()
        expired = AttendanceSession(
            session.session_id,
            session.nonce,
            session.class_id,
            session.title,
            session.created_at,
            self.now - timedelta(seconds=1),
        )
        self.store.sessions[self.session_id] = expired
        with self.assertRaises(SessionExpired):
            self.verify(self.signed_request(), now=self.now)

    def test_unregistered_key_rejected(self):
        self.start()
        request = self.signed_request(user_id="WRK001")
        with self.assertRaises(UserKeyNotFound):
            self.verify(request)


if __name__ == "__main__":
    unittest.main()
