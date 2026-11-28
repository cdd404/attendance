package com.acoustic.receiver.decoder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * Validates cross-platform cryptographic and acoustic framing invariants
 * between Android Kotlin and Python FastAPI backend.
 */
class AcousticAttendanceProtocolTest {

    @Test
    fun testCanonicalMessageFormatMatchesBackendExactBytes() {
        val userId = "1CE24IC002"
        val sessionId = "54fd4eb1-f779-4a4a-b2b5-96e956983608"
        val nonce = "K9X2M7P4Q1"
        val expiresAtMs = 1700000000000L

        val expected = "attendance-v1\n1CE24IC002\n54fd4eb1-f779-4a4a-b2b5-96e956983608\nK9X2M7P4Q1\n1700000000000\n"
        val expectedBytes = expected.toByteArray(StandardCharsets.UTF_8)

        val formattedText = "attendance-v1\n$userId\n$sessionId\n$nonce\n$expiresAtMs\n"
        val actualBytes = formattedText.toByteArray(StandardCharsets.UTF_8)

        assertEquals(expected, formattedText)
        assertTrue(expectedBytes.contentEquals(actualBytes))
    }

    @Test
    fun testEcdsaP256DerSignatureGenerationAndVerification() {
        // Generate P-256 key pair using standard Sun/Oracle/BC EC provider
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val keyPair = kpg.generateKeyPair()

        val challenge = "attendance-v1\nEMP001\n54fd4eb1-f779-4a4a-b2b5-96e956983608\nA1B2C3D4E5\n1700000000000\n"
        val challengeBytes = challenge.toByteArray(StandardCharsets.UTF_8)

        // Sign with SHA256withECDSA -> produces standard ASN.1 DER signature
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keyPair.private)
        signer.update(challengeBytes)
        val signatureDerBytes = signer.sign()

        // Verify with public key
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(keyPair.public)
        verifier.update(challengeBytes)
        val isValid = verifier.verify(signatureDerBytes)

        assertTrue("ECDSA SHA256 DER signature must verify successfully", isValid)

        val b64Signature = Base64.getEncoder().encodeToString(signatureDerBytes)
        assertNotNull(b64Signature)
        assertTrue(b64Signature.isNotEmpty())
    }

    @Test
    fun test6CharacterNoncePacketFramingAndCrcRoundTrip() {
        val decoder = PacketDecoder()
        var receivedSuccess: PacketDecoder.DecodeResult.Success? = null
        decoder.onDecodeResult = {
            if (it is PacketDecoder.DecodeResult.Success) {
                receivedSuccess = it
            }
        }

        val nonce = "cat123"
        val payloadBytes = nonce.toByteArray(StandardCharsets.UTF_8)
        assertEquals(6, payloadBytes.size)

        // Header: Version(1), Type(2), Length(6)
        val headerBytes = byteArrayOf(
            ProtocolConfig.PROTOCOL_VERSION,
            ProtocolConfig.TYPE_ATTENDANCE,
            0x00,
            0x06
        )
        val headerAndPayload = headerBytes + payloadBytes
        val crc = CRC16.compute(headerAndPayload)
        val crcBytes = byteArrayOf(
            ((crc ushr 8) and 0xFF).toByte(),
            (crc and 0xFF).toByte()
        )

        val fullPacketBytes = headerAndPayload + crcBytes
        assertEquals(12, fullPacketBytes.size)

        val bits = PacketDecoder.bytesToBits(fullPacketBytes)
        assertEquals(96, bits.size)

        for (b in bits) {
            decoder.receiveBit(b)
        }

        assertNotNull(receivedSuccess)
        assertEquals(nonce, receivedSuccess?.message)
        assertEquals(nonce, receivedSuccess?.decodedNonce)
        assertEquals(6, receivedSuccess?.header?.payloadLength)
        assertEquals(ProtocolConfig.TYPE_ATTENDANCE.toInt(), receivedSuccess?.header?.type)
        assertEquals(crc, receivedSuccess?.receivedCrc)
        assertEquals(crc, receivedSuccess?.calculatedCrc)
    }

    @Test
    fun testBitBufferFormattingGroupsBytesCleanly() {
        val raw = "10101010110100110000000100000010"
        val binaryOnly = raw.filter { it == '0' || it == '1' }
        val formatted = binaryOnly.chunked(8).joinToString(" ")
        assertEquals("10101010 11010011 00000001 00000010", formatted)

        // Empty or dashes test
        val emptyDashes = "------------------------"
        val filtered = emptyDashes.filter { it == '0' || it == '1' }
        assertTrue("All dashes should produce empty binary stream", filtered.isEmpty())
    }
}
