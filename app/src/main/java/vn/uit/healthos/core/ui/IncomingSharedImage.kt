package vn.uit.healthos.core.ui

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import androidx.core.content.IntentCompat
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import vn.uit.healthos.core.data.session.UserDataCleanup
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID

enum class ImageMagicFormat {
    JPEG,
    PNG,
    WEBP,
}

enum class SharedImageRejectionReason {
    MISSING_URI,
    UNSUPPORTED_SCHEME,
    MISSING_AUTHORITY,
    SAME_UID_PROVIDER,
    SAME_UID_FILE_DESCRIPTOR,
    FSTAT_UNAVAILABLE,
    OPEN_FAILED,
    UNSUPPORTED_IMAGE_FORMAT,
    FILE_TOO_LARGE,
    IO_ERROR,
    CANCELLED,
}

sealed interface PolicyDecision {
    data object Allowed : PolicyDecision
    data class Rejected(val reason: SharedImageRejectionReason) : PolicyDecision
}

sealed interface StreamCopyOutcome {
    data class Copied(val format: ImageMagicFormat, val byteCount: Long) : StreamCopyOutcome
    data class Rejected(val reason: SharedImageRejectionReason) : StreamCopyOutcome
}

sealed interface SharedImageIngestResult {
    data class Accepted(
        val file: File,
        val format: ImageMagicFormat,
        val byteCount: Long,
    ) : SharedImageIngestResult

    data class Rejected(val reason: SharedImageRejectionReason) : SharedImageIngestResult
}

/**
 * Pure-JVM Confused-Deputy defense and image stream validation policy for Android `ACTION_SEND` image shares.
 *
 * Defends against:
 * 1. `file://` or other non-`content://` schemes (unconditionally rejected).
 * 2. Self-owned authorities (e.g., HealthOS's own Phase 7 `FileProvider`) via `PackageManager.resolveContentProvider`.
 * 3. Any underlying file descriptor owned by `Process.myUid()` (blocks symlinks into `/data/data`, `/data/user/0`,
 *    `deviceProtectedDataDir`, `cacheDir/api_image_cache`, or `cacheDir/reports` while allowing Android 14–16
 *    `pipe:` / `memfd:` streams opened by external apps like Google Photos or Zalo).
 * 4. Non-image payloads (enforces JPEG, PNG, or WEBP magic bytes before writing anything to disk) and files > 10 MiB.
 */
object IncomingSharedImagePolicy {
    const val MAX_IMAGE_BYTES: Long = 10L * 1024L * 1024L
    const val HEADER_PROBE_BYTES: Int = 12
    private const val STREAM_BUFFER_BYTES: Int = 8 * 1024

    fun normalizeAuthority(rawAuthority: String?): String? {
        val trimmed = rawAuthority?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val withoutUser = trimmed.substringAfter('@', missingDelimiterValue = trimmed).trim()
        return withoutUser.ifEmpty { null }
    }

    fun validateUriAndAuthority(
        scheme: String?,
        authority: String?,
        providerUid: Int?,
        myUid: Int,
        ownPackageName: String? = null,
    ): PolicyDecision {
        if (!scheme.equals(ContentResolver.SCHEME_CONTENT, ignoreCase = true)) {
            return PolicyDecision.Rejected(SharedImageRejectionReason.UNSUPPORTED_SCHEME)
        }
        val cleanAuthority = normalizeAuthority(authority)
            ?: return PolicyDecision.Rejected(SharedImageRejectionReason.MISSING_AUTHORITY)
        if (providerUid != null && providerUid == myUid) {
            return PolicyDecision.Rejected(SharedImageRejectionReason.SAME_UID_PROVIDER)
        }
        if (!ownPackageName.isNullOrBlank()) {
            val ownPkg = ownPackageName.trim()
            if (cleanAuthority.equals(ownPkg, ignoreCase = true) ||
                cleanAuthority.startsWith("$ownPkg.", ignoreCase = true)
            ) {
                return PolicyDecision.Rejected(SharedImageRejectionReason.SAME_UID_PROVIDER)
            }
        }
        return PolicyDecision.Allowed
    }

