package vn.uit.healthos.feature.safety

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import vn.uit.healthos.feature.profile.EmergencyContactDto
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.safetyDataStore: DataStore<Preferences> by preferencesDataStore(name = "healthos_safety")

data class SafetyLocalState(
    val fallDetectionEnabled: Boolean = false,
    val testModeEnabled: Boolean = false,
    val showCardOnLockScreen: Boolean = false,
    val shareUrl: String? = null,
    val shareUrlExpiresAtMs: Long? = null,
    val cardFullName: String = "",
    val cardBloodType: String = "",
    val cardAllergies: String = "",
    val cardConditions: String = "",
    val cardPrimaryContactName: String = "",
    val cardPrimaryContactPhone: String = "",
)

interface SafetyStore {
    val state: Flow<SafetyLocalState>
    suspend fun cachedContacts(): List<EmergencyContactDto>
    suspend fun qrToken(): StoredQrToken?
    suspend fun setFallDetectionEnabled(enabled: Boolean)
    suspend fun setTestModeEnabled(enabled: Boolean)
    suspend fun setShowCardOnLockScreen(enabled: Boolean)
    suspend fun saveQrToken(token: StoredQrToken)
    suspend fun clearQrToken(rejected: StoredQrToken)
    suspend fun saveCachedCard(card: PublicEmergencyCardDto)
    suspend fun clearCachedCard()
}

