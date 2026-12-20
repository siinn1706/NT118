package vn.uit.healthos.core.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class IncomingSharedImagePolicyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val myUid = 10_245
    private val externalUid = 10_399
    private val ownPackage = "vn.uit.healthos"

    @Test
    fun rejectsFileSchemeAndNonContentSchemesUnconditionally() {
        assertEquals(
            PolicyDecision.Rejected(SharedImageRejectionReason.UNSUPPORTED_SCHEME),
            IncomingSharedImagePolicy.validateUriAndAuthority(
                scheme = "file",
                authority = "",
                providerUid = null,
                myUid = myUid,
                ownPackageName = ownPackage,
            ),
        )
        assertEquals(
            PolicyDecision.Rejected(SharedImageRejectionReason.UNSUPPORTED_SCHEME),
            IncomingSharedImagePolicy.validateUriAndAuthority(
                scheme = "http",
                authority = "example.com",
                providerUid = externalUid,
                myUid = myUid,
                ownPackageName = ownPackage,
            ),
        )
        assertEquals(
            PolicyDecision.Rejected(SharedImageRejectionReason.UNSUPPORTED_SCHEME),
            IncomingSharedImagePolicy.validateUriAndAuthority(
                scheme = null,
                authority = "com.google.android.apps.photos.contentprovider",
                providerUid = externalUid,
                myUid = myUid,
                ownPackageName = ownPackage,
            ),
        )
    }

    @Test
    fun rejectsSelfOwnedAuthorityAndOwnFileProviderIncludingUserPrefix() {
        assertEquals(
            PolicyDecision.Rejected(SharedImageRejectionReason.SAME_UID_PROVIDER),
            IncomingSharedImagePolicy.validateUriAndAuthority(
                scheme = "content",
                authority = "vn.uit.healthos.fileprovider",
                providerUid = myUid,
                myUid = myUid,
                ownPackageName = ownPackage,
            ),
        )
        assertEquals(
            PolicyDecision.Rejected(SharedImageRejectionReason.SAME_UID_PROVIDER),
            IncomingSharedImagePolicy.validateUriAndAuthority(
                scheme = "content",
                authority = "0@vn.uit.healthos.fileprovider",
                providerUid = null,
                myUid = myUid,
                ownPackageName = ownPackage,
            ),
        )
        assertEquals(
            PolicyDecision.Rejected(SharedImageRejectionReason.SAME_UID_PROVIDER),
            IncomingSharedImagePolicy.validateUriAndAuthority(
                scheme = "content",
                authority = "com.evil.alias.provider",
                providerUid = myUid,
                myUid = myUid,
                ownPackageName = ownPackage,
            ),
        )
    }

    @Test
    fun rejectsSameUidFileDescriptorAndMissingFstat() {
        assertEquals(
            PolicyDecision.Rejected(SharedImageRejectionReason.SAME_UID_FILE_DESCRIPTOR),
            IncomingSharedImagePolicy.validateFileDescriptorUid(statUid = myUid, myUid = myUid),
        )
        assertEquals(
            PolicyDecision.Rejected(SharedImageRejectionReason.FSTAT_UNAVAILABLE),
            IncomingSharedImagePolicy.validateFileDescriptorUid(statUid = null, myUid = myUid),
        )
    }

    @Test
    fun acceptsExternalContentProviderAndAndroid14PipeMemfdForeignUid() {
        assertEquals(
            PolicyDecision.Allowed,
            IncomingSharedImagePolicy.validateUriAndAuthority(
                scheme = "content",
                authority = "com.google.android.apps.photos.contentprovider",
                providerUid = externalUid,
                myUid = myUid,
                ownPackageName = ownPackage,
            ),
        )
        // Non-queried third-party share provider (e.g. Zalo on Android 14–16): providerUid is null, FD check still enforces foreign UID.
        assertEquals(
            PolicyDecision.Allowed,
            IncomingSharedImagePolicy.validateUriAndAuthority(
                scheme = "content",
                authority = "com.zing.zalo.fileprovider",
                providerUid = null,
                myUid = myUid,
                ownPackageName = ownPackage,
            ),
        )
        assertEquals(
            PolicyDecision.Allowed,
            IncomingSharedImagePolicy.validateFileDescriptorUid(statUid = externalUid, myUid = myUid),
        )
    }

    @Test
    fun rejectsNonImagePayloadsWithoutWritingToDisk() {
        val dest = File(tempFolder.root, "shared/shared_${UUID.randomUUID()}.img")
        val pdfBytes = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n".toByteArray()
        val textBytes = "not an image payload".toByteArray()

        assertEquals(
            StreamCopyOutcome.Rejected(SharedImageRejectionReason.UNSUPPORTED_IMAGE_FORMAT),
            IncomingSharedImagePolicy.copyValidatedImageStream(ByteArrayInputStream(pdfBytes), dest),
        )
        assertFalse(dest.exists())

        assertEquals(
            StreamCopyOutcome.Rejected(SharedImageRejectionReason.UNSUPPORTED_IMAGE_FORMAT),
            IncomingSharedImagePolicy.copyValidatedImageStream(ByteArrayInputStream(textBytes), dest),
        )
        assertFalse(dest.exists())

        assertEquals(
            StreamCopyOutcome.Rejected(SharedImageRejectionReason.UNSUPPORTED_IMAGE_FORMAT),
            IncomingSharedImagePolicy.copyValidatedImageStream(ByteArrayInputStream(ByteArray(0)), dest),
        )
        assertFalse(dest.exists())
    }

    @Test
    fun rejectsImageExceedingTenMiBAndCleansPartialTempFile() {
        val dest = File(tempFolder.root, "shared/shared_${UUID.randomUUID()}.img")
        val oversized = ByteArray(IncomingSharedImagePolicy.MAX_IMAGE_BYTES.toInt() + 1).apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xD8.toByte()
            this[2] = 0xFF.toByte()
            this[3] = 0xE0.toByte()
        }

        val outcome = IncomingSharedImagePolicy.copyValidatedImageStream(ByteArrayInputStream(oversized), dest)

        assertEquals(StreamCopyOutcome.Rejected(SharedImageRejectionReason.FILE_TOO_LARGE), outcome)
        assertFalse("oversized partial temp file must be deleted", dest.exists())
    }

    @Test
    fun acceptsValidJpegPngAndWebpStreamsIncludingChunkedPipeReadsAndExactLimit() {
        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x42)
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52)
        val webpBytes = byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(), 0x10, 0x00, 0x00, 0x00, 'W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte(), 0x56, 0x50, 0x38, 0x20)

        // Simulate a 2-byte-at-a-time pipe/memfd stream to verify header probing handles partial reads.
        val jpegDest = File(tempFolder.root, "shared/shared_${UUID.randomUUID()}.img")
        val jpegOutcome = IncomingSharedImagePolicy.copyValidatedImageStream(ChunkedInputStream(jpegBytes, maxChunk = 2), jpegDest)
        assertEquals(StreamCopyOutcome.Copied(ImageMagicFormat.JPEG, jpegBytes.size.toLong()), jpegOutcome)
        assertArrayEquals(jpegBytes, jpegDest.readBytes())

        val pngDest = File(tempFolder.root, "shared/shared_${UUID.randomUUID()}.img")
        val pngOutcome = IncomingSharedImagePolicy.copyValidatedImageStream(ChunkedInputStream(pngBytes, maxChunk = 3), pngDest)
        assertEquals(StreamCopyOutcome.Copied(ImageMagicFormat.PNG, pngBytes.size.toLong()), pngOutcome)
        assertArrayEquals(pngBytes, pngDest.readBytes())

        val webpDest = File(tempFolder.root, "shared/shared_${UUID.randomUUID()}.img")
        val webpOutcome = IncomingSharedImagePolicy.copyValidatedImageStream(ChunkedInputStream(webpBytes, maxChunk = 4), webpDest)
        assertEquals(StreamCopyOutcome.Copied(ImageMagicFormat.WEBP, webpBytes.size.toLong()), webpOutcome)
        assertArrayEquals(webpBytes, webpDest.readBytes())

        // Exact 10 MiB boundary is accepted.
        val exactLimitDest = File(tempFolder.root, "shared/shared_${UUID.randomUUID()}.img")
        val exactLimit = ByteArray(IncomingSharedImagePolicy.MAX_IMAGE_BYTES.toInt()).apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xD8.toByte()
            this[2] = 0xFF.toByte()
        }
        val exactOutcome = IncomingSharedImagePolicy.copyValidatedImageStream(ByteArrayInputStream(exactLimit), exactLimitDest)
        assertEquals(StreamCopyOutcome.Copied(ImageMagicFormat.JPEG, IncomingSharedImagePolicy.MAX_IMAGE_BYTES), exactOutcome)
        assertEquals(IncomingSharedImagePolicy.MAX_IMAGE_BYTES, exactLimitDest.length())
    }

    @Test
    fun managedShareCacheRejectsTraversalAndCleansUpRecursively() {
        val cacheDir = tempFolder.newFolder("cache")
        val sharedDir = File(cacheDir, IncomingSharedImage.SHARED_DIR_NAME).apply { mkdirs() }
        val valid = File(sharedDir, "shared_${UUID.randomUUID()}.img").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
        }
        val outside = File(cacheDir, "shared_${UUID.randomUUID()}.img").apply { writeText("outside") }
        val traversal = File(sharedDir, "../${outside.name}")

        assertTrue(IncomingSharedImage.isManagedShareFile(cacheDir, valid))
        assertNotNull(IncomingSharedImage.resolveExistingManagedShareFile(cacheDir, valid.absolutePath))
        assertFalse(IncomingSharedImage.isManagedShareFile(cacheDir, outside))
        assertFalse(IncomingSharedImage.isManagedShareFile(cacheDir, traversal))
        assertNull(IncomingSharedImage.resolveExistingManagedShareFile(cacheDir, traversal.path))

        assertFalse(IncomingSharedImage.deleteTempFile(cacheDir, outside))
        assertTrue(outside.exists())

        IncomingSharedImage.clearAll(cacheDir)
        assertFalse(sharedDir.exists())
        assertTrue(outside.exists())
    }

    @Test
    fun copyValidatedImageStreamAbortsAndDeletesPartialFileWhenCancelled() {
        val cancelled = AtomicBoolean(false)
        val payload = ByteArray(24 * 1024).apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xD8.toByte()
            this[2] = 0xFF.toByte()
            this[3] = 0xE0.toByte()
        }
        val dest = File(tempFolder.root, "shared/shared_${UUID.randomUUID()}.img")
        val input = object : InputStream() {
            private var pos = 0
            override fun read(): Int = if (pos < payload.size) payload[pos++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= payload.size) return -1
                val count = minOf(len, 4096, payload.size - pos)
                System.arraycopy(payload, pos, b, off, count)
                pos += count
                if (pos > IncomingSharedImagePolicy.HEADER_PROBE_BYTES) {
                    cancelled.set(true)
                }
                return count
            }
        }

        val outcome = IncomingSharedImagePolicy.copyValidatedImageStream(
            input = input,
            destinationFile = dest,
            isCancelled = { cancelled.get() },
        )

        assertEquals(StreamCopyOutcome.Rejected(SharedImageRejectionReason.CANCELLED), outcome)
        assertFalse("partial destination file must be deleted on cancellation", dest.exists())

        val preCancelledDest = File(tempFolder.root, "shared/shared_${UUID.randomUUID()}.img")
        val preCancelledOutcome = IncomingSharedImagePolicy.copyValidatedImageStream(
            input = ByteArrayInputStream(payload),
            destinationFile = preCancelledDest,
            isCancelled = { true },
        )
        assertEquals(StreamCopyOutcome.Rejected(SharedImageRejectionReason.CANCELLED), preCancelledOutcome)
        assertFalse(preCancelledDest.exists())
    }

    @Test
    fun sweepStaleOrphansRemovesOnlyExpiredManagedShareFiles() {
        val cacheDir = tempFolder.newFolder("sweep-cache")
        val sharedDir = File(cacheDir, IncomingSharedImage.SHARED_DIR_NAME).apply { mkdirs() }
        val nowMs = 1_765_000_000_000L

        val stale = File(sharedDir, "shared_${UUID.randomUUID()}.img").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
            setLastModified(nowMs - IncomingSharedImage.ORPHAN_MAX_AGE_MS - 1_000L)
        }
        val fresh = File(sharedDir, "shared_${UUID.randomUUID()}.img").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
            setLastModified(nowMs - 60_000L)
        }
        val unrelated = File(sharedDir, "keep_me.txt").apply {
            writeText("unrelated")
            setLastModified(nowMs - IncomingSharedImage.ORPHAN_MAX_AGE_MS * 2)
        }

        val removed = IncomingSharedImage.sweepStaleOrphans(cacheDir, nowMs = nowMs)

        assertEquals(1, removed)
        assertFalse(stale.exists())
        assertTrue(fresh.exists())
        assertTrue(unrelated.exists())
    }

    private class ChunkedInputStream(
        private val data: ByteArray,
        private val maxChunk: Int,
    ) : InputStream() {
        private var pos = 0

        override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            val count = minOf(len, maxChunk, data.size - pos)
            System.arraycopy(data, pos, b, off, count)
            pos += count
            return count
        }
    }
}
