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
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import vn.uit.healthos.BuildConfig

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

    /**
     * Emergency card share URLs are always `{APP_URL}/e/{token}` with a `secrets.token_urlsafe` (base64url) token and
     * no query or fragment (see the backend emergency profile service). Anything else, including dot segments and
     * percent-encoded characters, is rejected.
     */
    private val EMERGENCY_PATH = Regex("""^/e/[A-Za-z0-9_-]+$""")

    /** Public DNS names that always resolve to loopback, whatever the label in front of them. */
    private val LOOPBACK_DNS_SUFFIXES = listOf(
        "localhost",
        "localhost.localdomain",
        "localtest.me",
        "lvh.me",
        "vcap.me",
        "lacolhost.com",
        "localhost.direct",
        "fuf.me",
    )

    /** Wildcard DNS services that resolve to the IP address written in the name (`10.0.0.1.nip.io`). */
    private val IP_ECHO_DNS_SUFFIXES = listOf("nip.io", "sslip.io", "xip.io", "traefik.me", "nip.direct")

    private val EMBEDDED_IPV4 = Regex("""(?<![0-9])(\d{1,3})[.-](\d{1,3})[.-](\d{1,3})[.-](\d{1,3})(?![0-9])""")

    /**
     * Validates the emergency share URL before it is burned onto a physical tag.
     *
     * Always rejected: non-HTTP(S) schemes, embedded user-info (`https://trusted@evil/…`), ports outside 1..65535,
     * any query or fragment, paths other than exactly `/e/{token}`, and loopback / emulator / unspecified hosts (a
     * sticker read by a stranger's phone can never reach them), including names that always resolve to loopback
     * (`localtest.me`, `127.0.0.1.nip.io`) and IPv6 forms embedding a loopback IPv4 (mapped, NAT64, 6to4).
     * When [requirePublicHttps] is set (release builds), the URL must also be HTTPS on a dotted public host: single-label
     * names (`minio`), wildcard IP-echo DNS names (`*.nip.io`, `*.sslip.io`), RFC 1918, CGNAT, link-local and IPv6
     * unique-local literals are rejected.
     */
    fun validateShareUrl(
        shareUrl: String?,
        expiresAtMs: Long?,
        nowMs: Long = System.currentTimeMillis(),
        requirePublicHttps: Boolean = !BuildConfig.DEBUG,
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
        if (!isAcceptableEndpoint(parsed, requirePublicHttps)) {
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
        requirePublicHttps: Boolean = !BuildConfig.DEBUG,
    ): Boolean = validateShareUrl(shareUrl, expiresAtMs, nowMs, requirePublicHttps) is NfcValidationResult.Valid

    private fun isAcceptableEndpoint(uri: URI, requirePublicHttps: Boolean): Boolean {
        if (uri.isOpaque) return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "https" && (requirePublicHttps || scheme != "http")) return false
        // A server-based authority is required: URI falls back to a registry authority (null host) for odd inputs.
        val host = uri.host?.lowercase()?.trimEnd('.')
        if (host.isNullOrEmpty()) return false
        if (uri.rawUserInfo != null) return false
        // URI accepts any digit run as a port (`:65536`) and reports an absent port as -1.
        if (uri.port != -1 && uri.port !in 1..65_535) return false
        if (uri.rawQuery != null || uri.rawFragment != null) return false
        if (!EMERGENCY_PATH.matches(uri.rawPath.orEmpty())) return false

        val classification = classifyHost(host) ?: return false
        if (classification == HostClass.LOOPBACK_OR_UNSPECIFIED) return false
        if (!requirePublicHttps) return true
        return when (classification) {
            HostClass.PUBLIC_IP -> true
            HostClass.DNS_NAME -> host.contains('.')
            else -> false
        }
    }

    private enum class HostClass {
        DNS_NAME,
        PUBLIC_IP,
        PRIVATE_IP,
        LOOPBACK_OR_UNSPECIFIED,
    }

    private fun hasDnsSuffix(host: String, suffix: String): Boolean = host == suffix || host.endsWith(".$suffix")

    /** Returns null when the host looks like an IP literal but is not a canonical one (e.g. `127.1`, `0x7f.0.0.1`). */
    private fun classifyHost(host: String): HostClass? {
        if (LOOPBACK_DNS_SUFFIXES.any { hasDnsSuffix(host, it) }) return HostClass.LOOPBACK_OR_UNSPECIFIED
        if (IP_ECHO_DNS_SUFFIXES.any { hasDnsSuffix(host, it) }) return classifyIpEchoName(host)
        if (host.startsWith("[")) {
            if (!host.endsWith("]")) return null
            return classifyIpv6(host.substring(1, host.length - 1))
        }
        val lastLabel = host.substringAfterLast('.')
        val looksNumeric = lastLabel.isNotEmpty() && (lastLabel.all { it.isDigit() } || lastLabel.startsWith("0x"))
        if (!looksNumeric) return HostClass.DNS_NAME
        val octets = parseCanonicalIpv4(host) ?: return null
        return classifyIpv4(octets)
    }

    /**
     * `nip.io`-style names resolve to the IPv4 address spelled inside them. A loopback address, or a name whose
     * address cannot be read (hex forms, bare suffix), is never reachable; any other address is treated as private so
     * release builds reject the name while debug builds can still use it for a LAN backend.
     */
    private fun classifyIpEchoName(host: String): HostClass {
        val match = EMBEDDED_IPV4.findAll(host).lastOrNull() ?: return HostClass.LOOPBACK_OR_UNSPECIFIED
        val octets = IntArray(4) { match.groupValues[it + 1].toInt() }
        if (octets.any { it > 255 }) return HostClass.LOOPBACK_OR_UNSPECIFIED
        val embedded = classifyIpv4(octets)
        return if (embedded == HostClass.LOOPBACK_OR_UNSPECIFIED) embedded else HostClass.PRIVATE_IP
    }

    private fun parseCanonicalIpv4(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for ((index, part) in parts.withIndex()) {
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
            if (part.length > 1 && part[0] == '0') return null
            val value = part.toInt()
            if (value > 255) return null
            octets[index] = value
        }
        return octets
    }

    private fun classifyIpv4(o: IntArray): HostClass {
        val a = o[0]
        val b = o[1]
        return when {
            a == 0 || a == 127 -> HostClass.LOOPBACK_OR_UNSPECIFIED
            // Android emulator host alias.
            a == 10 && b == 0 && o[2] == 2 && o[3] == 2 -> HostClass.LOOPBACK_OR_UNSPECIFIED
            a == 10 -> HostClass.PRIVATE_IP
            a == 172 && b in 16..31 -> HostClass.PRIVATE_IP
            a == 192 && b == 168 -> HostClass.PRIVATE_IP
            a == 169 && b == 254 -> HostClass.PRIVATE_IP
            a == 100 && b in 64..127 -> HostClass.PRIVATE_IP
            a >= 224 -> HostClass.PRIVATE_IP
            else -> HostClass.PUBLIC_IP
        }
    }

    private fun classifyIpv6(literal: String): HostClass? {
        if (literal.isEmpty() || literal.contains('%')) return null
        if (!literal.all { it == ':' || it == '.' || it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        // Safe: a validated IPv6 literal never triggers a DNS lookup.
        val bytes = runCatching { InetAddress.getByName("[$literal]").address }.getOrNull() ?: return null
        if (bytes.size == 4) return classifyIpv4(IntArray(4) { bytes[it].toInt() and 0xFF })
        if (bytes.size != 16) return null
        val words = IntArray(8) { ((bytes[it * 2].toInt() and 0xFF) shl 8) or (bytes[it * 2 + 1].toInt() and 0xFF) }
        val firstSixZero = (0 until 6).all { words[it] == 0 }
        val firstFiveZero = (0 until 5).all { words[it] == 0 }
        if (firstSixZero && words[6] == 0 && (words[7] == 0 || words[7] == 1)) return HostClass.LOOPBACK_OR_UNSPECIFIED
        if (firstFiveZero && words[5] == 0xFFFF) {
            // IPv4-mapped: classify by the embedded IPv4 address.
            return classifyIpv4(IntArray(4) { bytes[12 + it].toInt() and 0xFF })
        }
        val lowIpv4 = IntArray(4) { bytes[12 + it].toInt() and 0xFF }
        if (firstSixZero) {
            // Deprecated IPv4-compatible form (`::a.b.c.d`, e.g. `::7f00:1`):
            // classify by the embedded IPv4 address as well.
            return classifyIpv4(lowIpv4)
        }
        // IPv4-translated (`::ffff:0:a.b.c.d`) and the NAT64 well-known prefix (`64:ff9b::/96`) carry the IPv4
        // destination in the low 32 bits.
        val ipv4Translated = (0 until 4).all { words[it] == 0 } && words[4] == 0xFFFF && words[5] == 0
        val nat64WellKnown = words[0] == 0x0064 && words[1] == 0xFF9B && (2 until 6).all { words[it] == 0 }
        if (ipv4Translated || nat64WellKnown) return classifyIpv4(lowIpv4)
        val first = words[0]
        return when {
            // Local-use NAT64 (`64:ff9b:1::/48`) only reaches the operator's own network.
            first == 0x0064 && words[1] == 0xFF9B && words[2] == 0x0001 -> HostClass.PRIVATE_IP
            // 6to4 (`2002:AABB:CCDD::/48`) routes to the IPv4 address in bits 16..47.
            first == 0x2002 -> classifyIpv4(IntArray(4) { bytes[2 + it].toInt() and 0xFF })
            first and 0xFFC0 == 0xFE80 -> HostClass.PRIVATE_IP
            first and 0xFE00 == 0xFC00 -> HostClass.PRIVATE_IP
            first and 0xFF00 == 0xFF00 -> HostClass.PRIVATE_IP
            else -> HostClass.PUBLIC_IP
        }
    }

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
    private const val TAG = "NfcTagWriter"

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
                return@withContext formatBlankTag(tag, formatable, message, payloadBytes)
            }
            logFailure(NfcWriteFailureReason.UnsupportedTag, tag)
        } catch (e: CancellationException) {
            throw e
        } catch (_: TagLostException) {
            NfcWriteResult.Failure(NfcWriteFailureReason.TagLost)
        } catch (e: FormatException) {
            logFailure(NfcWriteFailureReason.UnsupportedTag, tag, e)
        } catch (e: IOException) {
            logFailure(NfcWriteFailureReason.IoError, tag, e)
        } catch (e: RuntimeException) {
            // Binder/tech calls surface SecurityException ("tag out of date"), IllegalStateException
            // (connect while closed) and similar; never let them crash the reader-mode callback.
            logFailure(NfcWriteFailureReason.IoError, tag, e)
        }
    }

    /**
     * Maps a failure raised by `NdefFormatable` (connect/format). Losing the RF field mid-format must stay
     * [NfcWriteFailureReason.TagLost]; every other I/O or format error means the chip refused NDEF formatting
     * (bank/student cards, locked or proprietary tags).
     */
    internal fun classifyFormatFailure(error: Exception): NfcWriteFailureReason = when (error) {
        is TagLostException -> NfcWriteFailureReason.TagLost
        is IOException, is FormatException -> NfcWriteFailureReason.UnsupportedTag
        else -> NfcWriteFailureReason.IoError
    }

    private fun logFailure(
        reason: NfcWriteFailureReason,
        tag: Tag,
        error: Throwable? = null,
    ): NfcWriteResult.Failure {
        val techs = runCatching { tag.techList.joinToString() }.getOrDefault("?")
        Log.w(TAG, "NFC write failed ($reason): techs=$techs", error)
        return NfcWriteResult.Failure(reason)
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
        tag: Tag,
        formatable: NdefFormatable,
        message: NdefMessage,
        payloadBytes: Int,
    ): NfcWriteResult {
        try {
            formatable.connect()
            // Never call formatReadOnly(): tag stays rewritable for future emergency QR token rotations.
            formatable.format(message)
            return NfcWriteResult.Success(bytesWritten = payloadBytes, formattedBlankTag = true)
        } catch (e: TagLostException) {
            // TagLostException extends IOException: rethrow so it is reported as TagLost, not UnsupportedTag.
            throw e
        } catch (e: IOException) {
            return logFailure(classifyFormatFailure(e), tag, e)
        } catch (e: FormatException) {
            return logFailure(classifyFormatFailure(e), tag, e)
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
