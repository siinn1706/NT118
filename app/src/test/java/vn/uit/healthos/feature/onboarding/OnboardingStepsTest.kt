package vn.uit.healthos.feature.onboarding

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.ui.normalizeDecimalInput

class OnboardingStepsTest {

    @Test
    fun nextStopsAtTheOptionalAppearanceStep() {
        assertEquals(OnboardingSteps.APPEARANCE, OnboardingSteps.next(OnboardingSteps.CONTACTS))
        assertEquals(OnboardingSteps.APPEARANCE, OnboardingSteps.next(OnboardingSteps.APPEARANCE))
    }

    @Test
    fun previousStopsAtTheFirstStep() {
        assertEquals(OnboardingSteps.BODY, OnboardingSteps.previous(OnboardingSteps.BODY))
        assertEquals(OnboardingSteps.GOAL, OnboardingSteps.previous(OnboardingSteps.CONTACTS))
    }

    @Test
    fun onlyTheAppearanceStepCompletes() {
        assertTrue(OnboardingSteps.isLast(OnboardingSteps.APPEARANCE))
        assertFalse(OnboardingSteps.isLast(OnboardingSteps.CONTACTS))
        assertEquals(OnboardingSteps.COUNT - 1, OnboardingSteps.LAST)
    }

    @Test
    fun normalizeDecimalInputConvertsCommaAndKeepsSingleDecimalPoint() {
        assertEquals("70.5", normalizeDecimalInput("70,5"))
        assertEquals("175.2", normalizeDecimalInput("175,2"))
        assertEquals("70.5", normalizeDecimalInput("70..5"))
        assertEquals("70.52", normalizeDecimalInput("70,5.2"))
        assertEquals("68.4", normalizeDecimalInput("abc68,4kg"))
    }

    @Test
    fun prefillTargetWeightClampsToAllowedRangeAndAlignsWithGoal() {
        assertEquals("30", prefillTargetWeight(25.0, GoalDirection.MAINTAIN))
        assertEquals("200", prefillTargetWeight(250.0, GoalDirection.MAINTAIN))
        assertEquals("68", prefillTargetWeight(70.0, GoalDirection.LOSE))
        assertEquals("72", prefillTargetWeight(70.0, GoalDirection.GAIN))
        assertEquals("62.5", prefillTargetWeight(62.5, GoalDirection.MAINTAIN))
    }

    @Test
    fun validateTargetWeightEnforcesRangeAndGoalDirectionConsistency() {
        assertEquals("TARGET_WEIGHT_INVALID", validateTargetWeight(29.0, 60.0, GoalDirection.MAINTAIN))
        assertEquals("TARGET_WEIGHT_INVALID", validateTargetWeight(201.0, 60.0, GoalDirection.MAINTAIN))
        assertEquals("TARGET_WEIGHT_MUST_BE_LOWER", validateTargetWeight(70.0, 70.0, GoalDirection.LOSE))
        assertEquals("TARGET_WEIGHT_MUST_BE_LOWER", validateTargetWeight(75.0, 70.0, GoalDirection.LOSE))
        assertNull(validateTargetWeight(65.0, 70.0, GoalDirection.LOSE))

        assertEquals("TARGET_WEIGHT_MUST_BE_HIGHER", validateTargetWeight(70.0, 70.0, GoalDirection.GAIN))
        assertEquals("TARGET_WEIGHT_MUST_BE_HIGHER", validateTargetWeight(65.0, 70.0, GoalDirection.GAIN))
        assertNull(validateTargetWeight(75.0, 70.0, GoalDirection.GAIN))

        assertNull(validateTargetWeight(70.0, 70.0, GoalDirection.MAINTAIN))
    }

    @Test
    fun applyOnboardingDraftRestoresStepAndNormalizesDecimals() {
        val draft = buildJsonObject {
            put("step", JsonPrimitive(OnboardingSteps.CONTACTS))
            put("full_name", JsonPrimitive("Nguyen Van A"))
            put("height_cm", JsonPrimitive("170,5"))
            put("weight_kg", JsonPrimitive("65,2"))
            put("goal_direction", JsonPrimitive("lose"))
            put("target_weight_kg", JsonPrimitive("60,0"))
        }

        val restored = applyOnboardingDraft(OnboardingUiState(), draft)

        assertEquals(OnboardingSteps.CONTACTS, restored.step)
        assertEquals("Nguyen Van A", restored.fullName)
        assertEquals("170.5", restored.heightCm)
        assertEquals("65.2", restored.weightKg)
        assertEquals(GoalDirection.LOSE, restored.goalDirection)
        assertEquals("60.0", restored.targetWeightKg)

        // Out-of-range step values are clamped safely.
        val outOfRange = applyOnboardingDraft(
            OnboardingUiState(),
            buildJsonObject { put("step", JsonPrimitive(99)) },
        )
        assertEquals(OnboardingSteps.LAST, outOfRange.step)
    }
}
