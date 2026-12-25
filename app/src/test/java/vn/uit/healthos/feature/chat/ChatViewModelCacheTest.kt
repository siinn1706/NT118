package vn.uit.healthos.feature.chat

import android.content.ContextWrapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import vn.uit.healthos.core.data.db.FRESHNESS_WINDOW_MS
import vn.uit.healthos.core.network.DataEnvelope
import vn.uit.healthos.core.network.SseClient
import java.io.File
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** Serves the newest page of the conversation; [gate] holds the page back until the test releases it. */
    private class FakeChatApi : ChatApi {
        var pages = 0
        var latest: List<ChatMessageDto> = emptyList()
        var gate = CompletableDeferred<Unit>().apply { complete(Unit) }
        var uploadGate = CompletableDeferred<Unit>().apply { complete(Unit) }
        val uploadedConversationIds = mutableListOf<String?>()
        val createdReminders = mutableListOf<QuickReminderCreateBody>()

        override suspend fun getOrCreateAiConversation() = DataEnvelope(ConversationDto(id = "conv"))

        override suspend fun getMessages(conversationId: String, before: String?, limit: Int): MessageListResponseDto {
            pages++
            gate.await()
            // The server pages newest first.
            return MessageListResponseDto(data = latest.reversed(), hasMore = true, nextCursor = "newest-cursor")
        }

        override suspend fun uploadImage(image: MultipartBody.Part, conversationId: String?): DataEnvelope<ChatAttachmentDto> {
            uploadedConversationIds += conversationId
            uploadGate.await()
            return DataEnvelope(
                ChatAttachmentDto(
                    id = "att-${uploadedConversationIds.size}",
                    url = "/v1/chat/attachments/att-${uploadedConversationIds.size}",
                    name = "shared.jpg",
                    size = 4L,
                    mimeType = "image/jpeg",
                ),
            )
        }

        override suspend fun createReminder(body: QuickReminderCreateBody): DataEnvelope<QuickReminderDto> {
            createdReminders += body
            return DataEnvelope(QuickReminderDto(id = "rem-1", title = body.title, time = body.time))
        }
    }

    private val api = FakeChatApi()
    private val json = Json { ignoreUnknownKeys = true }
    private val repository = ChatRepository(api, SseClient(OkHttpClient()), json)

    private fun dto(id: String, user: Boolean = false) =
        ChatMessageDto(id = id, conversationId = "conv", senderKind = if (user) "user" else "assistant", content = id)

    private fun ui(id: String, user: Boolean = false) = ChatMessageUi(id = id, isUser = user, content = id)

    private fun viewModel() = ChatViewModel(repository, json, ContextWrapper(null))

    @Test
    fun `a new chat screen opens on the conversation kept in memory without loading`() = runTest {
        repository.rememberSession(
            ChatSession("conv", listOf(ui("q", user = true), ui("a")), hasMoreHistory = false, nextCursor = null, syncedAtMs = System.currentTimeMillis()),
        )

        val vm = viewModel()
        assertEquals(listOf("q", "a"), vm.state.value.messages.map { it.id })
        assertFalse(vm.state.value.loading)

        vm.onVisible()
        advanceUntilIdle()
        assertEquals("a fresh conversation is not refetched on a tab switch", 0, api.pages)
    }

    @Test
    fun `a stale conversation reloads in the background and keeps older history the reader loaded`() = runTest {
        repository.rememberSession(
            ChatSession(
                conversationId = "conv",
                messages = listOf(ui("old"), ui("q", user = true), ui("a")),
                hasMoreHistory = true,
                nextCursor = "older-cursor",
                syncedAtMs = System.currentTimeMillis() - FRESHNESS_WINDOW_MS - 1,
            ),
        )
        api.latest = listOf(dto("q", user = true), dto("a"), dto("from-web"))
        api.gate = CompletableDeferred()

        val vm = viewModel()
        vm.onVisible()
        runCurrent()

        assertTrue(vm.state.value.loading)
        assertEquals("cached messages stay while reloading", 3, vm.state.value.messages.size)

        api.gate.complete(Unit)
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals(listOf("old", "q", "a", "from-web"), state.messages.map { it.id })
        assertEquals("older-cursor", state.nextCursor)
        assertFalse(state.loading)
        assertEquals(state.messages, repository.session.value?.messages)
    }

    @Test
    fun `the first ever visit loads with placeholders and remembers the conversation`() = runTest {
        api.latest = listOf(dto("hello"))

        val vm = viewModel()
        assertTrue(vm.state.value.loading)
        assertTrue(vm.state.value.messages.isEmpty())

        advanceUntilIdle()

        assertEquals(listOf("hello"), vm.state.value.messages.map { it.id })
        assertEquals(listOf("hello"), repository.session.value?.messages?.map { it.id })
        assertEquals(1, api.pages)

        // The tab is shown again right away: nothing more to fetch.
        vm.onVisible()
        advanceUntilIdle()
        assertEquals(1, api.pages)
    }

    @Test
    fun `a reply the server could not finish is still marked failed after a reload`() = runTest {
        api.latest = listOf(dto("question", user = true), dto("apology").copy(status = "failed"), dto("answer"))

        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(listOf(false, true, false), vm.state.value.messages.map { it.isError })
    }

    @Test
    fun `the newest page replaces the list unless it overlaps what is shown`() {
        val shown = listOf(ui("a"), ui("b"))

        assertEquals(listOf(ui("x"), ui("y")), mergeLatestPage(shown, listOf(ui("x"), ui("y"))))
        assertEquals(listOf(ui("a"), ui("b"), ui("c")), mergeLatestPage(shown, listOf(ui("b"), ui("c"))))
    }

    @Test
    fun `quick reminder validates HHmm inline and arms the alarm of every reminder type`() = runTest {
        repository.rememberSession(
            ChatSession("conv", emptyList(), hasMoreHistory = false, nextCursor = null, syncedAtMs = System.currentTimeMillis()),
        )
        var medsRefreshes = 0
        val vm = ChatViewModel(repository, json, ContextWrapper(null)) { medsRefreshes++ }

        assertTrue(isValidReminderTime("08:30"))
        assertTrue(isValidReminderTime("00:00"))
        assertTrue(isValidReminderTime("23:59"))
        assertFalse(isValidReminderTime("24:00"))
        assertFalse(isValidReminderTime("8:30"))
        assertFalse(isValidReminderTime("invalid"))

        vm.updateReminderDraft(ReminderDraftUi(title = "Uống thuốc", time = "25:99", type = "medicine"))
        vm.saveQuickReminder()
        advanceUntilIdle()
        assertNotNull(vm.state.value.reminderDraft?.errorMessage)
        assertEquals(0, api.createdReminders.size)
        assertEquals(0, medsRefreshes)

        vm.updateReminderDraft(ReminderDraftUi(title = "Đi bộ", time = "18:00", type = "exercise"))
        vm.saveQuickReminder()
        advanceUntilIdle()
        assertNull(vm.state.value.reminderDraft)
        assertEquals(1, api.createdReminders.size)
        assertEquals(1, medsRefreshes)

        vm.updateReminderDraft(ReminderDraftUi(title = "Metformin", time = "08:00", type = "medicine"))
        vm.saveQuickReminder()
        advanceUntilIdle()
        assertNull(vm.state.value.reminderDraft)
        assertEquals(2, api.createdReminders.size)
        assertEquals(2, medsRefreshes)
        assertEquals(setOf(ZoneId.systemDefault().id), api.createdReminders.mapTo(HashSet()) { it.tzid })
    }

    @Test
    fun `voice output locale matches ChatLocale`() {
        assertEquals(Locale.forLanguageTag("vi-VN"), VoiceOutput.ttsLocaleFor(Locale.forLanguageTag("vi-VN")))
        assertEquals(Locale.US, VoiceOutput.ttsLocaleFor(Locale.UK))
        assertEquals(Locale.US, VoiceOutput.ttsLocaleFor(Locale.JAPAN))
    }

    @Test
    fun `shared image queues until conversationId resolves and deletes temp file only after upload completes`() = runTest {
        api.gate = CompletableDeferred()
        api.uploadGate = CompletableDeferred()
        val sharedFile = File(tempFolder.root, "shared_${UUID.randomUUID()}.img").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
        }
        val vm = ChatViewModel(
            repository = repository,
            json = json,
            appContext = ContextWrapper(null),
            downscaleManagedShareFile = { _, file -> file.readBytes() },
            resolveManagedShareFile = { _, path -> File(path).takeIf(File::exists) },
            deleteManagedShareFile = { _, file -> file.delete() },
            ioDispatcher = dispatcher,
        )

        // Cold start: conversationId is still null while loadConversation() awaits api.gate.
        runCurrent()
        assertNull(vm.state.value.conversationId)

        vm.enqueueSharedImage(sharedFile.absolutePath)
        runCurrent()
        assertEquals("upload must wait for conversationId", 0, api.uploadedConversationIds.size)
        assertTrue("temp file must remain on disk while queued", sharedFile.exists())

        // Conversation finishes loading -> queued shared image starts uploading, temp file still alive mid-upload.
        api.gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("conv"), api.uploadedConversationIds)
        assertTrue(vm.state.value.uploadingImage)
        assertTrue("temp file must remain until upload completes", sharedFile.exists())

        // Upload finishes -> attachment appears with server-URL preview and temp file is deleted.
        api.uploadGate.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.uploadingImage)
        assertEquals(1, vm.state.value.pendingAttachments.size)
        assertNull(vm.state.value.pendingAttachments.single().previewUri)
        assertFalse("temp file must be deleted after upload completes", sharedFile.exists())
    }
}
