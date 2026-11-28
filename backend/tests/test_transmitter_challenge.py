import base64
import math
import struct
import sys
import tempfile
import unittest
import wave
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
import transmitter


def decode_packet(pcm: bytes, start_sample: int, bit_duration_ms: float, packet_bytes: int) -> bytes:
    samples = struct.unpack(f"<{len(pcm) // 2}h", pcm)
    samples_per_bit = int(transmitter.SAMPLE_RATE * bit_duration_ms / 1000.0)
    expected_bits = len(transmitter.PREAMBLE) + len(transmitter.SYNC_WORD) + packet_bytes * 8
    frequencies = (transmitter.FREQ_0, transmitter.FREQ_1)
    coeffs = [2.0 * math.cos(2.0 * math.pi * f / transmitter.SAMPLE_RATE) for f in frequencies]
    bits = []

    for bit_index in range(expected_bits):
        offset = start_sample + bit_index * samples_per_bit
        powers = []
        for coeff in coeffs:
            q1 = q2 = 0.0
            for sample in samples[offset:offset + samples_per_bit]:
                q0 = sample / 32768.0 + coeff * q1 - q2
                q2, q1 = q1, q0
            powers.append(q1 * q1 + q2 * q2 - coeff * q1 * q2)
        bits.append(1 if powers[1] > powers[0] else 0)

    return bytes(
        sum(bits[index + bit] << (7 - bit) for bit in range(8))
        for index in range(0, len(bits), 8)
    )


def assert_valid_packet(test: unittest.TestCase, recovered: bytes, expected_payload: bytes) -> None:
    test.assertEqual(b"\xAA\xAA\xD3", recovered[:3])
    packet = recovered[3:]
    test.assertEqual(transmitter.PROTOCOL_VERSION, packet[0])
    test.assertEqual(transmitter.TYPE_ATTENDANCE, packet[1])
    payload_length = int.from_bytes(packet[2:4], "big")
    test.assertEqual(len(expected_payload), payload_length)
    test.assertEqual(expected_payload, packet[4:4 + payload_length])
    test.assertEqual(
        transmitter.compute_crc16_ccitt(packet[:-2]),
        int.from_bytes(packet[-2:], "big"),
    )


class TransmitterChallengeTest(unittest.TestCase):
    def setUp(self):
        self.challenge = {
            "session_id": "54fd4eb1-f779-4a4a-b2b5-96e956983608",
            "nonce": base64.urlsafe_b64encode(bytes(range(32))).decode("ascii").rstrip("="),
            "expires_at_ms": 1_800_000_120_000,
        }
        self.payload = transmitter.encode_attendance_payload(self.challenge)

    def test_binary_fields_are_exactly_56_bytes_and_round_trip(self):
        self.assertEqual(56, len(self.payload))
        self.assertEqual(bytes.fromhex(self.challenge["session_id"].replace("-", "")), self.payload[:16])
        self.assertEqual(bytes(range(32)), self.payload[16:48])
        self.assertEqual(self.challenge["expires_at_ms"], int.from_bytes(self.payload[48:], "big"))

    def test_10ms_packet_decodes_with_matching_timing(self):
        packet = transmitter.build_packet(self.challenge, transmitter.TYPE_ATTENDANCE)
        pcm = transmitter.generate_audio_signal(
            self.challenge,
            transmitter.TYPE_ATTENDANCE,
            lead_in_silence_ms=100,
            lead_out_silence_ms=50,
            bit_duration_ms=10,
        )
        duration_s = len(pcm) / (transmitter.SAMPLE_RATE * 2)
        self.assertLess(duration_s, 6.0)
        recovered = decode_packet(
            pcm,
            int(transmitter.SAMPLE_RATE * 0.1),
            10,
            len(packet),
        )
        assert_valid_packet(self, recovered, self.payload)

    def test_two_identical_8ms_packets_fit_under_10_seconds(self):
        packet = transmitter.build_packet(self.challenge, transmitter.TYPE_ATTENDANCE)
        pcm = transmitter.generate_audio_signal(
            self.challenge,
            transmitter.TYPE_ATTENDANCE,
            lead_in_silence_ms=150,
            lead_out_silence_ms=100,
            bit_duration_ms=8,
            repeat_count=2,
            inter_packet_gap_ms=120,
        )
        with tempfile.TemporaryDirectory() as temporary:
            wav_path = Path(temporary) / "challenge.wav"
            transmitter.save_to_wav(str(wav_path), pcm)
            with wave.open(str(wav_path), "rb") as wav_file:
                self.assertEqual((1, 2, 48000), (
                    wav_file.getnchannels(), wav_file.getsampwidth(), wav_file.getframerate()
                ))
                duration_s = wav_file.getnframes() / wav_file.getframerate()
                wav_pcm = wav_file.readframes(wav_file.getnframes())

        self.assertGreater(duration_s, 5.0)
        self.assertLess(duration_s, 10.0)
        first_start = int(transmitter.SAMPLE_RATE * 0.15)
        frame_samples = (len(transmitter.PREAMBLE) + len(transmitter.SYNC_WORD) + len(packet) * 8) * int(
            transmitter.SAMPLE_RATE * 0.008
        )
        second_start = first_start + frame_samples + int(transmitter.SAMPLE_RATE * 0.12)
        first = decode_packet(wav_pcm, first_start, 8, len(packet))
        second = decode_packet(wav_pcm, second_start, 8, len(packet))
        self.assertEqual(first, second)
        assert_valid_packet(self, first, self.payload)

    def test_6_character_nonce_acoustic_packet_at_40ms(self):
        nonce = "cat123"
        packet = transmitter.build_packet(nonce, transmitter.TYPE_ATTENDANCE)
        self.assertEqual(len(packet), 4 + 6 + 2)  # Header(4) + Nonce(6) + CRC(2)
        pcm = transmitter.generate_audio_signal(
            nonce,
            transmitter.TYPE_ATTENDANCE,
            lead_in_silence_ms=100,
            lead_out_silence_ms=50,
            bit_duration_ms=40.0,
            repeat_count=1,
        )
        recovered = decode_packet(
            pcm,
            int(transmitter.SAMPLE_RATE * 0.1),
            40.0,
            len(packet),
        )
        assert_valid_packet(self, recovered, nonce.encode("utf-8"))


if __name__ == "__main__":
    unittest.main()
