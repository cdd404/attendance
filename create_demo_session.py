"""Standalone Demo Session Generator for Acoustic Attendance System.

Generates a random active attendance session (30-minute duration, 10-character nonce)
without rigid timetables. Saves the session into Firestore and synthesizes
attendance_challenge.wav ready for transmission to the Android receiver.
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import secrets
import string
import sys
import time
import uuid
import wave
from datetime import datetime, timezone
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

from dotenv import load_dotenv

# Ensure local imports find transmitter.py
ROOT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT_DIR))

from transmitter import TYPE_ATTENDANCE, generate_audio_signal, save_to_wav

load_dotenv(ROOT_DIR / "backend" / ".env")


def generate_6char_nonce() -> str:
    """Generate a simple 6-character lowercase alphanumeric nonce (e.g. cat123, 233fat)."""
    alphabet = string.ascii_lowercase + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(6))


def create_demo_session_via_backend(
    api_url: str,
    teacher_key: str,
    class_id: str = "CS-101",
    title: str = "Algorithms & Networks (Demo Session)",
    ttl_seconds: int = 1800,
) -> dict:
    url = f"{api_url.rstrip('/')}/attendance/demo-session"
    payload = {
        "class_id": class_id,
        "title": title,
        "ttl_seconds": ttl_seconds,
    }
    headers = {
        "Content-Type": "application/json",
    }
    if teacher_key:
        headers["X-Teacher-Key"] = teacher_key

    req = Request(url, data=json.dumps(payload).encode("utf-8"), headers=headers, method="POST")
    with urlopen(req, timeout=10) as resp:
        return json.loads(resp.read().decode("utf-8"))


def create_demo_session_via_firestore_direct(
    cred_file: str,
    project_id: str,
    class_id: str = "CS-101",
    title: str = "Algorithms & Networks (Demo Session)",
    ttl_seconds: int = 1800,
) -> dict:
    import firebase_admin
    from firebase_admin import credentials, firestore

    if not firebase_admin._apps:
        if cred_file and os.path.exists(cred_file):
            cred = credentials.Certificate(cred_file)
            firebase_admin.initialize_app(cred, {"projectId": project_id})
        else:
            firebase_admin.initialize_app(options={"projectId": project_id})

    db = firestore.client()
    session_id = str(uuid.uuid4())
    nonce = generate_6char_nonce()
    now = datetime.now(timezone.utc)
    expires = datetime.fromtimestamp(now.timestamp() + ttl_seconds, timezone.utc)
    now_ms = int(now.timestamp() * 1000)
    expires_ms = int(expires.timestamp() * 1000)

    doc_ref = db.collection("attendance_sessions").document(session_id)
    doc_ref.set({
        "session_id": session_id,
        "nonce": nonce,
        "class_id": class_id,
        "title": title,
        "created_at": now,
        "expires_at": expires,
        "status": "active",
    })

    return {
        "session_id": session_id,
        "nonce": nonce,
        "class_id": class_id,
        "title": title,
        "created_at_ms": now_ms,
        "expires_at_ms": expires_ms,
        "ttl_seconds": ttl_seconds,
    }


def main():
    parser = argparse.ArgumentParser(
        description="Create a random demo attendance session in Firestore and generate its acoustic challenge WAV"
    )
    parser.add_argument(
        "--class-id",
        default="CS-101",
        help="Class ID to associate session with (default: CS-101)",
    )
    parser.add_argument(
        "--title",
        default="Algorithms & Networks (Demo Session)",
        help="Display title for the session",
    )
    parser.add_argument(
        "--ttl-seconds",
        type=int,
        default=1800,
        help="Session duration in seconds (default: 1800 / 30 mins)",
    )
    parser.add_argument(
        "--out",
        default=str(ROOT_DIR / "attendance_challenge.wav"),
        help="Output WAV path (default: attendance_challenge.wav)",
    )
    parser.add_argument(
        "--api-url",
        default=os.getenv("ATTENDANCE_API_URL", "http://127.0.0.1:8000"),
        help="FastAPI backend base URL (e.g. http://127.0.0.1:8000 or https://your-service.onrender.com)",
    )
    parser.add_argument(
        "--repeat",
        type=int,
        default=3,
        help="Acoustic packet repetition count (default: 3)",
    )
    parser.add_argument(
        "--direct",
        action="store_true",
        help="Write directly to Firestore SDK bypassing FastAPI backend",
    )
    args = parser.parse_args()

    api_url = args.api_url.rstrip("/")
    teacher_key = os.getenv("TEACHER_API_KEY", "")
    project_id = os.getenv("FIREBASE_PROJECT_ID", "miniproject-588ba")
    cred_file = os.getenv("GOOGLE_APPLICATION_CREDENTIALS")
    if not cred_file or not os.path.exists(cred_file):
        for candidate in [
            "/etc/secrets/firebase-service-account.json",
            str(ROOT_DIR / "miniproject-588ba-firebase-adminsdk-fbsvc-da9cb354f6.json"),
        ]:
            if os.path.exists(candidate):
                cred_file = candidate
                break

    session_info = None

    if not args.direct:
        try:
            print(f"[1/3] Registering session via FastAPI backend ({api_url})...")
            session_info = create_demo_session_via_backend(
                api_url,
                teacher_key,
                class_id=args.class_id,
                title=args.title,
                ttl_seconds=args.ttl_seconds,
            )
            print("      Session registered via FastAPI backend successfully!")
        except Exception as err:
            print(f"      Backend registration failed: {err}")
            print(f"      Falling back to direct Firestore Admin SDK...")

    if not session_info:
        print(f"[1/3] Registering session directly in Firestore (Project: {project_id})...")
        session_info = create_demo_session_via_firestore_direct(
            cred_file,
            project_id,
            class_id=args.class_id,
            title=args.title,
            ttl_seconds=args.ttl_seconds,
        )
        print("      Session registered in Firestore successfully!")

    nonce = session_info["nonce"]
    session_id = session_info["session_id"]
    expires_at_ms = session_info["expires_at_ms"]
    expires_dt = datetime.fromtimestamp(expires_at_ms / 1000, timezone.utc)

    # 2. Synthesize acoustic challenge WAV
    print(f"\n[2/3] Synthesizing acoustic challenge audio...")
    print(f"      Acoustic Nonce : {nonce} (6 characters)")
    print(f"      Modulation     : BFSK (0: 18.5 kHz, 1: 19.2 kHz)")
    print(f"      Sample Rate    : 48,000 Hz, Bit duration: 40.0 ms")

    wav_data = generate_audio_signal(
        nonce,
        TYPE_ATTENDANCE,
        lead_in_silence_ms=300.0,
        lead_out_silence_ms=200.0,
        bit_duration_ms=40.0,
        repeat_count=args.repeat,
        inter_packet_gap_ms=200.0,
    )
    save_to_wav(args.out, wav_data)

    with wave.open(args.out, "rb") as wf:
        wav_duration = wf.getnframes() / wf.getframerate()

    print(f"      Audio saved to : {args.out} ({wav_duration:.2f} seconds)")

    # 3. Output presentation summary
    print("\n" + "=" * 65)
    print("DEMO ATTENDANCE SESSION READY FOR PRESENTATION")
    print("=" * 65)
    print(f" Session ID    : {session_id}")
    print(f" Class ID      : {args.class_id}")
    print(f" Title         : {args.title}")
    print(f" Nonce         : {nonce}")
    print(f" Status        : ACTIVE")
    print(f" Valid Until   : {expires_dt.strftime('%Y-%m-%d %H:%M:%S UTC')} ({args.ttl_seconds // 60} mins)")
    print(f" Challenge WAV : {args.out}")
    print("=" * 65)
    print("Next steps on Android device:")
    print("1. Log in with user 1CE24IC002 / student@acoustic.edu / Student@123")
    print("2. Pull down to refresh or tap 'Refresh' on Today's Academic Periods")
    print("3. Tap 'Mark Attendance' on the active session")
    print("4. Complete Biometric prompt and place phone near speaker")
    print(f"5. Play {os.path.basename(args.out)} to transmit the acoustic challenge!")
    print("=" * 65 + "\n")


if __name__ == "__main__":
    main()