    fun validateFileDescriptorUid(statUid: Int?, myUid: Int): PolicyDecision {
        if (statUid == null) {
            return PolicyDecision.Rejected(SharedImageRejectionReason.FSTAT_UNAVAILABLE)
        }
        if (statUid == myUid) {
            return PolicyDecision.Rejected(SharedImageRejectionReason.SAME_UID_FILE_DESCRIPTOR)
        }
        return PolicyDecision.Allowed
    }

    fun detectImageFormat(header: ByteArray, length: Int = header.size): ImageMagicFormat? {
        val safeLen = length.coerceAtMost(header.size)
        if (safeLen >= 3 &&
            header[0] == 0xFF.toByte() &&
            header[1] == 0xD8.toByte() &&
            header[2] == 0xFF.toByte()
        ) {
            return ImageMagicFormat.JPEG
        }
        if (safeLen >= 8 &&
            header[0] == 0x89.toByte() &&
            header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() &&
            header[3] == 0x47.toByte() &&
            header[4] == 0x0D.toByte() &&
            header[5] == 0x0A.toByte() &&
            header[6] == 0x1A.toByte() &&
            header[7] == 0x0A.toByte()
        ) {
            return ImageMagicFormat.PNG
        }
        if (safeLen >= 12 &&
            header[0] == 'R'.code.toByte() &&
            header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() &&
            header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() &&
            header[9] == 'E'.code.toByte() &&
            header[10] == 'B'.code.toByte() &&
            header[11] == 'P'.code.toByte()
        ) {
            return ImageMagicFormat.WEBP
        }
        return null
    }

    fun copyValidatedImageStream(
        input: InputStream,
        destinationFile: File,
        maxBytes: Long = MAX_IMAGE_BYTES,
        isCancelled: () -> Boolean = { false },
    ): StreamCopyOutcome {
        return try {
            if (isCancelled()) {
                return StreamCopyOutcome.Rejected(SharedImageRejectionReason.CANCELLED)
            }
            val header = ByteArray(HEADER_PROBE_BYTES)
            var headerRead = 0
            while (headerRead < HEADER_PROBE_BYTES) {
                if (isCancelled()) {
                    return StreamCopyOutcome.Rejected(SharedImageRejectionReason.CANCELLED)
                }
                val n = input.read(header, headerRead, HEADER_PROBE_BYTES - headerRead)
                if (n == -1) break
                headerRead += n
            }
            val format = detectImageFormat(header, headerRead)
                ?: return StreamCopyOutcome.Rejected(SharedImageRejectionReason.UNSUPPORTED_IMAGE_FORMAT)
            if (headerRead.toLong() > maxBytes) {
                return StreamCopyOutcome.Rejected(SharedImageRejectionReason.FILE_TOO_LARGE)
            }

            val parent = destinationFile.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
                return StreamCopyOutcome.Rejected(SharedImageRejectionReason.IO_ERROR)
            }

            var totalBytes = headerRead.toLong()
            var exceeded = false
            var cancelled = false
            FileOutputStream(destinationFile).use { output ->
                if (isCancelled()) {
                    cancelled = true
                } else {
                    output.write(header, 0, headerRead)
                    val buffer = ByteArray(STREAM_BUFFER_BYTES)
                    while (true) {
                        if (isCancelled()) {
                            cancelled = true
                            break
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        if (isCancelled()) {
                            cancelled = true
                            break
                        }
                        totalBytes += read
                        if (totalBytes > maxBytes) {
                            exceeded = true
                            break
                        }
                        output.write(buffer, 0, read)
                    }
                    if (!exceeded && !cancelled) output.flush()
                }
            }
            if (cancelled) {
                destinationFile.delete()
                return StreamCopyOutcome.Rejected(SharedImageRejectionReason.CANCELLED)
            }
            if (exceeded) {
                destinationFile.delete()
                return StreamCopyOutcome.Rejected(SharedImageRejectionReason.FILE_TOO_LARGE)
            }
            StreamCopyOutcome.Copied(format = format, byteCount = totalBytes)
        } catch (_: IOException) {
            if (destinationFile.exists()) destinationFile.delete()
            StreamCopyOutcome.Rejected(SharedImageRejectionReason.IO_ERROR)
        }
    }
}

/**
 * Validates incoming shared image intents, copies verified image streams into an isolated temp directory
 * (`cacheDir/shared/shared_<uuid>.img`), strips untrusted intent extras, and guarantees cleanup on consume,
 * sign-out, account switch, and session expiry.
 */
