package vn.uit.healthos.core.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import androidx.work.WorkManager
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import vn.uit.healthos.core.data.db.AppDatabase
import vn.uit.healthos.core.data.db.UserDataDao
import vn.uit.healthos.core.data.outbox.OutboxDao
import vn.uit.healthos.core.data.session.EncryptedTokenStore
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.feature.home.DashboardCacheDao
import vn.uit.healthos.feature.hydration.HydrationDao
import vn.uit.healthos.feature.meals.PendingMealDao
import vn.uit.healthos.feature.meds.DoseCacheDao
import vn.uit.healthos.feature.steps.DailyStepDao
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.inject.Singleton

private const val SESSION_DATASTORE_NAME = "session"
private const val KEYSET_NAME = "healthos_keyset"
private const val KEYSET_PREFS = "healthos_keyset_prefs"
private const val MASTER_KEY_ALIAS = "healthos_master_key"
private const val MASTER_KEY_URI = "android-keystore://$MASTER_KEY_ALIAS"
private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val DATA_MODULE_TAG = "DataModule"

private val Context.sessionDataStore: DataStore<Preferences> by preferencesDataStore(name = SESSION_DATASTORE_NAME)

@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    @Provides
    @Singleton
    fun provideAead(@ApplicationContext context: Context): Aead {
        AeadConfig.register()
        return buildAeadWithRecovery(
            build = { buildAead(context) },
            reset = { resetCorruptedKeyset(context) },
        )
    }

    private fun buildAead(context: Context): Aead =
        AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET_NAME, KEYSET_PREFS)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)

    private fun resetCorruptedKeyset(context: Context) {
        runCatching { context.deleteSharedPreferences(KEYSET_PREFS) }
            .onFailure { Log.w(DATA_MODULE_TAG, "Failed to delete corrupted keyset preferences", it) }
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                keyStore.deleteEntry(MASTER_KEY_ALIAS)
            }
        }.onFailure { Log.w(DATA_MODULE_TAG, "Failed to remove master key alias from KeyStore", it) }
        runCatching {
            val sessionFile = context.preferencesDataStoreFile(SESSION_DATASTORE_NAME)
            if (sessionFile.exists()) sessionFile.delete()
        }.onFailure { Log.w(DATA_MODULE_TAG, "Failed to delete unreadable session DataStore file", it) }
    }

    @Provides
    @Singleton
    fun provideTokenStore(@ApplicationContext context: Context, aead: Aead, json: Json): TokenStore =
        EncryptedTokenStore(context.sessionDataStore, aead, json)

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "healthos.db")
            // Versions 1-3 only shipped as development builds and hold no data worth migrating.
            .fallbackToDestructiveMigrationFrom(dropAllTables = true, 1, 2, 3)
            .build()

    @Provides
    fun provideUserDataDao(db: AppDatabase): UserDataDao = db.userDataDao()

    @Provides
    fun provideOutboxDao(db: AppDatabase): OutboxDao = db.outboxDao()

    @Provides
    fun provideDailyStepDao(db: AppDatabase): DailyStepDao = db.dailyStepDao()

    @Provides
    fun provideHydrationDao(db: AppDatabase): HydrationDao = db.hydrationDao()

    @Provides
    fun provideDashboardCacheDao(db: AppDatabase): DashboardCacheDao = db.dashboardCacheDao()

    @Provides
    fun providePendingMealDao(db: AppDatabase): PendingMealDao = db.pendingMealDao()

    @Provides
    fun provideDoseCacheDao(db: AppDatabase): DoseCacheDao = db.doseCacheDao()

    @Provides
    @Singleton
    fun provideWorkManager(@ApplicationContext context: Context): WorkManager = WorkManager.getInstance(context)
}

/**
 * Attempts to initialize Tink's [Aead] primitive; if the backed KeyStore key or SharedPreferences keyset was
 * corrupted (e.g. after backup restore or credential wipe), resets the keyset once and rebuilds cleanly so the
 * app falls back to sign-in instead of crash-looping in `Application.onCreate()`.
 */
internal fun <T> buildAeadWithRecovery(build: () -> T, reset: () -> Unit): T {
    val first = runCatching(build)
    val failure = first.exceptionOrNull() ?: return first.getOrThrow()
    if (failure !is GeneralSecurityException && failure !is IOException) throw failure
    Log.w(DATA_MODULE_TAG, "Encrypted keyset unreadable; resetting and rebuilding once", failure)
    reset()
    return build()
}
