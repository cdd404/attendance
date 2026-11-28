"""
Acoustic Data Transmitter (Laptop Component)
Modulates digital text into high-frequency acoustic signals using Binary Frequency Shift Keying (BFSK).

Initial Acoustic Configuration:
- Binary 0: 18,500 Hz
- Binary 1: 19,200 Hz
- Sample rate: 48,000 Hz
- Bit duration: 8 ms (attendance uses two repetitions)
- Preamble: 1010101010101010
- Sync word: 11010011
- Header: Version(1), Type(1), Length(2 bytes big-endian)
- Payload: UTF-8 text
- CRC: CRC-16-CCITT (poly 0x1021, init 0xFFFF, no final XOR, big-endian)
"""

import math
import struct
import wave
import argparse
import base64
import uuid

PREAMBLE = "1010101010101010"
SYNC_WORD = "11010011"
PROTOCOL_VERSION = 1
TYPE_TEXT = 1
TYPE_ATTENDANCE = 2

FREQ_0 = 18500.0  # Binary 0 (Hz)
FREQ_1 = 19200.0  # Binary 1 (Hz)
SAMPLE_RATE = 48000
BIT_DURATION_MS = 40.0
SAMPLES_PER_BIT = int(SAMPLE_RATE * BIT_DURATION_MS / 1000.0)
ATTENDANCE_PAYLOAD_BYTES = 56


def compute_crc16_ccitt(data: bytes, poly=0x1021, init=0xFFFF) -> int:
    """Computes CRC-16-CCITT matching the Android receiver."""
    crc = init
    for byte in data:
        crc ^= (byte << 8)
        for _ in range(8):
            if crc & 0x8000:
                crc = ((crc << 1) ^ poly) & 0xFFFF
            else:
                crc = (crc << 1) & 0xFFFF
    return crc


def encode_attendance_payload(session: dict) -> bytes:
    """Encode UUID (16), URL-safe base64 nonce (32), and expiry (uint64 BE)."""
    try:
        session_id = uuid.UUID(session["session_id"])
        nonce_text = session["nonce"]
        nonce_bytes = base64.urlsafe_b64decode(nonce_text + "=" * (-len(nonce_text) % 4))
        expires_at_ms = session["expires_at_ms"]
    except (KeyError, TypeError, ValueError) as exc:
        raise ValueError("Attendance session needs session_id, nonce, and expires_at_ms") from exc

    if len(nonce_bytes) != 32 or base64.urlsafe_b64encode(nonce_bytes).decode("ascii").rstrip("=") != nonce_text:
        raise ValueError("Attendance nonce must encode exactly 32 bytes using URL-safe Base64")
    if not isinstance(expires_at_ms, int) or not 0 <= expires_at_ms < 2**64:
        raise ValueError("expires_at_ms must fit an unsigned 64-bit integer")

    payload = session_id.bytes + nonce_bytes + struct.pack(">Q", expires_at_ms)
    if len(payload) != ATTENDANCE_PAYLOAD_BYTES:
        raise AssertionError("Attendance payload must be exactly 56 bytes")
    return payload


def build_packet(message: str | dict, msg_type: int = TYPE_TEXT) -> bytes:
    """Encode header + payload + CRC; attendance dictionaries use the compact form."""
    if msg_type == TYPE_ATTENDANCE and isinstance(message, dict):
        payload_bytes = encode_attendance_payload(message)
    elif isinstance(message, str):
        payload_bytes = message.encode("utf-8")
    else:
        raise TypeError("message must be text, or a session dictionary for attendance packets")
    length = len(payload_bytes)
    if length > 256:
        raise ValueError(f"Payload too large: {length} > 256 bytes")

    # Header: Version (1) + Type (1) + Payload Length (2)
    header = struct.pack(">BBH", PROTOCOL_VERSION, msg_type, length)
    header_and_payload = header + payload_bytes

    crc = compute_crc16_ccitt(header_and_payload)
    crc_bytes = struct.pack(">H", crc)

    return header_and_payload + crc_bytes


def bytes_to_bits(data: bytes) -> str:
    """Converts bytes to string of bits (MSB first)."""
    return "".join(f"{b:08b}" for b in data)


