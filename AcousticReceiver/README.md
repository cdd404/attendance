# Acoustic Data Receiver — Native Android Application

Native Android implementation of an acoustic data receiver that decodes high-frequency acoustic signals transmitted by a laptop. This serves as the receiver component of an experimental acoustic attendance system.

---

## 1. System Architecture

The application uses **MVVM (Model-View-ViewModel)** architecture and clean separation between audio acquisition, digital signal processing (DSP), protocol decoding, and presentation:

```
[ Android Microphone ]
         │
         ▼
[ AudioRecorder (48 kHz PCM 16-bit Mono) ]
         │
         ├──────────────────────────┐
         ▼                          ▼
 [ FFTAnalyzer (2048 DIT) ]   [ BitSynchronizer ]
         │                          │
         ▼                          ▼
  [ SpectrumView ]           [ GoertzelDetector ] (18.5 kHz & 19.2 kHz)
  (Live Frequency UI)               │
                                    ▼
                             [ PacketDecoder ]
                             - Preamble ("1010101010101010")
                             - Sync Word ("11010011")
                             - Header (4 bytes)
                             - Payload (UTF-8)
                             - CRC-16-CCITT (0x1021)
                                    │
                                    ▼
                         [ ReceiverViewModel ]
                                    │
                                    ▼
                              [ Android UI ]
                              - DashboardFragment
                              - SpectrumFragment
                              - DecodeFragment
                              - DiagnosticsFragment
```

---

## 2. Acoustic Protocol Specification

The receiver conforms strictly to the BFSK transmission specification:

| Parameter | Specification | Description |
| :--- | :--- | :--- |
| **Modulation** | Binary FSK (2-FSK) | Single tone per bit period |
| **Binary 0 Frequency** | `18,500 Hz` | Configurable in `AudioConfig.kt` |
| **Binary 1 Frequency** | `19,200 Hz` | Configurable in `AudioConfig.kt` |
| **Sampling Rate** | `48,000 Hz` | Checked and negotiated dynamically |
| **Bit Duration** | `8 ms` | 384 samples per bit at 48 kHz |
| **Preamble** | `1010101010101010` | 16-bit alternating pattern |
| **Sync Word** | `11010011` (0xD3) | 8-bit frame delimiter |
| **Header** | 4 Bytes (32 bits) | Byte 0: Version (`1`), Byte 1: Type, Bytes 2-3: Payload length (big-endian) |
| **Payload** | $N$ Bytes | UTF-8 encoded text message (e.g. "HELLO", "ATTENDANCE_PRESENT") |
| **Checksum** | 2 Bytes (16 bits) | CRC-16-CCITT (`poly=0x1021`, `init=0xFFFF`, `finalXor=0x0000`, big-endian) |
| **Bit Ordering** | MSB First | Most significant bit transmitted first |

Attendance type `2` uses a compact 56-byte payload: UUID (16 bytes), the URL-safe Base64 nonce decoded to 32 bytes, and expiry milliseconds as an unsigned 64-bit big-endian integer. After CRC validation, the decoder reconstructs the JSON keys `session_id`, `nonce`, and `expires_at_ms`. Type `1` text packets remain UTF-8.

At the 8 ms setting, the teacher script sends two identical attendance frames with a 120 ms gap. Start the Android receiver first, wait for its `LISTENING` status, and then play the WAV. The microphone stream remains active until stopped; after a valid attendance packet, further audio processing is paused until listening is stopped and started again.

---

## 3. Directory and Project Structure

```
C:\Users\HP\Documents\Codex\attendance\AcousticReceiver\
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── local.properties
├── README.md
└── app\
    ├── build.gradle.kts
    └── src\
        ├── main\
        │   ├── AndroidManifest.xml
        │   ├── java\com\acoustic\receiver\
        │   │   ├── MainActivity.kt
        │   │   ├── audio\
        │   │   │   ├── AudioConfig.kt
        │   │   │   └── AudioRecorder.kt
        │   │   ├── dsp\
        │   │   │   ├── FFTAnalyzer.kt
        │   │   │   ├── GoertzelDetector.kt
        │   │   │   └── BitSynchronizer.kt
        │   │   ├── decoder\
        │   │   │   ├── ProtocolConfig.kt
        │   │   │   ├── CRC16.kt
        │   │   │   └── PacketDecoder.kt
        │   │   ├── viewmodel\
        │   │   │   └── ReceiverViewModel.kt
        │   │   └── ui\
        │   │       ├── SpectrumView.kt
        │   │       ├── DashboardFragment.kt
        │   │       ├── SpectrumFragment.kt
        │   │       ├── DecodeFragment.kt
        │   │       └── DiagnosticsFragment.kt
        │   └── res\
        │       ├── layout\
        │       │   ├── activity_main.xml
        │       │   ├── fragment_dashboard.xml
        │       │   ├── fragment_spectrum.xml
        │       │   ├── fragment_decode.xml
        │       │   └── fragment_diagnostics.xml
        │       ├── menu\bottom_nav_menu.xml
        │       ├── values\
        │       │   ├── strings.xml
        │       │   ├── colors.xml
        │       │   ├── themes.xml
        │       │   └── dimens.xml
        │       └── drawable\
        └── test\java\com\acoustic\receiver\
            ├── decoder\
            │   ├── CRC16Test.kt
            │   └── PacketDecoderTest.kt
            ├── dsp\
            │   ├── FFTAnalyzerTest.kt
            │   ├── GoertzelDetectorTest.kt
            │   └── BitSynchronizerTest.kt
            └── IntegrationTest.kt
```

---

## 4. Signal Processing Pipeline

