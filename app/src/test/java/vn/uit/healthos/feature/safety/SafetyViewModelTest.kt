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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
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

        override suspend fun getEmergencyProfile() = DataEnvelope(ownerView)
        override suspend fun patchEmergencyProfile(body: EmergencyProfileUpdateBody) = DataEnvelope(patchHandler(body))
        override suspend fun mintToken(body: EmergencyShareTokenCreateBody) = mintHandler(body)
        override suspend fun listTokens() = DataEnvelope(emptyList<EmergencyShareTokenDto>())
        override suspend fun revokeToken(tokenId: String) = DataEnvelope(emptyList<EmergencyShareTokenDto>())
        override suspend fun sendSosEmail(body: SosEmailRequestBody) = DataEnvelope(SosEmailResultDto())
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
}
