package vn.uit.healthos.feature.meds.ocr

import android.content.ContextWrapper
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MedOcrCacheCleanupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun cleanupRemovesTempScanCapturesOnClearAccountSwitchAndSessionEnd() = runTest {
        val cacheDir = tempFolder.newFolder("ocr-cache")
        val unrelated = File(cacheDir, "keep_other.jpg").apply { writeText("keep") }
        val context = object : ContextWrapper(null) {
            override fun getCacheDir(): File = cacheDir
        }
        val cleanup = MedOcrCleanupModule.provideMedOcrCacheCleanup(context)

        val first = MedScanPhotoCache.newTempFile(cacheDir, timestampMs = 1_000L).apply { writeText("a") }
        cleanup.onSessionEnded()
        assertFalse("session end must wipe temporary OCR capture", first.exists())
        assertTrue(unrelated.exists())

        val second = MedScanPhotoCache.newTempFile(cacheDir, timestampMs = 2_000L).apply { writeText("b") }
        cleanup.clear()
        assertFalse("clear must wipe temporary OCR capture", second.exists())
        assertTrue(unrelated.exists())

        val third = MedScanPhotoCache.newTempFile(cacheDir, timestampMs = 3_000L).apply { writeText("c") }
        cleanup.clearForAccountSwitch()
        assertFalse("account switch must wipe temporary OCR capture", third.exists())
        assertTrue(unrelated.exists())
    }
}