object IncomingSharedImage {
    private const val TAG = "IncomingSharedImage"
    const val SHARED_DIR_NAME = "shared"
    const val ACTION_HANDLE_SHARED_IMAGE = "vn.uit.healthos.action.HANDLE_SHARED_IMAGE"
    const val EXTRA_SHARED_IMAGE_PATH = "vn.uit.healthos.extra.SHARED_IMAGE_PATH"
    const val ORPHAN_MAX_AGE_MS: Long = 30L * 60L * 1000L

    private val SHARED_FILE_REGEX = Regex("^shared_[0-9a-fA-F-]{36}\\.img$")

    fun extractStreamUri(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val fromExtra = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        if (fromExtra != null) return fromExtra
        val clip = intent.clipData ?: return null
        if (clip.itemCount <= 0) return null
        return clip.getItemAt(0)?.uri
    }

    /** Strips untrusted stream extras/clipData and resets action to `ACTION_MAIN` so the share cannot replay. */
    fun stripShareExtras(intent: Intent?) {
        intent ?: return
        intent.removeExtra(Intent.EXTRA_STREAM)
        intent.removeExtra(EXTRA_SHARED_IMAGE_PATH)
        intent.clipData = null
        intent.action = Intent.ACTION_MAIN
    }

    /**
     * Ingests the image shared through [intent] and then strips its share extras so the share cannot replay. The
     * extras stay in place while ingestion is cancelled (the activity was destroyed mid-copy), so a recreated
     * activity can still read the stream from the same intent.
     */
    suspend fun ingestFromIntent(context: Context, intent: Intent?): SharedImageIngestResult =
        withContext(Dispatchers.IO) {
            val uri = extractStreamUri(intent)
            if (uri == null) {
                stripShareExtras(intent)
                return@withContext SharedImageIngestResult.Rejected(SharedImageRejectionReason.MISSING_URI)
            }
            stripAfterIngest(strip = { stripShareExtras(intent) }) { ingestUri(context, uri) }
        }

    /**
     * Runs [ingest] and calls [strip] once it has finished, whether it returned or failed, except when it was
     * cancelled: cancellation propagates with nothing stripped.
     */
    internal suspend fun <T> stripAfterIngest(strip: () -> Unit, ingest: suspend () -> T): T {
        val result = try {
            ingest()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            strip()
            throw e
        }
        strip()
        return result
    }

    suspend fun ingestUri(context: Context, uri: Uri): SharedImageIngestResult =
        withContext(Dispatchers.IO) {
            val myUid = Process.myUid()
            val cleanAuthority = IncomingSharedImagePolicy.normalizeAuthority(uri.authority)
            val providerInfo = if (cleanAuthority != null) {
                resolveProvider(context.packageManager, cleanAuthority)
            } else {
                null
            }
            val uriDecision = IncomingSharedImagePolicy.validateUriAndAuthority(
                scheme = uri.scheme,
                authority = uri.authority,
                providerUid = providerInfo?.applicationInfo?.uid,
                myUid = myUid,
                ownPackageName = context.packageName,
            )
            if (uriDecision is PolicyDecision.Rejected) {
                Log.w(TAG, "Rejected incoming share URI: ${uriDecision.reason}")
                return@withContext SharedImageIngestResult.Rejected(uriDecision.reason)
            }

            val pfd = try {
                context.contentResolver.openFileDescriptor(uri, "r")
            } catch (_: Exception) {
                null
            } ?: return@withContext SharedImageIngestResult.Rejected(SharedImageRejectionReason.OPEN_FAILED)

            val statUid = try {
                Os.fstat(pfd.fileDescriptor).st_uid
            } catch (_: ErrnoException) {
                runCatching { pfd.close() }
                Log.w(TAG, "Rejected incoming share FD: fstat failed")
                return@withContext SharedImageIngestResult.Rejected(SharedImageRejectionReason.FSTAT_UNAVAILABLE)
            }
            val fdDecision = IncomingSharedImagePolicy.validateFileDescriptorUid(statUid, myUid)
            if (fdDecision is PolicyDecision.Rejected) {
                runCatching { pfd.close() }
                Log.w(TAG, "Rejected incoming share FD: ${fdDecision.reason}")
                return@withContext SharedImageIngestResult.Rejected(fdDecision.reason)
            }

            sweepStaleOrphans(context.cacheDir)
            val coroutineCtx = currentCoroutineContext()
            val sharedDir = File(context.cacheDir, SHARED_DIR_NAME)
            val targetFile = File(sharedDir, "shared_${UUID.randomUUID()}.img")
            val copyOutcome = try {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                    IncomingSharedImagePolicy.copyValidatedImageStream(
                        input = input,
                        destinationFile = targetFile,
                        isCancelled = { !coroutineCtx.isActive },
                    )
                }
            } catch (e: CancellationException) {
                runCatching { pfd.close() }
                if (targetFile.exists()) targetFile.delete()
                throw e
            } catch (_: Exception) {
                runCatching { pfd.close() }
                if (targetFile.exists()) targetFile.delete()
                StreamCopyOutcome.Rejected(SharedImageRejectionReason.IO_ERROR)
            }