@Singleton
class SafetyPreferences @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val json: Json,
) : SafetyStore {
    private val contactsSerializer = ListSerializer(EmergencyContactDto.serializer())
    private val syncPrefs by lazy(LazyThreadSafetyMode.NONE) {
        context.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)
    }

    /** An unreadable store must never block an SOS: it reads as empty. */
    private val prefs: Flow<Preferences> = context.safetyDataStore.data.catch { e ->
        if (e is IOException) {
            Log.w(TAG, "Safety preferences unreadable", e)
            emit(emptyPreferences())
        } else {
            throw e
        }
    }

    override val state: Flow<SafetyLocalState> = prefs.map { values ->
        val showOnLock = values[KEY_SHOW_CARD_ON_LOCK_SCREEN] ?: false
        mirrorShowCardOnLockScreen(showOnLock)
        val expiresAtMs = values[KEY_QR_EXPIRES_AT]
        SafetyLocalState(
            fallDetectionEnabled = values[KEY_FALL_ENABLED] ?: false,
            testModeEnabled = values[KEY_TEST_MODE] ?: false,
            showCardOnLockScreen = showOnLock,
            shareUrl = activeShareUrl(values[KEY_SHARE_URL], expiresAtMs),
            shareUrlExpiresAtMs = expiresAtMs,
            cardFullName = values[KEY_CARD_NAME].orEmpty(),
            cardBloodType = values[KEY_CARD_BLOOD].orEmpty(),
            cardAllergies = values[KEY_CARD_ALLERGIES].orEmpty(),
            cardConditions = values[KEY_CARD_CONDITIONS].orEmpty(),
            cardPrimaryContactName = values[KEY_CARD_ICE_NAME].orEmpty(),
            cardPrimaryContactPhone = values[KEY_CARD_ICE_PHONE].orEmpty(),
        )
    }

    /**
     * Synchronous read of the lock-screen opt-in for [android.app.Activity.onCreate], where WindowManager requires
     * `setShowWhenLocked` / `setTurnScreenOn` before the first window attachment on a cold lock-screen start.
     */
    fun showCardOnLockScreenSync(fallback: Boolean = false): Boolean =
        if (syncPrefs.contains(SYNC_KEY_SHOW_CARD_ON_LOCK_SCREEN)) {
            syncPrefs.getBoolean(SYNC_KEY_SHOW_CARD_ON_LOCK_SCREEN, false)
        } else {
            fallback
        }

    private fun mirrorShowCardOnLockScreen(enabled: Boolean) {
        if (!syncPrefs.contains(SYNC_KEY_SHOW_CARD_ON_LOCK_SCREEN) ||
            syncPrefs.getBoolean(SYNC_KEY_SHOW_CARD_ON_LOCK_SCREEN, false) != enabled
        ) {
            syncPrefs.edit().putBoolean(SYNC_KEY_SHOW_CARD_ON_LOCK_SCREEN, enabled).apply()
        }
    }

    suspend fun current(): SafetyLocalState = state.first()

    /** Every emergency contact last fetched from `GET /users/me`, available offline for SOS SMS. */
    override suspend fun cachedContacts(): List<EmergencyContactDto> {
        val raw = prefs.first()[KEY_CONTACTS] ?: return emptyList()
        return try {
            json.decodeFromString(contactsSerializer, raw)
        } catch (e: SerializationException) {
            Log.w(TAG, "Discarding unreadable contact cache", e)
            emptyList()
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Discarding unreadable contact cache", e)
            emptyList()
        }
    }

    suspend fun cachedUserName(): String = prefs.first()[KEY_USER_NAME].orEmpty()

    /** Replaces the offline SOS cache with the authoritative profile values. */
    suspend fun saveProfileCache(userName: String?, contacts: List<EmergencyContactDto>) {
        context.safetyDataStore.edit { values ->
            values[KEY_CONTACTS] = json.encodeToString(contactsSerializer, contacts)
            if (!userName.isNullOrBlank()) values[KEY_USER_NAME] = userName
        }
    }

    override suspend fun setFallDetectionEnabled(enabled: Boolean) {
        context.safetyDataStore.edit { it[KEY_FALL_ENABLED] = enabled }
    }

    override suspend fun setTestModeEnabled(enabled: Boolean) {
        context.safetyDataStore.edit { it[KEY_TEST_MODE] = enabled }
    }

    override suspend fun setShowCardOnLockScreen(enabled: Boolean) {
        syncPrefs.edit().putBoolean(SYNC_KEY_SHOW_CARD_ON_LOCK_SCREEN, enabled).apply()
        context.safetyDataStore.edit { it[KEY_SHOW_CARD_ON_LOCK_SCREEN] = enabled }
    }

    /** The QR token this device can show again, or null when none was minted here. */
    override suspend fun qrToken(): StoredQrToken? {
        val values = prefs.first()
        val url = values[KEY_SHARE_URL] ?: return null
        return StoredQrToken(id = values[KEY_QR_TOKEN_ID], shareUrl = url, expiresAtMs = values[KEY_QR_EXPIRES_AT])
    }

    override suspend fun saveQrToken(token: StoredQrToken) {
        context.safetyDataStore.edit { values ->
            values[KEY_SHARE_URL] = token.shareUrl
            if (token.id != null) values[KEY_QR_TOKEN_ID] = token.id else values.remove(KEY_QR_TOKEN_ID)
            if (token.expiresAtMs != null) values[KEY_QR_EXPIRES_AT] = token.expiresAtMs else values.remove(KEY_QR_EXPIRES_AT)
        }
    }

    /**
     * Forgets [rejected] once the server no longer accepts it, so neither the card nor an SOS shows a dead link.
     * A token minted after [rejected] was read is kept.
     */
    override suspend fun clearQrToken(rejected: StoredQrToken) {
        context.safetyDataStore.edit { values ->
            if (values[KEY_SHARE_URL] != rejected.shareUrl) return@edit
            values.remove(KEY_SHARE_URL)
            values.remove(KEY_QR_TOKEN_ID)
            values.remove(KEY_QR_EXPIRES_AT)
        }
    }

    override suspend fun saveCachedCard(card: PublicEmergencyCardDto) {
        val ice = card.emergencyContacts.firstOrNull()
        context.safetyDataStore.edit { values ->
            values[KEY_CARD_NAME] = card.fullName.orEmpty()
            values[KEY_CARD_BLOOD] = card.bloodType.orEmpty()
            values[KEY_CARD_ALLERGIES] = card.allergies.joinToString(", ")
            values[KEY_CARD_CONDITIONS] = card.chronicConditions.joinToString(", ")
            values[KEY_CARD_ICE_NAME] = ice?.name.orEmpty()
            values[KEY_CARD_ICE_PHONE] = ice?.phone.orEmpty()
        }
    }

    override suspend fun clearCachedCard() {
        context.safetyDataStore.edit { values ->
            values.remove(KEY_CARD_NAME)
            values.remove(KEY_CARD_BLOOD)
            values.remove(KEY_CARD_ALLERGIES)
            values.remove(KEY_CARD_CONDITIONS)
            values.remove(KEY_CARD_ICE_NAME)
            values.remove(KEY_CARD_ICE_PHONE)
        }
    }

    /** Drops every per-user value (settings, card, contact cache). */
    suspend fun clearUserData() {
        syncPrefs.edit().clear().apply()
        context.safetyDataStore.edit { it.clear() }
    }

    private companion object {
        const val TAG = "SafetyPreferences"
        const val SYNC_PREFS_NAME = "healthos_safety_sync"
        const val SYNC_KEY_SHOW_CARD_ON_LOCK_SCREEN = "show_card_on_lock_screen"
        val KEY_FALL_ENABLED = booleanPreferencesKey("fall_enabled")
        val KEY_TEST_MODE = booleanPreferencesKey("test_mode")
        val KEY_SHOW_CARD_ON_LOCK_SCREEN = booleanPreferencesKey("show_card_on_lock_screen")
        val KEY_SHARE_URL = stringPreferencesKey("share_url")
        val KEY_QR_TOKEN_ID = stringPreferencesKey("qr_token_id")
        val KEY_QR_EXPIRES_AT = longPreferencesKey("qr_token_expires_at")
        val KEY_CARD_NAME = stringPreferencesKey("card_name")
        val KEY_CARD_BLOOD = stringPreferencesKey("card_blood")
        val KEY_CARD_ALLERGIES = stringPreferencesKey("card_allergies")
        val KEY_CARD_CONDITIONS = stringPreferencesKey("card_conditions")
        val KEY_CARD_ICE_NAME = stringPreferencesKey("card_ice_name")
        val KEY_CARD_ICE_PHONE = stringPreferencesKey("card_ice_phone")
        val KEY_CONTACTS = stringPreferencesKey("sos_contacts_json")
        val KEY_USER_NAME = stringPreferencesKey("sos_user_name")
    }
}

/** Hides a locally cached QR share URL as soon as its expiry timestamp passes, even when offline. */
internal fun activeShareUrl(
    shareUrl: String?,
    expiresAtMs: Long?,
    nowMs: Long = System.currentTimeMillis(),
): String? {
    if (shareUrl.isNullOrBlank()) return null
    if (expiresAtMs != null && expiresAtMs <= nowMs) return null
    return shareUrl
}