### A. FFT Spectrum Analyzer (`FFTAnalyzer.kt`)
- In-place Cooley-Tukey Radix-2 Decimation-In-Time Fast Fourier Transform.
- Applies a Hanning window to reduce spectral leakage across bin boundaries.
- Provides magnitude spectrum rendering at $48\text{ kHz} / 2048 \approx 23.43\text{ Hz}$ resolution per bin.
- Highlights the $18,500\text{ Hz}$ and $19,200\text{ Hz}$ channels in the live UI.

### B. Goertzel Frequency Detector (`GoertzelDetector.kt`)
- Direct implementation of the Goertzel second-order IIR filter:
  $$\omega = \frac{2\pi f_{\text{target}}}{f_s},\quad \text{coeff} = 2\cos(\omega)$$
  $$s[n] = x[n] + \text{coeff}\cdot s[n-1] - s[n-2]$$
  $$\text{Power} = s[N-1]^2 + s[N-2]^2 - \text{coeff}\cdot s[N-1]\cdot s[N-2]$$
- Computes energy at both $18,500\text{ Hz}$ and $19,200\text{ Hz}$.
- Assesses noise floor using average absolute magnitude.
- Enforces confidence ratio threshold ($\text{Ratio} \ge 1.3$) to prevent ambient room noise from registering as valid bits.

### C. Bit Timing & Synchronizer (`BitSynchronizer.kt`)
- Maintains an internal circular buffer accumulating incoming PCM shorts.
- Operates a state machine:
  1. `SEARCHING`: Correlates bit decisions against the 16-bit preamble `1010101010101010`.
  2. `PREAMBLE_DETECTED`: Anticipates the 8-bit synchronization word `11010011`.
  3. `RECEIVING`: Forwards verified bits to `PacketDecoder`.

### D. Packet Decoder & CRC-16 (`PacketDecoder.kt` & `CRC16.kt`)
- Accumulates 32 header bits, extracts payload length $L$.
- Validates version ($= 1$) and length ($L \le 256$ bytes).
- Accumulates $L \times 8$ payload bits and 16 CRC bits.
- Verifies CRC-16-CCITT over `Header + Payload`.
- Decodes payload into UTF-8 text and delivers `DecodeResult.Success` only if CRC is 100% valid.

---

## 5. Setup & Running in Android Studio

### Prerequisites
- **Android Studio** (Hedgehog, Iguana, Jellyfish, or newer)
- **Android SDK** API 34 installed
- **JDK 17** (bundled with modern Android Studio)

### Opening the Project
1. Open Android Studio.
2. Select **File > Open** and select `C:\Users\HP\Documents\Codex\attendance\AcousticReceiver`.
3. Allow Gradle to sync. (The `local.properties` file is configured for `C:\Users\HP\AppData\Local\Android\Sdk`).
4. Connect an Android phone via USB (or start an emulator with audio input enabled).
5. Click **Run 'app'** (`Shift + F10`).

---

## 6. Testing on Physical Device (Samsung Galaxy M35 5G)

### Hardware & Acoustic Considerations
1. **Microphone High-Frequency Response**:
   - The Samsung Galaxy M35 5G microphone includes acoustic low-pass filtering.
   - $18.5\text{ kHz}$ and $19.2\text{ kHz}$ are near the upper threshold of standard MEMS smartphone microphones.
   - Position the phone 10–50 cm from the laptop speaker with line-of-sight.
   - Ensure the phone volume/gain is unobstructed (bottom microphone port not covered by hands or heavy cases).

2. **Step-by-Step Device Verification**:
   - Open the app and grant **Microphone Permission**.
   - Navigate to the **Diagnostics** tab.
   - Tap **Test 18,500 Hz Detection** and **Test 19,200 Hz Detection** to verify the DSP algorithms on synthesized signals.
   - Tap **Test Packet Reception** to verify that "HELLO" is decoded and CRC-validated in software.
   - Switch back to the **Dashboard** and tap **Start Listening**.
   - Play a test tone from the laptop transmitter or generator at $18,500\text{ Hz}$ or $19,200\text{ Hz}$.
   - Switch to the **Spectrum** tab: verify that the cyan marker (for $18,500\text{ Hz}$) or yellow marker (for $19,200\text{ Hz}$) displays a clear peak above ambient room noise.

---

## 7. Python Transmitter Integration

The Python laptop transmitter transmits BFSK audio:
- **0**: $18,500\text{ Hz}$ sinusoid for $8\text{ ms}$
- **1**: $19,200\text{ Hz}$ sinusoid for $8\text{ ms}$
- **Sample rate**: $48,000\text{ Hz}$
- **Packet Structure**:
  ```python
  PREAMBLE  = "1010101010101010"
  SYNC_WORD = "11010011"
  header    = bytes([1, 1, (len(payload) >> 8) & 0xFF, len(payload) & 0xFF])
  crc       = crc16_ccitt(header + payload)
  packet    = header + payload + crc.to_bytes(2, 'big')
  ```

---

## 8. Running Automated Unit Tests

Run from terminal or Android Studio:
```powershell
cd C:\Users\HP\Documents\Codex\attendance\AcousticReceiver
.\gradlew test
```

Unit test suite covers:
- `CRC16Test`: Vector testing, corruption detection, empty and single-byte edge cases.
- `GoertzelDetectorTest`: Frequency selectivity, noise rejection, threshold verification.
- `FFTAnalyzerTest`: Window size, bin-to-frequency resolution, peak detection.
- `BitSynchronizerTest`: Preamble acquisition, sync word alignment, state transitions.
- `PacketDecoderTest`: Decoding "HELLO", "ATTENDANCE_PRESENT", CRC mismatch rejection, invalid header handling.
- `IntegrationTest`: End-to-end synthesis and decoding of complete audio transmissions.
