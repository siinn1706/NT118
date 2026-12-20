package vn.uit.healthos.feature.safety.card

import android.nfc.FormatException
import android.nfc.TagLostException
import java.io.IOException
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

    private fun validate(url: String, requirePublicHttps: Boolean) =
        NfcPayloadPolicy.validateShareUrl(url, expiresAtMs = null, nowMs = now, requirePublicHttps = requirePublicHttps)

    @Test
    fun `user info loopback emulator and non emergency paths are rejected in every build`() {
        val alwaysInvalid = listOf(
            "https://app.healthos.vn@evil.example/e/tok",
            "https://user:pass@app.healthos.vn/e/tok",
            "http://localhost:3000/e/abc",
            "https://api.localhost/e/abc",
            "http://127.0.0.1:8000/e/abc",
            "http://127.9.9.9/e/abc",
            "http://10.0.2.2:3000/e/abc",
            "http://0.0.0.0/e/abc",
            "http://[::1]:3000/e/abc",
            "http://[::]/e/abc",
            "http://[::ffff:127.0.0.1]/e/abc",
            "https://[::7f00:1]/e/abc",
            "https://[::127.0.0.1]/e/abc",
            "https://[0:0:0:0:0:0:7f00:1]/e/abc",
            "https://[::2]/e/abc",
            "http://127.1/e/abc",
            "http://0x7f.0.0.1/e/abc",
            "http://010.0.0.1/e/abc",
            "https://app.healthos.vn/",
            "https://app.healthos.vn/e/",
            "https://app.healthos.vn/share/tok",
            "https://app.healthos.vn/E/tok",
            "https://app.healthos.vn",
        )
        alwaysInvalid.forEach { bad ->
            listOf(true, false).forEach { release ->
                assertEquals(
                    "Expected INVALID_URL for $bad (requirePublicHttps=$release)",
                    NfcValidationResult.Invalid(NfcValidationError.INVALID_URL),
                    validate(bad, requirePublicHttps = release),
                )
            }
        }
    }

    @Test
    fun `release builds require https on a dotted public host`() {
        val releaseInvalid = listOf(
            "http://app.healthos.vn/e/abc",
            "https://minio/e/abc",
            "https://minio:9000/e/abc",
            "https://10.1.2.3/e/abc",
            "https://172.16.0.5/e/abc",
            "https://172.31.255.255/e/abc",
            "https://192.168.1.20:3000/e/abc",
            "https://169.254.10.10/e/abc",
            "https://100.64.0.1/e/abc",
            "https://100.127.255.254/e/abc",
            "https://[fe80::1]/e/abc",
            "https://[fd12:3456::1]/e/abc",
            "https://[fc00::1]/e/abc",
            "https://[::ffff:192.168.1.5]/e/abc",
            "https://[::a00:1]/e/abc",
            "https://[::c0a8:105]/e/abc",
            "https://[::10.0.0.1]/e/abc",
        )
        releaseInvalid.forEach { bad ->
            assertEquals(
                "Expected INVALID_URL for $bad in release",
                NfcValidationResult.Invalid(NfcValidationError.INVALID_URL),
                validate(bad, requirePublicHttps = true),
            )
        }

        val releaseValid = listOf(
            validUrl,
            "https://healthos.io.vn/e/tok_abc",
            "https://healthos.io.vn./e/tok_abc",
            "https://172.32.0.1/e/abc",
            "https://100.128.0.1/e/abc",
            "https://[2001:4860:4860::8888]/e/abc",
        )
        releaseValid.forEach { good ->
            assertTrue("Expected $good to be valid in release", validate(good, requirePublicHttps = true) is NfcValidationResult.Valid)
        }
    }

    @Test
    fun `debug builds still allow plain http to a lan backend`() {
        listOf(
            "http://192.168.1.20:3000/e/abc",
            "http://dev-box:3000/e/abc",
            "http://100.64.0.1/e/abc",
        ).forEach { url ->
            assertTrue("Expected $url to be valid in debug", validate(url, requirePublicHttps = false) is NfcValidationResult.Valid)
            assertTrue(
                NfcPayloadPolicy.canEnableWriteButton(url, expiresAtMs = null, nowMs = now, requirePublicHttps = false),
            )
            assertFalse(
                NfcPayloadPolicy.canEnableWriteButton(url, expiresAtMs = null, nowMs = now, requirePublicHttps = true),
            )
        }
    }

    @Test
    fun `format failures distinguish lost rf field from non ndef tags`() {
        assertEquals(NfcWriteFailureReason.TagLost, NfcTagWriter.classifyFormatFailure(TagLostException()))
        assertEquals(NfcWriteFailureReason.UnsupportedTag, NfcTagWriter.classifyFormatFailure(IOException()))
        assertEquals(NfcWriteFailureReason.UnsupportedTag, NfcTagWriter.classifyFormatFailure(FormatException()))
        assertEquals(NfcWriteFailureReason.IoError, NfcTagWriter.classifyFormatFailure(IllegalStateException()))
    }
}
