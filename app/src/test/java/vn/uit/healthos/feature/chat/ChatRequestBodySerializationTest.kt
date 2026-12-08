package vn.uit.healthos.feature.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ChatRequestBodySerializationTest {

    /** Same configuration as `NetworkModule.provideJson()`; `encodeDefaults` stays false. */
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    private fun encode(body: QuickReminderCreateBody): JsonObject =
        json.parseToJsonElement(json.encodeToString(QuickReminderCreateBody.serializer(), body)).jsonObject

    @Test
    fun quickReminderAlwaysSendsTypeAndRepeat() {
        val encoded = encode(
            QuickReminderCreateBody(type = "medicine", title = "Uống thuốc", time = "08:00", repeat = "once"),
        )

        assertEquals("medicine", encoded["type"]?.jsonPrimitive?.content)
        assertEquals("once", encoded["repeat"]?.jsonPrimitive?.content)
        assertEquals("Uống thuốc", encoded["title"]?.jsonPrimitive?.content)
        assertEquals("08:00", encoded["time"]?.jsonPrimitive?.content)
        assertFalse(encoded.containsKey("note"))
    }

    @Test
    fun sendMessageAlwaysSendsContentTypeAndLocale() {
        val body = SendMessageBody(content = "Xin chào", contentType = "text", clientMessageId = "c-1", locale = "vi")

        val encoded = json.parseToJsonElement(json.encodeToString(SendMessageBody.serializer(), body)).jsonObject

        assertEquals("text", encoded["content_type"]?.jsonPrimitive?.content)
        assertEquals("vi", encoded["locale"]?.jsonPrimitive?.content)
        assertEquals("c-1", encoded["client_message_id"]?.jsonPrimitive?.content)
        assertFalse(encoded.containsKey("attachments"))
        assertFalse(encoded.containsKey("attachment_ids"))
    }

    @Test
    fun sendMessageEncodesAttachmentIdsAndAttachmentsWhenPresent() {
        val attachment = ChatAttachmentDto(
            id = "chat-images/u-1/conv-1/img-1.jpg",
            url = "http://storage.local/medical-docs/chat-images/u-1/conv-1/img-1.jpg",
            name = "meal.jpg",
            size = 1024L,
            mimeType = "image/jpeg",
        )
        val body = SendMessageBody(
            content = "Phân tích hình ảnh này giúp tôi.",
            contentType = "image",
            clientMessageId = "c-2",
            attachments = listOf(attachment),
            attachmentIds = listOf("chat-images/u-1/conv-1/img-1.jpg"),
            locale = "vi",
        )

        val encoded = json.parseToJsonElement(json.encodeToString(SendMessageBody.serializer(), body)).jsonObject

        assertEquals("image", encoded["content_type"]?.jsonPrimitive?.content)
        assertEquals(
            listOf("chat-images/u-1/conv-1/img-1.jpg"),
            encoded["attachment_ids"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        val firstAttachment = encoded["attachments"]!!.jsonArray.first().jsonObject
        assertEquals("chat-images/u-1/conv-1/img-1.jpg", firstAttachment["id"]?.jsonPrimitive?.content)
        assertEquals("image/jpeg", firstAttachment["mime_type"]?.jsonPrimitive?.content)
    }

    @Test
    fun chatAttachmentDecodesWithAndWithoutServerId() {
        val withId = json.decodeFromString(
            ChatAttachmentDto.serializer(),
            """{"id":"att-1","url":"https://example.test/a.png","name":"a.png","size":512,"mime_type":"image/png"}""",
        )
        val legacy = json.decodeFromString(
            ChatAttachmentDto.serializer(),
            """{"url":"https://example.test/b.png","name":"b.png","size":256,"mime_type":"image/png"}""",
        )

        assertEquals("att-1", withId.id)
        assertNull(legacy.id)
    }
}
