package vn.uit.healthos.feature.safety.card

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NfcPayloadPolicyTest {

    private val now = 1_765_987_200_000L
    private val validUrl = "https://app.healthos.vn/e/tok_abc123XYZ"

    @Test
    fun `valid non-expiring https share url passes and enables write button`() {
        val result = NfcPayloadPolicy.validateShareUrl(validUrl, expiresAtMs = null, nowMs = now)
        assertTrue(result is NfcValidationResult.Valid)
        val valid = result as NfcValidationResult.Valid
        assertEquals(validUrl, valid.url)
        assertTrue(valid.estimatedNdefBytes > 0)
        assertTrue(NfcPayloadPolicy.canEnableWriteButton(validUrl, expiresAtMs = null, nowMs = now))
    }

    @Test
    fun `valid url with future expiry is accepted while expired url is rejected`() {
        assertTrue(NfcPayloadPolicy.canEnableWriteButton(validUrl, expiresAtMs = now + 1L, nowMs = now))

        val atBoundary = NfcPayloadPolicy.validateShareUrl(validUrl, expiresAtMs = now, nowMs = now)
        assertEquals(NfcValidationResult.Invalid(NfcValidationError.EXPIRED_URL), atBoundary)
        assertFalse(NfcPayloadPolicy.canEnableWriteButton(validUrl, expiresAtMs = now, nowMs = now))

        val past = NfcPayloadPolicy.validateShareUrl(validUrl, expiresAtMs = now - 60_000L, nowMs = now)
        assertEquals(NfcValidationResult.Invalid(NfcValidationError.EXPIRED_URL), past)
    }

    @Test
    fun `null or blank share url returns missing url and disables write button`() {
        assertEquals(
            NfcValidationResult.Invalid(NfcValidationError.MISSING_URL),
            NfcPayloadPolicy.validateShareUrl(null, expiresAtMs = null, nowMs = now),
        )
        assertEquals(
            NfcValidationResult.Invalid(NfcValidationError.MISSING_URL),
            NfcPayloadPolicy.validateShareUrl("   ", expiresAtMs = null, nowMs = now),
        )
        assertFalse(NfcPayloadPolicy.canEnableWriteButton(null, expiresAtMs = null, nowMs = now))
    }

    @Test
    fun `unsafe schemes malformed uris whitespace and oversized urls are rejected`() {
        val invalidInputs = listOf(
            "javascript:alert(1)",
            "file:///data/local/tmp/a",
            "tel:+84901234567",
            "intent://scan/#Intent;end",
            "https:///missing-host",
            "https://app.healthos.vn/e/has space",
            "https://app.healthos.vn/e/line\nbreak",
            "https://app.healthos.vn/e/" + "a".repeat(NfcPayloadPolicy.MAX_SUPPORTED_NDEF_BYTES + 10),
        )
        invalidInputs.forEach { bad ->
            val result = NfcPayloadPolicy.validateShareUrl(bad, expiresAtMs = null, nowMs = now)
            assertEquals("Expected INVALID_URL for $bad", NfcValidationResult.Invalid(NfcValidationError.INVALID_URL), result)
            assertFalse(NfcPayloadPolicy.canEnableWriteButton(bad, expiresAtMs = null, nowMs = now))
        }
    }

    @Test
    fun `ndef uri byte estimate matches nfc forum prefix abbreviation rules`() {
        // "https://" is compressed to 1 prefix byte (0x04):
        // payload = 1 + "app.healthos.vn/e/abc".length (21) = 22 bytes; short-record header = 4 -> 26 bytes.
        assertEquals(26, NfcPayloadPolicy.estimateNdefUriMessageBytes("https://app.healthos.vn/e/abc"))

        // "https://www." is compressed to 1 prefix byte (0x02):
        // payload = 1 + "healthos.vn/e/abc".length (17) = 18 bytes; short-record header = 4 -> 22 bytes.
        assertEquals(22, NfcPayloadPolicy.estimateNdefUriMessageBytes("https://www.healthos.vn/e/abc"))

        // Payload > 255 bytes uses normal (non-SR) 4-byte payload length -> 7-byte header.
        val longSuffix = "a".repeat(260)
        val longUrl = "https://h.vn/$longSuffix"
        val expectedPayload = 1 + "h.vn/$longSuffix".toByteArray(Charsets.UTF_8).size
        assertEquals(7 + expectedPayload, NfcPayloadPolicy.estimateNdefUriMessageBytes(longUrl))
    }

    @Test
    fun `capacity and read-only checks enforce tag safety rules`() {
        assertEquals(
            NfcWriteCheck.ReadOnly,
            NfcPayloadPolicy.checkWritableAndCapacity(isWritable = false, maxSize = 888, payloadSize = 48),
        )
        assertEquals(
            NfcWriteCheck.InsufficientCapacity(requiredBytes = 150, availableBytes = 137),
            NfcPayloadPolicy.checkWritableAndCapacity(isWritable = true, maxSize = 137, payloadSize = 150),
        )
        assertEquals(
            NfcWriteCheck.Ready,
            NfcPayloadPolicy.checkWritableAndCapacity(isWritable = true, maxSize = 137, payloadSize = 137),
        )
        assertEquals(
            NfcWriteCheck.Ready,
            NfcPayloadPolicy.checkWritableAndCapacity(isWritable = true, maxSize = 504, payloadSize = 64),
        )
        assertEquals(
            NfcWriteCheck.InvalidPayload,
            NfcPayloadPolicy.checkWritableAndCapacity(isWritable = true, maxSize = 504, payloadSize = 0),
        )
    }
}
