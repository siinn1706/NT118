package vn.uit.healthos.feature.onboarding

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.theme.HealthOsTheme

@RunWith(AndroidJUnit4::class)
class OnboardingScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private var state by mutableStateOf(OnboardingUiState())

    @Test
    fun aValidationErrorIsVisibleWithoutScrolling() {
        show()
        compose.runOnIdle { state = state.copy(validationError = "NAME_REQUIRED") }
        compose.onNodeWithText(context.getString(R.string.onboarding_err_name)).assertIsDisplayed()
    }

    @Test
    fun theNextStepOpensAtTheTop() {
        show()
        compose.onNodeWithText("O-").performScrollTo()
        compose.onNodeWithText(progress(step = 1)).assertIsNotDisplayed()

        compose.runOnIdle { state = state.copy(step = OnboardingSteps.ACTIVITY) }

        compose.onNodeWithText(progress(step = 2)).assertIsDisplayed()
    }

    private fun progress(step: Int) = context.getString(R.string.onboarding_step_progress, step, OnboardingSteps.COUNT)

    private fun show() = compose.setContent {
        HealthOsTheme {
            OnboardingScreen(
                state = state,
                onFullNameChange = {},
                onDateOfBirthChange = {},
                onSexChange = {},
                onHeightChange = {},
                onWeightChange = {},
                onBloodTypeChange = {},
                onActivityChange = {},
                onGoalDirectionChange = {},
                onTargetWeightChange = {},
                onContactChange = { _, _ -> },
                onAddContact = {},
                onRemoveContact = {},
                onAccentChange = {},
                onPrevious = {},
                onNext = {},
                onComplete = {},
            )
        }
    }
}
