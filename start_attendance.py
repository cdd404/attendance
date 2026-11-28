"""Create a teacher-triggered attendance challenge with a 10-char nonce, register it, and write its acoustic WAV."""

from __future__ import annotations

import argparse
import json
import os
import secrets
import string
import time
import uuid
import wave
from datetime import datetime, timezone
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

from dotenv import load_dotenv


from transmitter import TYPE_ATTENDANCE, generate_audio_signal, save_to_wav

load_dotenv(Path(__file__).parent / "backend" / ".env")


def generate_6char_nonce() -> str:
    """Generate a simple 6-character lowercase alphanumeric nonce."""
    alphabet = string.ascii_lowercase + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(6))


def create_session_payload(class_id: str, ttl_seconds: int = 1800, title: str = "") -> dict:
    """Generate the attendance challenge on the controller/teacher side before registering it."""
    if not 15 <= ttl_seconds <= 3600:
        raise ValueError("--ttl-seconds must be between 15 and 3600")
    now_ms = int(time.time() * 1000)
    nonce = generate_6char_nonce()
    session_title = title.strip() or f"Session {class_id}"
    return {
        "session_id": str(uuid.uuid4()),
        "nonce": nonce,
        "class_id": class_id,
        "title": session_title,
        "created_at_ms": now_ms,
        "expires_at_ms": now_ms + ttl_seconds * 1000,
    }


def register_session(api_url: str, teacher_key: str, session: dict) -> dict:
    request = Request(
        f"{api_url.rstrip('/')}/attendance/start",
        data=json.dumps(session).encode("utf-8"),
        headers={
            "X-Teacher-Key": teacher_key,
            "Content-Type": "application/json",
        },
        method="POST",
    )
    try:
        with urlopen(request, timeout=15) as response:
            registered = json.loads(response.read())
    except HTTPError as exc:
        detail = exc.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"Backend rejected the session ({exc.code}): {detail}") from exc
    except (URLError, TimeoutError) as exc:
        raise RuntimeError(f"Could not reach the backend: {exc}") from exc

    # Do not create audio unless the backend confirms this exact challenge.
    if registered.get("session_id") != session["session_id"]:
        raise RuntimeError("Backend returned a different session ID")
    if registered.get("nonce") != session["nonce"]:
        raise RuntimeError("Backend returned a different nonce")
    if registered.get("expires_at_ms") != session["expires_at_ms"]:
        raise RuntimeError("Backend returned a different session expiry")
    return registered


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Register an attendance challenge and create its acoustic WAV with a 10-character nonce"
    )
    parser.add_argument("class_id", nargs="?", default="CS-101", help="Class or shift identifier (e.g. CS-101, Engineering; default: CS-101)")
    parser.add_argument("--demo", action="store_true", help="Quick demo session with 30-min duration and demo title")
    parser.add_argument("--title", default="", help="Session display title (e.g. 'Period 1: Algorithms' or 'Morning Shift')")
    parser.add_argument("--out", default="attendance_challenge.wav", help="Output WAV filename")
    parser.add_argument(
        "--ttl-seconds",
        type=int,
        default=int(os.getenv("SESSION_TTL_SECONDS", "1800")),
        help="Challenge lifetime in seconds (15–3600; default: 1800)",
    )
    parser.add_argument(
        "--api-url",
        default=os.getenv("ATTENDANCE_API_URL", "http://127.0.0.1:8000"),
        help="FastAPI backend base URL (e.g. http://127.0.0.1:8000 or https://your-service.onrender.com)",
    )
    parser.add_argument(
        "--repeat",
        type=int,
        default=2,
        help="Number of packet repetitions (default: 2)",
    )
    args = parser.parse_args()

    if args.demo and not args.title:
        args.title = "Algorithms & Networks (Demo Session)"

    api_url = args.api_url.rstrip("/")
    teacher_key = os.getenv("TEACHER_API_KEY", "")
    if not teacher_key:
        parser.error("TEACHER_API_KEY is missing; set it in environment or backend/.env")

    try:
        session = create_session_payload(args.class_id, args.ttl_seconds, args.title)
        registered = register_session(api_url, teacher_key, session)

        # Transmit the 6-character demo nonce over the acoustic channel
        nonce = registered["nonce"]
        print(f"Generated 6-character nonce: '{nonce}'")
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
    except (ValueError, RuntimeError) as exc:
        parser.error(str(exc))

    expires = datetime.fromtimestamp(session["expires_at_ms"] / 1000, timezone.utc)
    with wave.open(args.out, "rb") as wav_file:
        duration = wav_file.getnframes() / wav_file.getframerate()
    print(f"Session registered: {session['session_id']}")
    print(f"Class/Shift: {session['class_id']} - {session['title']}")
    print(f"Nonce (6-char): {session['nonce']}")
    print(f"Expires at: {expires.isoformat()}")
    print(f"Challenge WAV created: {args.out} ({duration:.2f} seconds, {args.repeat} identical copies)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
