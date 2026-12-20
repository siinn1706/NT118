package vn.uit.healthos.feature.climate

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import java.math.BigDecimal
import java.math.RoundingMode
import vn.uit.healthos.core.data.session.UserDataCleanup
import vn.uit.healthos.feature.coach.CoachTrigger
import vn.uit.healthos.feature.widget.TodaySnapshotRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Rounds coordinates to 2 decimal places (~1.1 km) before calling Open-Meteo, keeping weather and air quality
 * accurate without sharing exact location with a third-party service.
 */
internal fun coarsenCoordinates(latitude: Double, longitude: Double): Pair<Double, Double> =
    roundToTwoDecimals(latitude) to roundToTwoDecimals(longitude)

private fun roundToTwoDecimals(value: Double): Double {
    if (!value.isFinite()) return value
    val rounded = BigDecimal.valueOf(value)
        .setScale(2, RoundingMode.HALF_UP)
        .toDouble()
    return if (rounded == 0.0) 0.0 else rounded
}

@Singleton
class ClimateRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val forecastApi: OpenMeteoForecastApi,
    private val airQualityApi: OpenMeteoAirQualityApi,
    private val todaySnapshotRepository: TodaySnapshotRepository,
    private val coachTrigger: CoachTrigger,
) {
    @Volatile
    private var cached: ClimateConditions? = null

    fun hasLocationPermission(): Boolean {
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        return coarse || fine
    }

    /** Clears the in-memory weather snapshot on sign-out or account switch. */
    fun clearCache() {
        cached = null
    }

    /** Returns cached conditions if < 1 hour old, otherwise fetches from Open-Meteo. Null on error or no permission. */
    suspend fun getConditions(forceRefresh: Boolean = false): ClimateConditions? {
        val now = System.currentTimeMillis()
        val existing = cached
        if (!forceRefresh && existing != null && (now - existing.fetchedAtMs) < CACHE_TTL_MS) {
            return existing
        }
        if (!hasLocationPermission()) return existing
        val rawCoords = lastKnownCoordinates() ?: return existing
        val (lat, lon) = coarsenCoordinates(rawCoords.first, rawCoords.second)

        val previousHot = (existing?.apparentTempC ?: Double.NEGATIVE_INFINITY) >= ClimateCoach.HEAT_THRESHOLD_C
        val previousWarning = existing?.let { ClimateCoach.evaluate(it, weightKg = null).outdoorWarning }

        return runCatching {
            coroutineScope {
                val weatherDef = async { forecastApi.currentForecast(lat, lon) }
                val aqiDef = async { airQualityApi.currentAirQuality(lat, lon) }
                val weather = weatherDef.await().current ?: return@coroutineScope null
                val aqi = aqiDef.await().current
                ClimateConditions(
                    temperatureC = weather.temperatureC ?: return@coroutineScope null,
                    apparentTempC = weather.apparentTempC ?: weather.temperatureC,
                    uvIndex = weather.uvIndex,
                    usAqi = aqi?.usAqi,
                    pm25 = aqi?.pm25,
                    fetchedAtMs = now,
                )
            }
        }.getOrNull()?.also { fresh ->
            cached = fresh
            // Background work runs in a fresh process with no in-memory cache, so keep the reading on disk too.
            runCatching { todaySnapshotRepository.rememberClimate(fresh) }
            val newHot = fresh.apparentTempC >= ClimateCoach.HEAT_THRESHOLD_C
            val newWarning = ClimateCoach.evaluate(fresh, weightKg = null).outdoorWarning
            if (existing == null || previousHot != newHot || previousWarning != newWarning) {
                coachTrigger.poke()
            }
        } ?: existing
    }

    @SuppressLint("MissingPermission")
    private suspend fun lastKnownCoordinates(): Pair<Double, Double>? {
        if (!hasLocationPermission()) return null
        val client = LocationServices.getFusedLocationProviderClient(context)
        return suspendCancellableCoroutine { cont ->
            client.lastLocation
                .addOnSuccessListener { loc ->
                    if (loc != null) {
                        cont.resume(loc.latitude to loc.longitude)
                    } else {
                        cont.resume(null)
                    }
                }
                .addOnFailureListener { cont.resume(null) }
        }
    }

    private companion object {
        const val CACHE_TTL_MS = 60 * 60_000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
object ClimateCleanupModule {
    @Provides
    @IntoSet
    fun provideClimateCleanup(repository: ClimateRepository): UserDataCleanup =
        UserDataCleanup { repository.clearCache() }
}
