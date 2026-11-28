# Acoustic attendance mini-project

## Project layout

```text
attendance/
  start_attendance.py          # Teacher-side test trigger and WAV creation
  transmitter.py               # Existing BFSK packet and WAV encoder
  backend/
    .env                       # Local project ID and shared test key; git-ignored
    app/main.py                # FastAPI routes and Firestore adapter
    app/session_service.py     # Session checks and ECDSA verification rules
    tests/                     # Local service tests (no Firebase required)
  firestore.rules              # Denies direct client reads and writes
  AcousticReceiver/            # Existing Android acoustic receiver, unchanged
```

## Simple architecture

For a session, run the Python teacher script. It generates a UUID, a 32-byte random nonce, and an expiry time. It registers those values with FastAPI using the local prototype teacher key. FastAPI validates the request and stores the session in Firestore. Only after the backend confirms registration does the script pass the returned values to the existing `transmitter.py` code to create a WAV. Playback is manual.

The backend provides three routes:

- `POST /attendance/start` — register a teacher-generated session.
- `GET /attendance/session/{session_id}` — retrieve session status/details (teacher key required).
- `POST /attendance/verify` — check the stored challenge, expiry, student's registered P-256 public key, signature, and duplicate attendance.

## Firestore collections

```text
attendance_sessions/{session_id}
  session_id, nonce, class_id, created_at, expires_at, status

students/{student_id}
  student_id, public_key     # PEM encoded P-256 public key

attendance_records/{session_id}_{student_id}
  student_id, session_id, timestamp, verification_status
```

Never store a student's private key in Firestore. Seed a test student's public key in `students/{student_id}` to exercise verification. No public-key registration API is included yet; Android key registration is a later stage.

## Signature format for the later Android integration

The client signs these exact UTF-8 bytes, including the final newline:

```text
attendance-v1\n{student_id}\n{session_id}\n{nonce}\n{expires_at_ms}\n
```

Use ECDSA P-256 with SHA-256 once, and send the resulting ASN.1 DER signature as standard Base64. Python's `cryptography` verification uses `ECDSA(SHA256)` over the original message bytes; Android `SHA256withECDSA` uses the same message and DER signature format. Do not manually hash the message first. SHA-256 is a hash, not encryption.

This protocol validates a signed challenge, but acoustic reception alone does not prevent relay attacks.

## Firebase and local credentials

The project ID is `miniproject-588ba` and is set in `backend/.env`. `TEACHER_API_KEY` is a random local prototype key in that same ignored file. The shared key is a lightweight test gate only; production requires stronger teacher authentication and key management.

The backend uses one Firebase Admin SDK initialization and Application Default Credentials. Configure ADC on the machine running FastAPI with access to this Firebase project. For example, set `GOOGLE_APPLICATION_CREDENTIALS` to a locally stored service-account JSON file, or use an ADC credential supported by your environment. Never commit or share a service-account key. The Android app does not need Firebase configuration for this stage.

The Firestore rules deny all direct client access. Server-side Firebase Admin calls use project credentials and bypass Firestore client rules.

## Run the backend

In PowerShell:

```powershell
cd C:\Users\HP\Documents\Codex\attendance\backend
python -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r requirements.txt
$env:GOOGLE_APPLICATION_CREDENTIALS = 'C:\path\to\your-local-service-account.json'
uvicorn app.main:app --reload
```

Keep the credential file outside the project folder. If ADC is already configured, omit the environment variable. The backend reads `FIREBASE_PROJECT_ID`, `TEACHER_API_KEY`, and `SESSION_TTL_SECONDS` from `backend/.env`.

## Run the teacher trigger

In a second PowerShell window:

```powershell
cd C:\Users\HP\Documents\Codex\attendance
python start_attendance.py class_a --out attendance_challenge.wav --ttl-seconds 120
```

The script reads the shared key from `backend/.env`, registers the session, then writes a WAV file containing compact JSON with session ID, nonce, and expiry. The current acoustic packet limit is 256 UTF-8 bytes. This script does not play the WAV.

To create a standalone sample without starting a Firebase session:

```powershell
python transmitter.py "HELLO" --out hello.wav
```

## Tests and limits

Run local backend tests without connecting to Firebase:

```powershell
cd C:\Users\HP\Documents\Codex\attendance\backend
python -m unittest discover -s tests -v
```

These tests use an in-memory store. They cover session registration, duplicate IDs, expiry, P-256 signature validation, challenge tampering, and duplicate attendance. They do not prove a live Firestore write. A live test requires ADC and the Firestore database. No Firebase Emulator is configured.

The current Android receiver decodes and displays the acoustic text payload. It has not been modified to parse the JSON challenge, create a Keystore key, sign the canonical message, or call `/attendance/verify`; those are later integration tasks.
