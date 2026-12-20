package vn.uit.healthos.feature.ppg

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import vn.uit.healthos.core.data.outbox.OutboxFlusher
import vn.uit.healthos.core.data.outbox.OutboxRepository
import vn.uit.healthos.core.data.session.UserDataCleanup
import vn.uit.healthos.feature.healthconnect.HealthConnectHub
import vn.uit.healthos.feature.steps.MetricIngestPayload
import vn.uit.healthos.feature.steps.OUTBOX_TYPE_METRIC_INGEST
import vn.uit.healthos.feature.widget.WidgetKind
import vn.uit.healthos.feature.widget.WidgetUpdater
import java.io.IOException
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private val Context.ppgDataStore: DataStore<Preferences> by preferencesDataStore(name = "healthos_ppg")

/** Latest verified camera PPG reading persisted on device without mutating DashboardCacheEntity.updatedAtMs. */
data class LatestPpgReading(
    val bpm: Int,
    val measuredAtMs: Long,
)

@Singleton
class PpgRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val outboxRepository: OutboxRepository,
    private val outboxFlusher: OutboxFlusher,
    private val widgetUpdater: WidgetUpdater,
    private val healthConnectHub: HealthConnectHub,
) {
    private val store: DataStore<Preferences> get() = context.ppgDataStore

    fun observeLatestHeartRate(): Flow<LatestPpgReading?> = store.data
        .catch { e ->
            if (e is IOException) {
                Log.w(TAG, "PPG DataStore unreadable", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs ->
            val bpm = prefs[KEY_LATEST_BPM]
            val measuredAt = prefs[KEY_LATEST_MEASURED_AT_MS]
            if (bpm != null && measuredAt != null) LatestPpgReading(bpm = bpm, measuredAtMs = measuredAt) else null
        }
        .distinctUntilChanged()

    /**
     * Persists a verified camera PPG heart-rate reading into the dedicated PPG DataStore, enqueues it into
     * the metric ingest outbox, refreshes dashboard-dependent widgets, and attempts a bounded online flush.
     * Never writes to `DashboardCacheEntity` so `updatedAtMs` day-filtering stays intact.
     */
    suspend fun saveHeartRate(bpm: Int, measuredAtMs: Long) {
        val safeBpm = bpm.coerceIn(30, 220)
        store.edit { prefs ->
            prefs[KEY_LATEST_BPM] = safeBpm
            prefs[KEY_LATEST_MEASURED_AT_MS] = measuredAtMs
        }
        outboxRepository.enqueue(
            type = OUTBOX_TYPE_METRIC_INGEST,
            payload = MetricIngestPayload(
                externalIdPrefix = "ppg-$measuredAtMs-${UUID.randomUUID().toString().take(8)}",
                metricType = "heart_rate",
                value = safeBpm.toDouble(),
                unit = "bpm",
                recordedAtIso = Instant.ofEpochMilli(measuredAtMs).toString(),
                versionMs = measuredAtMs,
                sourceApp = "camera_ppg",
            ),
            serializer = MetricIngestPayload.serializer(),
        )
        widgetUpdater.update(WidgetKind.DASHBOARD_DEPENDENT)
        // Best-effort non-blocking write-back to Health Connect when the active account opted in.
        runCatching { healthConnectHub.writeHeartRate(safeBpm, measuredAtMs) }
            .onFailure { if (it is CancellationException) throw it }
        if (isOnline()) {
            try {
                withTimeoutOrNull(IMMEDIATE_FLUSH_TIMEOUT_MS) {
                    outboxFlusher.flush(OUTBOX_TYPE_METRIC_INGEST)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Immediate PPG outbox flush failed; worker stays fallback", e)
            }
        }
    }

    internal suspend fun clear() {
        store.edit { it.clear() }
    }

    private fun isOnline(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val capabilities = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private companion object {
        const val TAG = "PpgRepository"
        const val IMMEDIATE_FLUSH_TIMEOUT_MS = 5_000L
        val KEY_LATEST_BPM = intPreferencesKey("latest_bpm")
        val KEY_LATEST_MEASURED_AT_MS = longPreferencesKey("latest_measured_at_ms")
    }
}

@Module
@InstallIn(SingletonComponent::class)
object PpgCleanupModule {
    @Provides
    @IntoSet
    fun providePpgCleanup(repository: PpgRepository): UserDataCleanup =
        UserDataCleanup { repository.clear() }
}
