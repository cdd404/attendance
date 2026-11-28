"""End-to-end API tests for health check, session handling, and authentication."""

import os
import unittest
from fastapi.testclient import TestClient

# Ensure test uses in-memory or mock env
os.environ["JWT_SECRET_KEY"] = "test-jwt-secret-key-12345"
os.environ["TEACHER_API_KEY"] = "test-teacher-key-abcdef"

from app.main import app, get_service


class ApiEndpointsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.client = TestClient(app)

    def test_health_check_endpoint(self):
        """Verify /health returns HTTP 200 with healthy status and no sensitive data."""
        response = self.client.get("/health")
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertEqual(data.get("status"), "healthy")
        self.assertEqual(data.get("service"), "Acoustic Attendance API")
        self.assertIn("version", data)
        # Verify no credentials or private data are leaked
        self.assertNotIn("key", data)
        self.assertNotIn("secret", data)
        self.assertNotIn("token", data)
        self.assertNotIn("password", data)

    def test_demo_session_creation(self):
        """Verify demo session endpoint creates a 6-character nonce session."""
        response = self.client.post(
            "/attendance/demo-session",
            json={"class_id": "CS-101", "title": "Test Demo", "ttl_seconds": 1800},
            headers={"X-Teacher-Key": "test-teacher-key-abcdef"},
        )
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertIn("session_id", data)
        self.assertEqual(len(data["nonce"]), 6)
        self.assertEqual(data["class_id"], "CS-101")
        self.assertEqual(data["status"], "active")

    def test_unauthorized_teacher_key(self):
        """Verify endpoints requiring teacher key reject bad keys."""
        response = self.client.post(
            "/attendance/start",
            json={
                "session_id": "00000000-0000-0000-0000-000000000001",
                "nonce": "test01",
                "class_id": "CS-101",
                "title": "Unauthorized Test",
                "created_at_ms": 1000,
                "expires_at_ms": 2000,
            },
            headers={"X-Teacher-Key": "wrong-key"},
        )
        self.assertEqual(response.status_code, 401)


if __name__ == "__main__":
    unittest.main()
