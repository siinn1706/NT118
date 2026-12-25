package vn.uit.healthos.feature.meds

import androidx.annotation.StringRes
import vn.uit.healthos.R
import java.time.LocalDate

internal const val MAX_DOSE_TIMES = 8
private const val MAX_NAME_LENGTH = 255
private const val MAX_STRENGTH_LENGTH = 64
private const val MAX_INSTRUCTIONS_LENGTH = 2000
internal const val MAX_SUPPLY_UNITS = 100_000

/**
 * The message for the first problem in the plan form, or null when it can be sent. The limits are the server's; its own
 * refusal only says that something in the form is wrong, not what.
 */
@StringRes
internal fun MedPlanFormState.inputError(): Int? {
    val start = startDate.trim()
    val end = endDate.trim()
    val startDay = start.toDateOrNull()
    val endDay = end.toDateOrNull()
    val supply = refillSupplyText.trim()
    return when {
        name.isBlank() -> R.string.meds_error_name_required
        name.trim().length > MAX_NAME_LENGTH -> R.string.meds_error_name_too_long
        strength.trim().length > MAX_STRENGTH_LENGTH -> R.string.meds_error_strength_too_long
        instructions.trim().length > MAX_INSTRUCTIONS_LENGTH -> R.string.meds_error_instructions_too_long
        doseTimes.isEmpty() -> R.string.meds_error_dose_time_required
        start.isNotEmpty() && startDay == null -> R.string.meds_error_start_date_format
        end.isNotEmpty() && endDay == null -> R.string.meds_error_end_date_format
        startDay != null && endDay != null && endDay < startDay -> R.string.meds_error_end_before_start
        supply.isNotEmpty() && supply.toIntOrNull()?.let { it <= MAX_SUPPLY_UNITS } != true ->
            R.string.meds_error_supply_too_large
        else -> null
    }
}

private fun String.toDateOrNull(): LocalDate? = runCatching { LocalDate.parse(this) }.getOrNull()