def generate_audio_signal(
    message: str | dict,
    msg_type: int = TYPE_TEXT,
    lead_in_silence_ms: float = 300.0,
    lead_out_silence_ms: float = 200.0,
    bit_duration_ms: float = BIT_DURATION_MS,
    repeat_count: int = 1,
    inter_packet_gap_ms: float = 200.0,
) -> bytes:
    """Synthesize one or more identical PCM 16-bit mono packets."""
    if bit_duration_ms <= 0 or repeat_count < 1 or inter_packet_gap_ms < 0:
        raise ValueError("Invalid modulation timing or repeat count")
    packet_bytes = build_packet(message, msg_type)
    packet_bits = bytes_to_bits(packet_bytes)
    frame_bits = PREAMBLE + SYNC_WORD + packet_bits
    samples_per_bit = int(SAMPLE_RATE * bit_duration_ms / 1000.0)
    if samples_per_bit < 64:
        raise ValueError("Bit duration is too short for the receiver")

    audio_samples = [0] * int(SAMPLE_RATE * lead_in_silence_ms / 1000.0)
    gap_samples = int(SAMPLE_RATE * inter_packet_gap_ms / 1000.0)
    for repetition in range(repeat_count):
        for bit_char in frame_bits:
            freq = FREQ_1 if bit_char == "1" else FREQ_0
            for sample_index in range(samples_per_bit):
                t = sample_index / SAMPLE_RATE
                audio_samples.append(int(math.sin(2.0 * math.pi * freq * t) * 32000.0))
        if repetition + 1 < repeat_count:
            audio_samples.extend([0] * gap_samples)

    audio_samples.extend([0] * int(SAMPLE_RATE * lead_out_silence_ms / 1000.0))

    # Pack into 16-bit signed PCM
    raw_pcm = struct.pack(f"<{len(audio_samples)}h", *audio_samples)
    return raw_pcm


def save_to_wav(filename: str, pcm_data: bytes):
    """Saves raw PCM data to a valid WAV file."""
    with wave.open(filename, "wb") as wf:
        wf.setnchannels(1)  # Mono
        wf.setsampwidth(2)  # 16-bit
        wf.setframerate(SAMPLE_RATE)
        wf.writeframes(pcm_data)
    print(f"WAV audio saved to: {filename}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Acoustic Data Transmitter (BFSK)")
    parser.add_argument("message", nargs="?", default="photosynthesis", help="Text message to transmit")
    parser.add_argument("--out", "-o", default="acoustic_transmission.wav", help="Output WAV filename")
    parser.add_argument("--type", "-t", type=int, default=TYPE_TEXT, help="Message type (1=Text, 2=Attendance)")
    parser.add_argument("--bit-duration-ms", type=float, default=BIT_DURATION_MS)
    parser.add_argument("--repeat", type=int, default=1, help="Number of identical packets")
    parser.add_argument("--gap-ms", type=float, default=120.0, help="Silence between repeated packets")
    args = parser.parse_args()

    message = args.message
    print(f"Generating acoustic transmission for: '{message}'")
    pcm = generate_audio_signal(
        message,
        args.type,
        bit_duration_ms=args.bit_duration_ms,
        repeat_count=args.repeat,
        inter_packet_gap_ms=args.gap_ms,
    )
    save_to_wav(args.out, pcm)

    # Display protocol details for verification
    packet = build_packet(message, args.type)
    crc = struct.unpack(">H", packet[-2:])[0]
    total_bits = len(PREAMBLE) + len(SYNC_WORD) + len(packet) * 8
    duration_s = total_bits * (args.bit_duration_ms / 1000.0) * args.repeat + max(0, args.repeat - 1) * args.gap_ms / 1000.0 + 0.25

    print(f"Transmission Info:")
    print(f"  Preamble:   {PREAMBLE} ({len(PREAMBLE)} bits)")
    print(f"  Sync Word:  {SYNC_WORD} ({len(SYNC_WORD)} bits)")
    print(f"  Header:     4 bytes (v={PROTOCOL_VERSION}, type={args.type}, len={len(message)})")
    header = packet[:4]
    print(f"  Header Bits: {bytes_to_bits(header)} (MSB first)")
    print(f"  Payload:    {len(message)} bytes")
    print(f"  Bit Time:   {args.bit_duration_ms:.2f} ms")
    print(f"  Repeats:    {args.repeat}")
    print(f"  CRC-16:     0x{crc:04X}")
    print(f"  Total Bits: {total_bits} bits")
    print(f"  Signal Len: {duration_s:.2f} seconds")
    print(f"Ready for playback to test the Android Acoustic Receiver.")
