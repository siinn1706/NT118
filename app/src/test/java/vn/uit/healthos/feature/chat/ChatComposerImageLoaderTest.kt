package vn.uit.healthos.feature.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatComposerImageLoaderTest {

    private val baseUrl = "https://api.healthos.vn/"

    @Test
    fun usesAuthenticatedImageLoaderWhenLocalPreviewIsAbsentForChatAttachment() {
        assertTrue(
            shouldUseAuthenticatedComposerImageLoader(
                hasLocalPreview = false,
                rawUrl = "/v1/conversations/conv-1/attachments/att-1/file",
                baseUrl = baseUrl,
            ),
        )
        assertTrue(
            shouldUseAuthenticatedComposerImageLoader(
                hasLocalPreview = false,
                rawUrl = "https://api.healthos.vn/v1/conversations/conv-1/attachments/att-1/file",
                baseUrl = baseUrl,
            ),
        )
    }

    @Test
    fun skipsAuthenticatedImageLoaderWhenLocalPreviewExistsOrUrlIsUntrusted() {
        assertFalse(
            shouldUseAuthenticatedComposerImageLoader(
                hasLocalPreview = true,
                rawUrl = "/v1/conversations/conv-1/attachments/att-1/file",
                baseUrl = baseUrl,
            ),
        )
        assertFalse(
            shouldUseAuthenticatedComposerImageLoader(
                hasLocalPreview = false,
                rawUrl = "https://evil.example.com/v1/conversations/conv-1/attachments/att-1/file",
                baseUrl = baseUrl,
            ),
        )
    }
}
