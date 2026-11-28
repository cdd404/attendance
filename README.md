# 🎓 Acoustic Attendance System

An **ultrasonic acoustic attendance system** for students, employees, and factory workers. The teacher's device transmits a cryptographically signed acoustic signal (BFSK at 18.5–19.2 kHz); Android devices in the room decode it and submit verified attendance to a FastAPI + Firebase backend.

---

## Architecture

```
┌──────────────────────┐        BFSK Ultrasonic        ┌─────────────────────┐
│  Python Transmitter  │  ──────────────────────────►  │  Android Receiver   │
│  (Teacher's laptop)  │   18,500 Hz / 19,200 Hz        │  (Student's phone)  │
│  transmitter.py      │   40 ms / bit  •  48 kHz SR    │  AcousticReceiver/  │
└──────────────────────┘                               └────────┬────────────┘
                                                                │  ECDSA signed
                                                                │  attendance POST
                                                       ┌────────▼────────────┐
                                                       │  FastAPI Backend    │
                                                       │  backend/app/       │
                                                       └────────┬────────────┘
                                                                │
                                                       ┌────────▼────────────┐
                                                       │  Firebase Firestore │
                                                       │  + Firebase Auth    │
                                                       └─────────────────────┘
```

---

## Features

- **Multi-role users** – Students (`1CE24IC002`), Employees (`EMP001`), Workers (`WRK001`)
- **Firebase Authentication** – Secure email + password login; sessions issued as JWT tokens
- **ECDSA P-256 key pairs** – Generated in Android Keystore; public key registered with backend
- **BFSK acoustic transmission** – 40 ms/bit at ultrasonic frequencies (inaudible to humans)
- **Nonce-based challenge-response** – 6-character alphanumeric nonces prevent replay attacks
- **CRC-16 error detection** – Packet integrity verified before attendance submission
- **Demo session creation** – Instantly create an active session for demonstrations

---

## Project Structure

```
attendance/
├── transmitter.py          # BFSK audio transmitter (run on teacher's PC)
├── start_attendance.py     # Helper: start transmitting a session's WAV file
├── create_demo_session.py  # Helper: create a demo session in Firestore
├── backend/
│   ├── app/
│   │   ├── main.py         # FastAPI application entrypoint
│   │   ├── session_service.py
│   │   └── __init__.py
│   ├── tests/
│   │   ├── test_session_service.py
│   │   └── test_transmitter_challenge.py
│   ├── requirements.txt
│   └── .env.example        # ← copy to .env and fill in secrets
└── AcousticReceiver/       # Android Studio project (Kotlin)
    ├── app/src/main/
    │   ├── java/com/acoustic/receiver/
    │   └── res/
    └── app/src/test/
```

---

## Setup

### Prerequisites

| Tool | Version |
|------|---------|
| Python | 3.11+ |
| Android Studio | Hedgehog+ |
| Java | 21 (OpenJDK) |
| Firebase project | Firestore + Auth enabled |

---

### 1. Firebase Setup

1. Create a Firebase project at [console.firebase.google.com](https://console.firebase.google.com).
2. Enable **Authentication** (Email/Password provider).
3. Enable **Firestore Database**.
4. Download the **service account JSON** key and save it somewhere safe (do **not** commit it).
5. Copy `AcousticReceiver/app/google-services.json` from the Firebase console → Project Settings → Your Apps → Android.

---

### 2. Backend Setup

```bash
cd backend
python -m venv .venv
# Windows:
.venv\Scripts\activate
# Linux/macOS:
source .venv/bin/activate

pip install -r requirements.txt

# Configure environment
cp .env.example .env
# Edit .env and fill in:
#   FIREBASE_PROJECT_ID, GOOGLE_APPLICATION_CREDENTIALS,
#   TEACHER_API_KEY, JWT_SECRET_KEY

# Run the backend
uvicorn app.main:app --reload --host 0.0.0.0 --port 8000
```

---

### 3. Android Setup

1. Open `AcousticReceiver/` in Android Studio.
2. Place your `google-services.json` in `AcousticReceiver/app/`.
3. Edit `gradle.properties` → update `org.gradle.java.home` to your local JDK 21 path if needed.
4. Build and run on a physical device (microphone required).

> **Note:** The receiver uses the microphone to listen for ultrasonic BFSK signals. Use a physical device; emulators do not have microphone access.

---

### 4. Demo Session Workflow

```bash
# 1. Create a demo attendance session (saves to Firestore)
cd backend
python ../create_demo_session.py

# 2. Transmit the session nonce acoustically
python ../start_attendance.py

# 3. On the student's Android device:
#    - Log in → Dashboard shows the active session
#    - Tap the session → Acoustic Nonce Reception screen opens
#    - Hold the phone near the laptop speaker
#    - The app decodes the nonce, signs it with ECDSA, submits attendance
```

---

### 5. Demo Accounts

| Role | ID | Email |
|------|----|-------|
| Student | 1CE24IC002 | rahul@example.com |
| Employee | EMP001 | emp001@example.com |
| Worker | WRK001 | wrk001@example.com |

> Passwords are stored hashed in Firebase Authentication. Never stored in plaintext.

---

## Acoustic Protocol

| Parameter | Value |
|-----------|-------|
| Frequency (bit 0) | 18,500 Hz |
| Frequency (bit 1) | 19,200 Hz |
| Bit duration | 40 ms |
| Sample rate | 48,000 Hz |
| Nonce length | 6 characters (lowercase alphanumeric) |
| Error detection | CRC-16 |
| Preamble | Fixed sync pattern |

---

## Running Tests

```bash
cd backend
.venv\Scripts\activate   # or source .venv/bin/activate
pytest tests/ -v
```

Android unit tests:
```
# In Android Studio: Run → Run All Tests
# Or via Gradle:
cd AcousticReceiver
./gradlew test
```

---

## Security Notes

- Private keys never leave the Android Keystore hardware enclave.
- Each attendance session uses a unique random nonce — replay attacks are impossible.
- The backend verifies the ECDSA signature against the registered public key before recording attendance.
- `TEACHER_API_KEY` controls access to session-creation endpoints — rotate it regularly.
- Service account JSON files must **never** be committed to version control.

---

## License

MIT License — see [LICENSE](LICENSE) for details.
