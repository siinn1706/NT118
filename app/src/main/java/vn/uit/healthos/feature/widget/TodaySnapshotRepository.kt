package vn.uit.healthos.feature.widget

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import vn.uit.healthos.core.data.session.AppPreferences
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.core.data.session.UserDataCleanup
import vn.uit.healthos.core.time.localDayTicker
import vn.uit.healthos.feature.climate.ClimateCoach
import vn.uit.healthos.feature.climate.ClimateConditions
import vn.uit.healthos.feature.climate.OutdoorWarning
import vn.uit.healthos.feature.home.CachedDashboard
import vn.uit.healthos.feature.home.HomeRepository
import vn.uit.healthos.feature.home.TodayMetrics
import vn.uit.healthos.feature.home.toKpis
import vn.uit.healthos.feature.hydration.HydrationRepository
import vn.uit.healthos.feature.hydration.TodayHydrationState
import vn.uit.healthos.feature.meals.MealsRepository
import vn.uit.healthos.feature.ppg.PpgRepository
import vn.uit.healthos.feature.steps.StepCounterRepository
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

internal val Context.widgetDataStore: DataStore<Preferences> by preferencesDataStore(name = "healthos_widgets")

/**
 * Overwritable server hydration baseline `(serverHydrationDate, serverBaselineMl)` stored in the `healthos_widgets`
 * DataStore (and cleared with it on sign-out). Keeping this separate from `hydration_logs` prevents synthetic rows
 * from double-counting or masking `serverWaterAhead`.
 */
@Singleton
class ServerHydrationBaselineStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val store: DataStore<Preferences> get() = context.widgetDataStore

    fun observeBaselineFor(today: LocalDate): Flow<Int> {
        val dateKey = today.toString()
        return store.data
            .map { prefs ->
                if (prefs[KEY_SERVER_HYDRATION_DATE] == dateKey) {
                    (prefs[KEY_SERVER_HYDRATION_BASELINE_ML] ?: 0).coerceAtLeast(0)
                } else {
                    0
                }
            }
            .distinctUntilChanged()
    }

    suspend fun updateBaseline(date: LocalDate, serverMl: Int, localTotalMl: Int) {
        val baseline = (serverMl - localTotalMl).coerceAtLeast(0)
        store.edit { prefs ->
            prefs[KEY_SERVER_HYDRATION_DATE] = date.toString()
            prefs[KEY_SERVER_HYDRATION_BASELINE_ML] = baseline
        }
    }

    companion object {
        val KEY_SERVER_HYDRATION_DATE = stringPreferencesKey("server_hydration_date")
        val KEY_SERVER_HYDRATION_BASELINE_ML = intPreferencesKey("server_hydration_baseline_ml")
    }
}

/** Today's metrics before any privacy gate, plus whether the server knows of more water than this phone does. */
data class TodayRaw(
    val metrics: TodayMetrics,
    /** The dashboard total for today is above the local total: water was logged elsewhere, at an unknown time. */
    val serverWaterAhead: Boolean,
)

/** The last weather reading Smart Coach may rely on, kept on disk so background work has it in a fresh process. */
data class StoredClimate(
    val apparentTempC: Double,
    val outdoorWarning: OutdoorWarning,
    val fetchedAtMs: Long,
) {
    /** Usable while at most [MAX_AGE_MS] old, so a heat tip never rests on yesterday's weather. */
    fun isFresh(nowMs: Long): Boolean = nowMs - fetchedAtMs in 0..MAX_AGE_MS

    companion object {
        const val MAX_AGE_MS = 3 * 60 * 60_000L
    }
}

/**
 * Whether today's dashboard water total beats the on-device total. Only a summary fetched today counts, because a
 * running total from an earlier day says nothing about today.
 */
