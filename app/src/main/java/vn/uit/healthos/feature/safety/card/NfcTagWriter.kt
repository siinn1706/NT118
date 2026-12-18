package vn.uit.healthos.feature.safety.card

import android.content.Context
import android.nfc.FormatException
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.TagLostException
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URI

enum class NfcValidationError {
    MISSING_URL,
    EXPIRED_URL,
    INVALID_URL,
}

sealed interface NfcValidationResult {
    data class Valid(
        val url: String,
        val estimatedNdefBytes: Int,
    ) : NfcValidationResult

    data class Invalid(val error: NfcValidationError) : NfcValidationResult
}

sealed interface NfcWriteCheck {
    data object Ready : NfcWriteCheck
    data object ReadOnly : NfcWriteCheck
    data object InvalidPayload : NfcWriteCheck
    data class InsufficientCapacity(
        val requiredBytes: Int,
        val availableBytes: Int,
    ) : NfcWriteCheck
}

/**
 * Pure NFC emergency-URL validation and tag capacity policy, kept independent of Android's NFC framework so it
 * can be verified exhaustively on the JVM.
 */
object NfcPayloadPolicy {
    /** Reasonable upper bound for an emergency share URL NDEF record (covers NTAG213/215/216 and Type 4 tags). */
    const val MAX_SUPPORTED_NDEF_BYTES = 4_096

    /**
     * Subset of NFC Forum URI RTD prefix abbreviations that apply to HTTP(S) share URLs.
     * Checked longest-first so `https://www.` matches code 0x02 before `https://` (0x04).
     */
    private val URI_PREFIXES = listOf(
        "https://www.",
        "http://www.",
        "https://",
        "http://",
    )

    fun validateShareUrl(
        shareUrl: String?,
        expiresAtMs: Long?,
        nowMs: Long = System.currentTimeMillis(),
    ): NfcValidationResult {
        val trimmed = shareUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return NfcValidationResult.Invalid(NfcValidationError.MISSING_URL)
        if (expiresAtMs != null && expiresAtMs <= nowMs) {
            return NfcValidationResult.Invalid(NfcValidationError.EXPIRED_URL)
        }
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return NfcValidationResult.Invalid(NfcValidationError.INVALID_URL)
        }
        val parsed = runCatching { URI(trimmed) }.getOrNull()
            ?: return NfcValidationResult.Invalid(NfcValidationError.INVALID_URL)
        val scheme = parsed.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") {
            return NfcValidationResult.Invalid(NfcValidationError.INVALID_URL)
        }
        if (parsed.host.isNullOrBlank()) {
            return NfcValidationResult.Invalid(NfcValidationError.INVALID_URL)
        }
        val estimatedBytes = estimateNdefUriMessageBytes(trimmed)
        if (estimatedBytes <= 0 || estimatedBytes > MAX_SUPPORTED_NDEF_BYTES) {
            return NfcValidationResult.Invalid(NfcValidationError.INVALID_URL)
        }
        return NfcValidationResult.Valid(url = trimmed, estimatedNdefBytes = estimatedBytes)
    }

    fun canEnableWriteButton(
        shareUrl: String?,
        expiresAtMs: Long?,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = validateShareUrl(shareUrl, expiresAtMs, nowMs) is NfcValidationResult.Valid

    fun checkWritableAndCapacity(
        isWritable: Boolean,
        maxSize: Int,
        payloadSize: Int,
    ): NfcWriteCheck {
        if (!isWritable) return NfcWriteCheck.ReadOnly
        if (payloadSize <= 0) return NfcWriteCheck.InvalidPayload
        if (maxSize < payloadSize) {
            return NfcWriteCheck.InsufficientCapacity(
                requiredBytes = payloadSize,
                availableBytes = maxSize.coerceAtLeast(0),
            )
        }
        return NfcWriteCheck.Ready
    }

    /**
     * Exact single-record NDEF message byte size for a URI record (`NdefMessage(NdefRecord.createUri(url))`),
     * following the NFC Forum URI Record Type Definition (RTD) prefix compression.
     */
    fun estimateNdefUriMessageBytes(url: String): Int {
        if (url.isEmpty()) return 0
        val matchedPrefix = URI_PREFIXES.firstOrNull { url.startsWith(it, ignoreCase = false) }
        val suffix = if (matchedPrefix != null) url.removePrefix(matchedPrefix) else url
        val payloadLength = 1 + suffix.toByteArray(Charsets.UTF_8).size
        // Header: flags(1) + typeLen(1) + payloadLen(1 if SR else 4) + type("U", 1) + payload.
        val headerLength = if (payloadLength <= 255) 4 else 7
        return headerLength + payloadLength
    }
}

sealed interface NfcWriteFailureReason {
    data object MissingUrl : NfcWriteFailureReason
    data object ExpiredUrl : NfcWriteFailureReason
    data object InvalidUrl : NfcWriteFailureReason
    data object UnsupportedTag : NfcWriteFailureReason
    data object ReadOnlyTag : NfcWriteFailureReason
    data class InsufficientCapacity(
        val requiredBytes: Int,
        val availableBytes: Int,
    ) : NfcWriteFailureReason
    data object TagLost : NfcWriteFailureReason
    data object IoError : NfcWriteFailureReason
}

