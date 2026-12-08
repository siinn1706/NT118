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
    }

    private class FakeSosApi : SosApi {
        var ownerView: EmergencyProfileOwnerViewDto = EmergencyProfileOwnerViewDto()

        override suspend fun getEmergencyProfile() = DataEnvelope(ownerView)
        override suspend fun patchEmergencyProfile(body: EmergencyProfileUpdateBody) = DataEnvelope(ownerView)
        override suspend fun mintToken(body: EmergencyShareTokenCreateBody): DataEnvelope<EmergencyShareTokenWithSecretDto> =
            error("unused")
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
}