internal fun serverWaterAhead(
    cached: CachedDashboard?,
    today: LocalDate,
    localHydrationMl: Int,
    zone: ZoneId = ZoneId.systemDefault(),
    serverBaselineMl: Int = 0,
    lastLocalDrinkToday: Long? = null,
): Boolean {
    if (serverBaselineMl > 0 && lastLocalDrinkToday == null) return true
    val snapshot = cached ?: return false
    val fetchedOn = Instant.ofEpochMilli(snapshot.updatedAtMs).atZone(zone).toLocalDate()
    if (fetchedOn != today) return false
    val serverMl = snapshot.summary?.toKpis()?.hydrationMl ?: return false
    return serverMl > localHydrationMl
}

/**
 * Today's metrics for widgets, built with the same [TodayMetrics.compute] the Home screen uses and gated by
 * [WidgetPrivacy]. Everything it reads is local (Room and DataStore), so widgets render offline.
 */
@Singleton
class TodaySnapshotRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val homeRepository: HomeRepository,
    private val stepRepository: StepCounterRepository,
    private val hydrationRepository: HydrationRepository,
    private val preferencesRepository: AppPreferencesRepository,
    private val tokenStore: TokenStore,
    private val ppgRepository: PpgRepository,
    private val mealsRepository: MealsRepository,
) {
    private val store: DataStore<Preferences> get() = context.widgetDataStore

    /** Whether widgets may show health data right now. */
    fun observeAccess(): Flow<WidgetAccess> = combine(
        tokenStore.tokens.map { it != null },
        preferencesRepository.appLockEnabled,
    ) { signedIn, lockEnabled -> WidgetPrivacy.decide(signedIn, lockEnabled) }
        .distinctUntilChanged()

    suspend fun access(): WidgetAccess = observeAccess().first()

    /**
     * Today's metrics with no privacy gate: for in-app surfaces and the coach, which are not a lock-screen
     * widget. Re-emitted on every local write, dashboard refresh and at local midnight.
     */
    fun observeTodayRaw(): Flow<TodayRaw> {
        val metrics = combine(
            homeRepository.observeCached(),
            localDayTicker(),
            stepRepository.observeTodaySteps(),
            hydrationRepository.observeTodayHydrationState(),
            preferencesRepository.preferences,
        ) { cached, today, steps, hydration, prefs -> MetricInputs(cached, today, steps, hydration, prefs) }
        return combine(
            metrics,
            observeHydrationTarget(),
            ppgRepository.observeLatestHeartRate(),
            mealsRepository.observeTodayPendingCalories(),
        ) { inputs, targetMl, latestPpg, pendingCalories ->
            TodayRaw(
                metrics = TodayMetrics.compute(
                    cached = inputs.cached,
                    today = inputs.today,
                    localStepsToday = inputs.steps,
                    localHydrationMl = inputs.hydration.totalMl,
                    prefs = inputs.prefs,
                    hydrationTargetMl = targetMl,
                    localHeartRateBpm = latestPpg?.bpm?.toDouble(),
                    localHeartRateMeasuredAtMs = latestPpg?.measuredAtMs,
                    localPendingCalories = pendingCalories,
                ),
                serverWaterAhead = serverWaterAhead(
                    cached = inputs.cached,
                    today = inputs.today,
                    localHydrationMl = inputs.hydration.totalMl,
                    serverBaselineMl = inputs.hydration.serverBaselineMl,
                    lastLocalDrinkToday = inputs.hydration.lastLocalDrinkTodayMs,
                ),
            )
        }.distinctUntilChanged()
    }

    /** Today's metrics for a widget, gated by [WidgetPrivacy]. */
    fun observeToday(): Flow<WidgetContent<TodayMetrics>> =
        combine(observeTodayRaw(), observeAccess()) { raw, access ->
            WidgetPrivacy.gate(access) { raw.metrics }
        }.distinctUntilChanged()

    suspend fun today(): WidgetContent<TodayMetrics> = observeToday().first()

    /**
     * Remembers the climate- and weight-adjusted water goal Home last computed, so widgets show the same target
     * without fetching weather themselves. Returns true when the stored value changed.
     */
    suspend fun rememberHydrationTarget(targetMl: Int): Boolean {
        if (targetMl <= 0) return false
        var changed = false
        store.edit { prefs ->
            if (prefs[KEY_HYDRATION_TARGET] != targetMl) {
                prefs[KEY_HYDRATION_TARGET] = targetMl
                changed = true
            }
        }
        return changed
    }

    /** Keeps the latest weather reading so heat tips still work from background work in a new process. */
    suspend fun rememberClimate(conditions: ClimateConditions) {
        val warning = ClimateCoach.evaluate(conditions, weightKg = null).outdoorWarning
        store.edit { prefs ->
            prefs[KEY_CLIMATE_TEMP] = conditions.apparentTempC
            prefs[KEY_CLIMATE_WARNING] = warning.name
            prefs[KEY_CLIMATE_AT] = conditions.fetchedAtMs
        }
    }

    /** The stored weather reading, or null when there is none or it is older than [StoredClimate.MAX_AGE_MS]. */
    suspend fun storedClimate(nowMs: Long = System.currentTimeMillis()): StoredClimate? {
        val prefs = store.data.first()
        val temp = prefs[KEY_CLIMATE_TEMP] ?: return null
        val at = prefs[KEY_CLIMATE_AT] ?: return null
        val warning = prefs[KEY_CLIMATE_WARNING]
            ?.let { name -> OutdoorWarning.entries.firstOrNull { it.name == name } }
            ?: OutdoorWarning.NONE
        return StoredClimate(temp, warning, at).takeIf { it.isFresh(nowMs) }
    }

    /** Keeps the name of the last place on this phone, because some phones' geocoders fail more often than not. */
    suspend fun rememberPlaceName(latitude: Double, longitude: Double, name: String) {
        store.edit { prefs ->
            prefs[KEY_PLACE_LATITUDE] = latitude
            prefs[KEY_PLACE_LONGITUDE] = longitude
            prefs[KEY_PLACE_NAME] = name
        }
    }

    /** The remembered name, only for exactly the (rounded) coordinates it was found for. */
    suspend fun storedPlaceName(latitude: Double, longitude: Double): String? {
        val prefs = store.data.first()
        val samePlace = prefs[KEY_PLACE_LATITUDE] == latitude && prefs[KEY_PLACE_LONGITUDE] == longitude
        return prefs[KEY_PLACE_NAME].takeIf { samePlace }
    }

    private fun observeHydrationTarget(): Flow<Int> =
        store.data.map { it[KEY_HYDRATION_TARGET] ?: DEFAULT_HYDRATION_TARGET_ML }.distinctUntilChanged()

    internal suspend fun clear() {
        store.edit { it.clear() }
    }

    private data class MetricInputs(
        val cached: CachedDashboard?,
        val today: LocalDate,
        val steps: Int,
        val hydration: TodayHydrationState,
        val prefs: AppPreferences,
    )

    private companion object {
        val KEY_HYDRATION_TARGET = intPreferencesKey("hydration_target_ml")
        val KEY_CLIMATE_TEMP = doublePreferencesKey("climate_apparent_temp_c")
        val KEY_CLIMATE_WARNING = stringPreferencesKey("climate_outdoor_warning")
        val KEY_CLIMATE_AT = longPreferencesKey("climate_fetched_at_ms")
        val KEY_PLACE_LATITUDE = doublePreferencesKey("climate_place_latitude")
        val KEY_PLACE_LONGITUDE = doublePreferencesKey("climate_place_longitude")
        val KEY_PLACE_NAME = stringPreferencesKey("climate_place_name")
        val DEFAULT_HYDRATION_TARGET_ML = ClimateCoach.evaluate(null, null).totalHydrationTargetMl
    }
}

@Module
@InstallIn(SingletonComponent::class)
object WidgetDataModule {
    /** The remembered water goal derives from the account's weight, so it goes with the account. */
    @Provides
    @IntoSet
    fun provideWidgetDataCleanup(repository: TodaySnapshotRepository): UserDataCleanup =
        UserDataCleanup { repository.clear() }
}