sealed interface NfcWriteResult {
    data class Success(
        val bytesWritten: Int,
        val formattedBlankTag: Boolean,
    ) : NfcWriteResult

    data class Failure(val reason: NfcWriteFailureReason) : NfcWriteResult
}

/**
 * Writes the Emergency Medical Card share URL as a single NDEF URI record to a writable NFC tag (`Ndef` or blank
 * `NdefFormatable`). Intentionally never calls `makeReadOnly()` or `formatReadOnly()` so users can overwrite the
 * same sticker whenever they rotate their emergency QR token.
 */
object NfcTagWriter {
    const val READER_MODE_FLAGS: Int =
        NfcAdapter.FLAG_READER_NFC_A or
            NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or
            NfcAdapter.FLAG_READER_NFC_V

    suspend fun writeEmergencyUrl(
        tag: Tag,
        shareUrl: String?,
        expiresAtMs: Long?,
        nowMs: Long = System.currentTimeMillis(),
    ): NfcWriteResult = withContext(Dispatchers.IO) {
        val valid = when (val validation = NfcPayloadPolicy.validateShareUrl(shareUrl, expiresAtMs, nowMs)) {
            is NfcValidationResult.Valid -> validation
            is NfcValidationResult.Invalid -> {
                val reason = when (validation.error) {
                    NfcValidationError.MISSING_URL -> NfcWriteFailureReason.MissingUrl
                    NfcValidationError.EXPIRED_URL -> NfcWriteFailureReason.ExpiredUrl
                    NfcValidationError.INVALID_URL -> NfcWriteFailureReason.InvalidUrl
                }
                return@withContext NfcWriteResult.Failure(reason)
            }
        }

        val message = try {
            NdefMessage(arrayOf(NdefRecord.createUri(valid.url)))
        } catch (_: IllegalArgumentException) {
            return@withContext NfcWriteResult.Failure(NfcWriteFailureReason.InvalidUrl)
        }
        val payloadBytes = message.toByteArray().size

        try {
            val ndef = Ndef.get(tag)
            if (ndef != null) {
                return@withContext writeToNdef(ndef, message, payloadBytes)
            }
            val formatable = NdefFormatable.get(tag)
            if (formatable != null) {
                return@withContext formatBlankTag(formatable, message, payloadBytes)
            }
            NfcWriteResult.Failure(NfcWriteFailureReason.UnsupportedTag)
        } catch (e: CancellationException) {
            throw e
        } catch (_: TagLostException) {
            NfcWriteResult.Failure(NfcWriteFailureReason.TagLost)
        } catch (_: FormatException) {
            NfcWriteResult.Failure(NfcWriteFailureReason.UnsupportedTag)
        } catch (_: IOException) {
            NfcWriteResult.Failure(NfcWriteFailureReason.IoError)
        } catch (_: SecurityException) {
            NfcWriteResult.Failure(NfcWriteFailureReason.IoError)
        }
    }

    private fun writeToNdef(
        ndef: Ndef,
        message: NdefMessage,
        payloadBytes: Int,
    ): NfcWriteResult {
        try {
            ndef.connect()
            when (
                val check = NfcPayloadPolicy.checkWritableAndCapacity(
                    isWritable = ndef.isWritable,
                    maxSize = ndef.maxSize,
                    payloadSize = payloadBytes,
                )
            ) {
                NfcWriteCheck.ReadOnly -> return NfcWriteResult.Failure(NfcWriteFailureReason.ReadOnlyTag)
                NfcWriteCheck.InvalidPayload -> return NfcWriteResult.Failure(NfcWriteFailureReason.InvalidUrl)
                is NfcWriteCheck.InsufficientCapacity -> {
                    return NfcWriteResult.Failure(
                        NfcWriteFailureReason.InsufficientCapacity(
                            requiredBytes = check.requiredBytes,
                            availableBytes = check.availableBytes,
                        ),
                    )
                }
                NfcWriteCheck.Ready -> {
                    // Never call ndef.makeReadOnly(): users must be able to overwrite the tag after rotating QR tokens.
                    ndef.writeNdefMessage(message)
                    return NfcWriteResult.Success(bytesWritten = payloadBytes, formattedBlankTag = false)
                }
            }
        } finally {
            runCatching { ndef.close() }
        }
    }

    private fun formatBlankTag(
        formatable: NdefFormatable,
        message: NdefMessage,
        payloadBytes: Int,
    ): NfcWriteResult {
        try {
            formatable.connect()
            // Never call formatReadOnly(): tag stays rewritable for future emergency QR token rotations.
            formatable.format(message)
            return NfcWriteResult.Success(bytesWritten = payloadBytes, formattedBlankTag = true)
        } finally {
            runCatching { formatable.close() }
        }
    }

    /** Crisp haptic confirmation when a tag write finishes while the phone is held against a sticker. */
    fun triggerSuccessHaptic(context: Context) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            } ?: return
            if (!vibrator.hasVibrator()) return
            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
        }
    }
}
