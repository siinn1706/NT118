package vn.uit.healthos.feature.meals

import androidx.annotation.StringRes
import vn.uit.healthos.R

private const val MAX_NAME_LENGTH = 100
private const val MAX_NOTES_LENGTH = 500
private const val MAX_KCAL = 10_000.0
private const val MAX_GRAMS = 5_000.0

/**
 * The message for the first problem in a meal the user typed or corrected, or null when it can be saved. The limits are
 * the server's: a meal saved offline is dropped when the server refuses it later, so it has to be right beforehand.
 */
@StringRes
internal fun mealInputError(
    name: String,
    caloriesText: String,
    items: List<EditableMealItem> = emptyList(),
    notes: String = "",
): Int? {
    val kcal = caloriesText.toDoubleOrNull()
    return when {
        name.isBlank() -> R.string.meals_error_name_required
        name.trim().length > MAX_NAME_LENGTH -> R.string.meals_error_name_too_long
        kcal == null -> R.string.meals_error_calories_required
        kcal > MAX_KCAL -> R.string.meals_error_calories_too_high
        items.any { it.grams > MAX_GRAMS || it.calories > MAX_KCAL } -> R.string.meals_error_item_too_large
        notes.trim().length > MAX_NOTES_LENGTH -> R.string.meals_error_notes_too_long
        else -> null
    }
}
