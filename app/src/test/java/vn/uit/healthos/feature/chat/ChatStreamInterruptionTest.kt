package vn.uit.healthos.feature.chat

import android.content.ContextWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.uit.healthos.core.network.DataEnvelope
import vn.uit.healthos.core.network.SseClient

/** A reply stream that the server closes before sending `done` must end in an error bubble with Retry armed. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatStreamInterruptionTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    private object UnusedApi : ChatApi {
        override suspend fun getOrCreateAiConversation() = DataEnvelope(ConversationDto(id = "conv"))
        override suspend fun getMessages(conversationId: String, before: String?, limit: Int) =
            MessageListResponseDto(data = emptyList(), hasMore = false, nextCursor = null)
        override suspend fun uploadImage(image: MultipartBody.Part, conversationId: String?): DataEnvelope<ChatAttachmentDto> =
            error("unused")
        override suspend fun createReminder(body: QuickReminderCreateBody): DataEnvelope<QuickReminderDto> =
            error("unused")
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** Sends every request to the mock server, whatever base URL the build was given. */
    private fun viewModel(): ChatViewModel {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val target = server.url(chain.request().url.encodedPath)
                chain.proceed(chain.request().newBuilder().url(target).build())
            }
            .build()
        val repository = ChatRepository(UnusedApi, SseClient(client), json)
        repository.rememberSession(
            ChatSession("conv", emptyList(), hasMoreHistory = false, nextCursor = null, syncedAtMs = System.currentTimeMillis()),
        )
        return ChatViewModel(repository, json, ContextWrapper(null))
    }

    private fun sse(vararg frames: Pair<String, String>) = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "text/event-stream")
        .setBody(frames.joinToString(separator = "") { (event, data) -> "event: $event\ndata: $data\n\n" })

    private fun awaitStreamEnd(vm: ChatViewModel) {
        val deadline = System.currentTimeMillis() + 10_000
        while (vm.state.value.isStreaming && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertFalse("stream did not end", vm.state.value.isStreaming)
    }

    @Test
    fun streamClosedWithoutDoneKeepsThePartialReplyAndArmsRetry() {
        server.enqueue(
            sse(
                "start" to """{"assistant_message_id":"m-1"}""",
                "delta" to """{"text":"Bạn nên uống ","seq":1}""",
            ),
        )
        val vm = viewModel()

        vm.sendPrompt("Đau đầu thì làm gì?")
        awaitStreamEnd(vm)

        val state = vm.state.value
        assertTrue(state.retryAvailable)
        val reply = state.messages.last()
        assertFalse(reply.isUser)
        assertTrue(reply.isError)
        assertFalse(reply.isStreaming)
        assertEquals("Bạn nên uống ", reply.content)
    }

    @Test
    fun retryReplacesTheFailedBubbleWithTheCompletedReply() {
        server.enqueue(sse("delta" to """{"text":"Bạn nên ","seq":1}"""))
        server.enqueue(
            sse(
                "start" to """{"assistant_message_id":"m-2"}""",
                "delta" to """{"text":"Bạn nên nghỉ ngơi.","seq":1}""",
                "done" to """{"message_id":"m-2","status":"completed"}""",
            ),
        )
        val vm = viewModel()

        vm.sendPrompt("Đau đầu thì làm gì?")
        awaitStreamEnd(vm)
        assertTrue(vm.state.value.retryAvailable)

        vm.retryLastFailed()
        awaitStreamEnd(vm)

        val state = vm.state.value
        assertFalse(state.retryAvailable)
        val replies = state.messages.filterNot { it.isUser }
        assertEquals(1, replies.size)
        assertEquals("m-2", replies.single().id)
        assertEquals("Bạn nên nghỉ ngơi.", replies.single().content)
        assertFalse(replies.single().isError)
        assertEquals(1, state.messages.count { it.isUser })
    }
}
