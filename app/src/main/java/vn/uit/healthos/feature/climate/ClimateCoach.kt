package vn.uit.healthos.feature.climate

import kotlin.math.roundToInt

data class ClimateConditions(
    val temperatureC: Double,
    val apparentTempC: Double,
    /** Null when the provider returned no reading; never shown or evaluated as 0. */
    val uvIndex: Double?,
    val usAqi: Int?,
    val pm25: Double?,
    val fetchedAtMs: Long,
    /** Where the reading is for, or null when the phone could not name the place. */
    val placeName: String? = null,
)

enum class OutdoorWarning {
    NONE,
    HIGH_AQI,
    HIGH_UV,
    HIGH_AQI_AND_UV,
}

data class ClimateAdvice(
    val baseHydrationMl: Int,
    val heatBonusMl: Int,
    val totalHydrationTargetMl: Int,
    val outdoorWarning: OutdoorWarning,
    /** The base is the user's own water goal rather than the weight estimate. */
    val baseFromUserGoal: Boolean = false,
    /** US AQI 101..150: fine for most people, but not for children, the elderly or people with heart or lung disease. */
    val sensitiveAir: Boolean = false,
)

/**
 * Pure Climate Coach rule engine:
 * - Base hydration: 35 ml/kg (defaults to 65 kg when profile weight is unknown), rounded to 50 ml.
 * - Heat bonus: +500 ml when apparent temperature >= 32 °C.
 * - Outdoor exercise warning when US AQI > 150 or UV index >= 8.0.
 */
object ClimateCoach {
    const val DEFAULT_WEIGHT_KG = 65.0
    const val HEAT_THRESHOLD_C = 32.0
    const val HEAT_BONUS_ML = 500
    const val AQI_SENSITIVE_THRESHOLD = 100
    const val AQI_WARNING_THRESHOLD = 150
    const val UV_WARNING_THRESHOLD = 8.0

    /** [userWaterGoalMl], when set, replaces the weight-based base; the heat bonus still applies on top. */
    fun evaluate(conditions: ClimateConditions?, weightKg: Double?, userWaterGoalMl: Int? = null): ClimateAdvice {
        val safeWeight = (weightKg ?: DEFAULT_WEIGHT_KG).coerceIn(30.0, 200.0)
        val rawBase = safeWeight * 35.0
        val baseMl = userWaterGoalMl ?: ((rawBase / 50.0).roundToInt() * 50).coerceAtLeast(1500)
        val fromUser = userWaterGoalMl != null
        if (conditions == null) {
            return ClimateAdvice(
                baseHydrationMl = baseMl,
                heatBonusMl = 0,
                totalHydrationTargetMl = baseMl,
                outdoorWarning = OutdoorWarning.NONE,
                baseFromUserGoal = fromUser,
            )
        }
        val heatBonus = if (conditions.apparentTempC >= HEAT_THRESHOLD_C) HEAT_BONUS_ML else 0
        val highAqi = conditions.usAqi != null && conditions.usAqi > AQI_WARNING_THRESHOLD
        val highUv = conditions.uvIndex != null && conditions.uvIndex >= UV_WARNING_THRESHOLD
        val warning = when {
            highAqi && highUv -> OutdoorWarning.HIGH_AQI_AND_UV
            highAqi -> OutdoorWarning.HIGH_AQI
            highUv -> OutdoorWarning.HIGH_UV
            else -> OutdoorWarning.NONE
        }
        return ClimateAdvice(
            baseHydrationMl = baseMl,
            heatBonusMl = heatBonus,
            totalHydrationTargetMl = baseMl + heatBonus,
            outdoorWarning = warning,
            baseFromUserGoal = fromUser,
            sensitiveAir = conditions.usAqi != null &&
                conditions.usAqi in (AQI_SENSITIVE_THRESHOLD + 1)..AQI_WARNING_THRESHOLD,
        )
    }
}
