package vn.uit.healthos.feature.meds.ocr

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import vn.uit.healthos.core.data.session.UserDataCleanup
import vn.uit.healthos.feature.meals.ImageDownscaler
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Result of running offline ML Kit OCR on a medication package or prescription photo. */
sealed interface MedLabelScanResult {
    data class Success(val label: ParsedMedLabel) : MedLabelScanResult
    data object NoTextFound : MedLabelScanResult
    data object ImageUnreadable : MedLabelScanResult
    data object Failed : MedLabelScanResult
}

/**
 * Manages temporary `med_ocr_*.jpg` captures stored inside `cacheDir` so they are wiped immediately after OCR
 * (and on sign-out/account switch) without touching gallery photos.
 */
object MedScanPhotoCache {
    private const val FILE_PREFIX = "med_ocr_"
    private const val FILE_SUFFIX = ".jpg"

    fun newTempFile(cacheDir: File, timestampMs: Long = System.currentTimeMillis()): File =
        File(cacheDir, "$FILE_PREFIX$timestampMs$FILE_SUFFIX")

    fun isTempScanFile(cacheDir: File, file: File): Boolean {
        if (!file.name.startsWith(FILE_PREFIX) || !file.name.endsWith(FILE_SUFFIX)) return false
        return runCatching { file.canonicalFile.parentFile == cacheDir.canonicalFile }.getOrDefault(false)
    }

    fun deleteTempFile(cacheDir: File, file: File): Boolean =
        isTempScanFile(cacheDir, file) && file.delete()

    fun deleteTempUri(cacheDir: File, uri: Uri): Boolean {
        if (uri.scheme != "file") return false
        val path = uri.path ?: return false
        return deleteTempFile(cacheDir, File(path))
    }

    fun clearAll(cacheDir: File): Int {
        val files = cacheDir.listFiles() ?: return 0
        var removed = 0
        files.forEach { file ->
            if (file.isFile && deleteTempFile(cacheDir, file)) {
                removed++
            }
        }
        return removed
    }
}

/**
 * 100% offline medication label & prescription OCR scanner powered by bundled ML Kit Latin text recognition.
 * Images and extracted text never leave the device and are never logged; temporary capture files and the recognizer
 * are always released in `finally`.
 */
@Singleton
class MedLabelScanner @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    /**
     * Scans a local photo [uri] (camera capture or gallery/share URI) offline and extracts [ParsedMedLabel].
     * Reusable from both `MedPlanFormScreen` and Share Target flows.
     */
    suspend fun scanUri(uri: Uri): MedLabelScanResult {
        return try {
            val bitmap = ImageDownscaler.decodeUprightBitmap(
                context = context,
                uri = uri,
                maxDimension = ImageDownscaler.OCR_MAX_DIMENSION,
            ) ?: return MedLabelScanResult.ImageUnreadable

            withContext(Dispatchers.Default) {
                val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                var taskStarted = false
                try {
                    val image = InputImage.fromBitmap(bitmap, 0)
                    val task = recognizer.process(image)
                    taskStarted = true
                    // Defer recognizer.close() and bitmap.recycle() until ML Kit's task actually completes so
                    // cancelling the coroutine mid-flight never recycles pixels while native OCR is reading them.
                    val visionText = suspendCancellableCoroutine { cont ->
                        task.addOnCompleteListener { completed ->
                            runCatching { recognizer.close() }
                            if (!bitmap.isRecycled) {
                                bitmap.recycle()
                            }
                            if (!cont.isActive) return@addOnCompleteListener
                            when {
                                completed.isCanceled -> cont.cancel()
                                completed.isSuccessful -> cont.resume(completed.result)
                                else -> cont.resumeWithException(
                                    completed.exception ?: IllegalStateException("ML Kit OCR failed"),
                                )
                            }
                        }
                    }
                    val parsed = MedLabelParser.parse(visionText.text)
                    if (parsed.hasUsefulData) {
                        MedLabelScanResult.Success(parsed)
                    } else {
                        MedLabelScanResult.NoTextFound
                    }
                } finally {
                    if (!taskStarted) {
                        runCatching { recognizer.close() }
                        if (!bitmap.isRecycled) {
                            bitmap.recycle()
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never log raw OCR text or URI contents; only record the non-PHI failure class.
            Log.w(TAG, "Offline medication label OCR failed: ${e.javaClass.simpleName}")
            MedLabelScanResult.Failed
        } finally {
            MedScanPhotoCache.deleteTempUri(context.cacheDir, uri)
        }
    }

    private companion object {
        const val TAG = "MedLabelScanner"
    }
}

@Module
@InstallIn(SingletonComponent::class)
object MedOcrCleanupModule {
    /**
     * Explicit `object : UserDataCleanup` so both `clear()` (sign-out and account switch) and
     * `onSessionEnded()` (session expiry) remove temporary medication OCR captures.
     */
    @Provides
    @IntoSet
    fun provideMedOcrCacheCleanup(@ApplicationContext context: Context): UserDataCleanup =
        object : UserDataCleanup {
            override suspend fun clear() {
                withContext(Dispatchers.IO) {
                    MedScanPhotoCache.clearAll(context.cacheDir)
                }
            }

            override suspend fun onSessionEnded() {
                withContext(Dispatchers.IO) {
                    MedScanPhotoCache.clearAll(context.cacheDir)
                }
            }
        }
}
