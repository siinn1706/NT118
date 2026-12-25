package vn.uit.healthos.feature.safety

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import vn.uit.healthos.core.network.DataEnvelope
import vn.uit.healthos.feature.profile.EmergencyContactDto

@OptIn(ExperimentalCoroutinesApi::class)
class SafetyViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private class FakeSafetyStore(
        initial: SafetyLocalState = SafetyLocalState(),
    ) : SafetyStore {
        private val _state = MutableStateFlow(initial)
        override val state: StateFlow<SafetyLocalState> = _state.asStateFlow()
        var contacts: List<EmergencyContactDto> = emptyList()
        var storedToken: StoredQrToken? = null

        override suspend fun cachedContacts(): List<EmergencyContactDto> = contacts
        override suspend fun qrToken(): StoredQrToken? = storedToken
        override suspend fun setFallDetectionEnabled(enabled: Boolean) {
            _state.update { it.copy(fallDetectionEnabled = enabled) }
        }
        override suspend fun setTestModeEnabled(enabled: Boolean) {
            _state.update { it.copy(testModeEnabled = enabled) }
        }
        override suspend fun setShowCardOnLockScreen(enabled: Boolean) {
            _state.update { it.copy(showCardOnLockScreen = enabled) }
        }
        override suspend fun saveQrToken(token: StoredQrToken) {
            storedToken = token
            _state.update { it.copy(shareUrl = token.shareUrl) }
        }
        override suspend fun clearQrToken(rejected: StoredQrToken) {
            if (storedToken?.shareUrl == rejected.shareUrl) {
                storedToken = null
                _state.update { it.copy(shareUrl = null) }
            }
        }
        override suspend fun saveCachedCard(card: PublicEmergencyCardDto) {
            val ice = card.emergencyContacts.firstOrNull()
            _state.update {
                it.copy(
                    cardFullName = card.fullName.orEmpty(),
                    cardBloodType = card.bloodType.orEmpty(),
                    cardAllergies = card.allergies.joinToString(", "),
                    cardConditions = card.chronicConditions.joinToString(", "),
                    cardPrimaryContactName = ice?.name.orEmpty(),
                    cardPrimaryContactPhone = ice?.phone.orEmpty(),
                )
            }
        }
        override suspend fun clearCachedCard() {
            _state.update {
                it.copy(
                    cardFullName = "",
                    cardBloodType = "",
                    cardAllergies = "",
                    cardConditions = "",
                    cardPrimaryContactName = "",
                    cardPrimaryContactPhone = "",
                )
            }
        }
    }

    private class FakeSosApi : SosApi {
        var ownerView: EmergencyProfileOwnerViewDto = EmergencyProfileOwnerViewDto()
        var patchHandler: (EmergencyProfileUpdateBody) -> EmergencyProfileOwnerViewDto = { body ->
            ownerView.copy(isPublished = body.isPublished ?: ownerView.isPublished)
        }
        var mintHandler: (EmergencyShareTokenCreateBody) -> DataEnvelope<EmergencyShareTokenWithSecretDto> = {
            error("unused")
        }
        var revokeHandler: (String) -> DataEnvelope<List<EmergencyShareTokenDto>> = {
            DataEnvelope(emptyList())
        }

        override suspend fun getEmergencyProfile() = DataEnvelope(ownerView)
        override suspend fun patchEmergencyProfile(body: EmergencyProfileUpdateBody) = DataEnvelope(patchHandler(body))
        override suspend fun mintToken(body: EmergencyShareTokenCreateBody) = mintHandler(body)
        override suspend fun listTokens() = DataEnvelope(emptyList<EmergencyShareTokenDto>())
        override suspend fun revokeToken(tokenId: String) = revokeHandler(tokenId)
        override suspend fun sendSosEmail(body: SosEmailRequestBody) = DataEnvelope(SosEmailResultDto())
        override suspend fun getSosDelivery(eventId: String): DataEnvelope<SosDeliveryReportDto> = error("unused")
    }

    private fun httpConflict(code: String, message: String, detailsJson: String = "null"): HttpException {
        val body = """{"error":{"code":"$code","message":"$message","details":$detailsJson}}"""
            .toResponseBody("application/json".toMediaType())
        return HttpException(Response.error<Any>(409, body))
    }

    @Test
    fun `lock-screen emergency card defaults to off`() = runTest {
        val store = FakeSafetyStore()
        val vm = SafetyViewModel(
            sosApi = FakeSosApi(),
            fetchContacts = { emptyList() },
            safetyStore = store,
            isSosActive = { false },
            json = json,
            nowMs = { 1_000L },
        )
        advanceUntilIdle()

        assertFalse(SafetyLocalState().showCardOnLockScreen)
        assertFalse(vm.state.value.local.showCardOnLockScreen)
    }

    @Test
    fun `toggleShowCardOnLockScreen updates local preference state`() = runTest {
        val store = FakeSafetyStore()
        val vm = SafetyViewModel(
            sosApi = FakeSosApi(),
            fetchContacts = { emptyList() },
            safetyStore = store,
            isSosActive = { false },
            json = json,
            nowMs = { 1_000L },
        )
        advanceUntilIdle()

        vm.toggleShowCardOnLockScreen(true)
        advanceUntilIdle()
        assertTrue(vm.state.value.local.showCardOnLockScreen)

        vm.toggleShowCardOnLockScreen(false)
        advanceUntilIdle()
        assertFalse(vm.state.value.local.showCardOnLockScreen)
    }

    @Test
    fun `unpublished card is not cached and clears any previously cached card`() = runTest {
        val sampleCard = PublicEmergencyCardDto(
            fullName = "Nguyen Van A",
            bloodType = "O+",
            allergies = listOf("Penicillin"),
            chronicConditions = listOf("Asthma"),
            emergencyContacts = listOf(PublicEmergencyContactDto(name = "Lan", phone = "0901234567")),
        )
        val store = FakeSafetyStore(
            SafetyLocalState(
                cardFullName = "Old Name",
                cardBloodType = "A+",
                cardAllergies = "Dust",
                cardConditions = "Diabetes",
                cardPrimaryContactName = "Old",
                cardPrimaryContactPhone = "0999",
            ),
        )
        val api = FakeSosApi().apply {
            ownerView = EmergencyProfileOwnerViewDto(isPublished = false, card = sampleCard)
        }
        val vm = SafetyViewModel(
            sosApi = api,
            fetchContacts = { emptyList() },
            safetyStore = store,
            isSosActive = { false },
            json = json,
            nowMs = { 1_000L },
        )
        advanceUntilIdle()

        assertEquals("", vm.state.value.local.cardFullName)
        assertEquals("", vm.state.value.local.cardBloodType)
        assertEquals("", vm.state.value.local.cardAllergies)
        assertEquals("", vm.state.value.local.cardConditions)
        assertEquals("", vm.state.value.local.cardPrimaryContactName)
        assertEquals("", vm.state.value.local.cardPrimaryContactPhone)
    }

    @Test
    fun `published card is cached and cleared once unpublished`() = runTest {
        val sampleCard = PublicEmergencyCardDto(
            fullName = "Nguyen Van A",
            bloodType = "O+",
            allergies = listOf("Penicillin"),
            chronicConditions = listOf("Asthma"),
            emergencyContacts = listOf(PublicEmergencyContactDto(name = "Lan", phone = "0901234567")),
        )
        val store = FakeSafetyStore()
        val api = FakeSosApi().apply {
            ownerView = EmergencyProfileOwnerViewDto(isPublished = true, card = sampleCard)
        }
        val vm = SafetyViewModel(
            sosApi = api,
            fetchContacts = { emptyList() },
            safetyStore = store,
            isSosActive = { false },
            json = json,
            nowMs = { 1_000L },
        )
        advanceUntilIdle()

        assertEquals("Nguyen Van A", vm.state.value.local.cardFullName)
        assertEquals("O+", vm.state.value.local.cardBloodType)
        assertEquals("Penicillin", vm.state.value.local.cardAllergies)
        assertEquals("Asthma", vm.state.value.local.cardConditions)
        assertEquals("Lan", vm.state.value.local.cardPrimaryContactName)
        assertEquals("0901234567", vm.state.value.local.cardPrimaryContactPhone)

        api.ownerView = api.ownerView.copy(isPublished = false)
        vm.refresh()
        advanceUntilIdle()

        assertEquals("", vm.state.value.local.cardFullName)
        assertEquals("", vm.state.value.local.cardBloodType)
        assertEquals("", vm.state.value.local.cardPrimaryContactPhone)
    }

    @Test
    fun `publishing during QR mint caches the newly published card`() = runTest {
        val sampleCard = PublicEmergencyCardDto(
            fullName = "Nguyen Van A",
            bloodType = "B+",
            emergencyContacts = listOf(PublicEmergencyContactDto(name = "Minh", phone = "0911222333")),
        )
        val store = FakeSafetyStore()
        val api = FakeSosApi().apply {
            ownerView = EmergencyProfileOwnerViewDto(isPublished = false, card = sampleCard)
            patchHandler = { body ->
                ownerView.copy(isPublished = body.isPublished ?: false)
            }
            mintHandler = {
                DataEnvelope(
                    EmergencyShareTokenWithSecretDto(
                        tokenMeta = EmergencyShareTokenDto(id = "t1", label = QrTokenPolicy.APP_TOKEN_LABEL),
                        token = "secret",
                        shareUrl = "https://healthos.example/e/secret",
                    ),
                )
            }
        }
        val vm = SafetyViewModel(
            sosApi = api,
            fetchContacts = { emptyList() },
            safetyStore = store,
            isSosActive = { false },
            json = json,
            nowMs = { 1_000L },
        )
        advanceUntilIdle()
        assertEquals("", vm.state.value.local.cardFullName)

        vm.ensureEmergencyQrToken()
        advanceUntilIdle()

        assertTrue(vm.state.value.isPublished)
        assertEquals("Nguyen Van A", vm.state.value.local.cardFullName)
        assertEquals("B+", vm.state.value.local.cardBloodType)
        assertEquals("0911222333", vm.state.value.local.cardPrimaryContactPhone)
    }

    @Test
    fun `minting with incomplete profile asks user first and only sends true on confirmation`() = runTest {
        val store = FakeSafetyStore()
        val mintAcks = mutableListOf<Boolean>()
        val api = FakeSosApi().apply {
            ownerView = EmergencyProfileOwnerViewDto(
                isPublished = true,
                completenessScore = 25,
                missingCriticalFields = listOf("blood_type", "allergies"),
            )
            mintHandler = { body ->
                mintAcks += body.acknowledgeLowCompleteness
                if (!body.acknowledgeLowCompleteness) {
                    throw httpConflict(
                        code = "INSUFFICIENT_PROFILE",
                        message = "Profile incomplete",
                        detailsJson = """{"completeness_score":25,"missing_critical_fields":["emergency_contacts","blood_type"]}""",
                    )
                }
                DataEnvelope(
                    EmergencyShareTokenWithSecretDto(
                        tokenMeta = EmergencyShareTokenDto(id = "t-ack", label = QrTokenPolicy.APP_TOKEN_LABEL),
                        token = "secret",
                        shareUrl = "https://healthos.example/e/ack",
                    ),
                )
            }
        }
        val vm = SafetyViewModel(
            sosApi = api,
            fetchContacts = { emptyList() },
            safetyStore = store,
            isSosActive = { false },
            json = json,
            nowMs = { 1_000L },
        )
        advanceUntilIdle()

        vm.ensureEmergencyQrToken()
        advanceUntilIdle()

        assertEquals(listOf(false), mintAcks)
        assertFalse(vm.state.value.mintingToken)
        assertNull(vm.state.value.error)
        assertEquals(listOf("emergency_contacts", "blood_type"), vm.state.value.incompleteProfilePrompt?.missingFields)
        assertNull(vm.state.value.local.shareUrl)

        vm.confirmMintWithIncompleteProfile()
        advanceUntilIdle()

        assertEquals(listOf(false, true), mintAcks)
        assertNull(vm.state.value.incompleteProfilePrompt)
        assertEquals("https://healthos.example/e/ack", vm.state.value.local.shareUrl)
        assertEquals(1, vm.state.value.activeTokenCount)
    }

    @Test
    fun `dismissing incomplete profile prompt does not mint a token`() = runTest {
        val store = FakeSafetyStore()
        val mintAcks = mutableListOf<Boolean>()
        val api = FakeSosApi().apply {
            ownerView = EmergencyProfileOwnerViewDto(isPublished = true, completenessScore = 25)
            mintHandler = { body ->
                mintAcks += body.acknowledgeLowCompleteness
                throw httpConflict(
                    code = "INSUFFICIENT_PROFILE",
                    message = "Profile incomplete",
                    detailsJson = """{"missing_critical_fields":["allergies"]}""",
                )
            }
        }
        val vm = SafetyViewModel(
            sosApi = api,
            fetchContacts = { emptyList() },
            safetyStore = store,
            isSosActive = { false },
            json = json,
            nowMs = { 1_000L },
        )
        advanceUntilIdle()

        vm.ensureEmergencyQrToken()
        advanceUntilIdle()
        assertNotNull(vm.state.value.incompleteProfilePrompt)

        vm.dismissIncompleteProfilePrompt()
        advanceUntilIdle()

        assertNull(vm.state.value.incompleteProfilePrompt)
        assertEquals(listOf(false), mintAcks)
        assertNull(vm.state.value.local.shareUrl)
    }

    @Test
    fun `complete profile mints on initial false request without prompting`() = runTest {
        val store = FakeSafetyStore()
        val mintAcks = mutableListOf<Boolean>()
        val api = FakeSosApi().apply {
            ownerView = EmergencyProfileOwnerViewDto(isPublished = true, completenessScore = 100)
            mintHandler = { body ->
                mintAcks += body.acknowledgeLowCompleteness
                DataEnvelope(
                    EmergencyShareTokenWithSecretDto(
                        tokenMeta = EmergencyShareTokenDto(id = "t-full", label = QrTokenPolicy.APP_TOKEN_LABEL),
                        token = "secret",
                        shareUrl = "https://healthos.example/e/full",
                    ),
                )
            }
        }
        val vm = SafetyViewModel(
            sosApi = api,
            fetchContacts = { emptyList() },
            safetyStore = store,
            isSosActive = { false },
            json = json,
            nowMs = { 1_000L },
        )
        advanceUntilIdle()

        vm.ensureEmergencyQrToken()
        advanceUntilIdle()

        assertEquals(listOf(false), mintAcks)
        assertNull(vm.state.value.incompleteProfilePrompt)
        assertEquals("https://healthos.example/e/full", vm.state.value.local.shareUrl)
    }

    @Test
    fun `token cap hit during confirmed mint revokes oldest app token and retries with true`() = runTest {
        val store = FakeSafetyStore()
        val mintAcks = mutableListOf<Boolean>()
        val revokedIds = mutableListOf<String>()
        var attempts = 0
        val api = FakeSosApi().apply {
            ownerView = EmergencyProfileOwnerViewDto(
                isPublished = true,
                completenessScore = 20,
                activeTokenCount = 5,
                tokens = listOf(
                    EmergencyShareTokenDto(id = "old-app", label = QrTokenPolicy.APP_TOKEN_LABEL, createdAt = "2026-10-01T00:00:00Z"),
                    EmergencyShareTokenDto(id = "new-app", label = QrTokenPolicy.APP_TOKEN_LABEL, createdAt = "2026-11-01T00:00:00Z"),
                ),
            )
            mintHandler = { body ->
                mintAcks += body.acknowledgeLowCompleteness
                attempts++
                when (attempts) {
                    1 -> throw httpConflict("INSUFFICIENT_PROFILE", "Profile incomplete", """{"missing_critical_fields":["blood_type"]}""")
                    2 -> throw httpConflict("TOO_MANY_ACTIVE_TOKENS", "Too many tokens")
                    else -> DataEnvelope(
                        EmergencyShareTokenWithSecretDto(
                            tokenMeta = EmergencyShareTokenDto(id = "t-retry", label = QrTokenPolicy.APP_TOKEN_LABEL),
                            token = "secret",
                            shareUrl = "https://healthos.example/e/retry",
                        ),
                    )
                }
            }
            revokeHandler = { id ->
                revokedIds += id
                DataEnvelope(
                    listOf(EmergencyShareTokenDto(id = "new-app", label = QrTokenPolicy.APP_TOKEN_LABEL, isActive = true)),
                )
            }
        }
        val vm = SafetyViewModel(
            sosApi = api,
            fetchContacts = { emptyList() },
            safetyStore = store,
            isSosActive = { false },
            json = json,
            nowMs = { 1_000L },
        )
        advanceUntilIdle()

        vm.ensureEmergencyQrToken()
        advanceUntilIdle()
        assertNotNull(vm.state.value.incompleteProfilePrompt)

        vm.confirmMintWithIncompleteProfile()
        advanceUntilIdle()

        assertEquals(listOf(false, true, true), mintAcks)
        assertEquals(listOf("old-app"), revokedIds)
        assertEquals(2, vm.state.value.activeTokenCount)
        assertEquals("https://healthos.example/e/retry", vm.state.value.local.shareUrl)
    }
}