            if (!coroutineCtx.isActive) {
                if (targetFile.exists()) targetFile.delete()
                throw CancellationException("Shared image ingestion cancelled")
            }

            when (copyOutcome) {
                is StreamCopyOutcome.Copied -> SharedImageIngestResult.Accepted(
                    file = targetFile,
                    format = copyOutcome.format,
                    byteCount = copyOutcome.byteCount,
                )
                is StreamCopyOutcome.Rejected -> {
                    if (targetFile.exists()) targetFile.delete()
                    Log.w(TAG, "Rejected incoming share stream: ${copyOutcome.reason}")
                    SharedImageIngestResult.Rejected(copyOutcome.reason)
                }
            }
        }

    fun isManagedShareFile(cacheDir: File, file: File): Boolean {
        if (!SHARED_FILE_REGEX.matches(file.name)) return false
        return runCatching {
            file.canonicalFile.parentFile == File(cacheDir, SHARED_DIR_NAME).canonicalFile
        }.getOrDefault(false)
    }

    fun resolveExistingManagedShareFile(cacheDir: File, path: String?): File? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (!isManagedShareFile(cacheDir, file)) return null
        if (!file.exists() || !file.isFile) return null
        val size = file.length()
        if (size <= 0L || size > IncomingSharedImagePolicy.MAX_IMAGE_BYTES) return null
        return file
    }

    fun deleteTempFile(cacheDir: File, file: File): Boolean =
        isManagedShareFile(cacheDir, file) && file.delete()

    fun deleteTempPath(cacheDir: File, path: String?): Boolean =
        if (path.isNullOrBlank()) false else deleteTempFile(cacheDir, File(path))

    fun clearAll(cacheDir: File) {
        val dir = File(cacheDir, SHARED_DIR_NAME)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    /** Deletes orphaned managed `shared_*.img` files older than [maxAgeMs] so aborted shares cannot accumulate. */
    fun sweepStaleOrphans(
        cacheDir: File,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = ORPHAN_MAX_AGE_MS,
    ): Int {
        val dir = File(cacheDir, SHARED_DIR_NAME)
        val files = dir.listFiles() ?: return 0
        var removed = 0
        files.forEach { file ->
            if (file.isFile && isManagedShareFile(cacheDir, file)) {
                val ageMs = nowMs - file.lastModified()
                if (ageMs >= maxAgeMs && file.delete()) {
                    removed++
                }
            }
        }
        return removed
    }

    private fun resolveProvider(pm: PackageManager, authority: String): ProviderInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveContentProvider(authority, PackageManager.ComponentInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveContentProvider(authority, 0)
        }
    }.getOrNull()
}

@Module
@InstallIn(SingletonComponent::class)
object SharedImageCleanupModule {
    /**
     * Explicit `object : UserDataCleanup` (never a SAM lambda) so BOTH `clear()` (sign-out & account switch) AND
     * `onSessionEnded()` (session expiry) wipe isolated shared-image temp files in `cacheDir/shared/`.
     */
    @Provides
    @IntoSet
    fun provideSharedImageCleanup(@ApplicationContext context: Context): UserDataCleanup =
        object : UserDataCleanup {
            override suspend fun clear() {
                withContext(Dispatchers.IO) {
                    IncomingSharedImage.clearAll(context.cacheDir)
                }
            }

            override suspend fun onSessionEnded() {
                withContext(Dispatchers.IO) {
                    IncomingSharedImage.clearAll(context.cacheDir)
                }
            }
        }
}
