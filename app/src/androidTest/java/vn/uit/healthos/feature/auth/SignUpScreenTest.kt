package vn.uit.healthos.feature.auth

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.theme.HealthOsTheme

@RunWith(AndroidJUnit4::class)
class SignUpScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** Every field gets its error in one recomposition, as when an empty form is submitted. */
    @Test
    fun submittingAnEmptyFormShowsTheErrorsOfEveryField() {
        var state by mutableStateOf(AuthUiState())
        compose.setContent {
            HealthOsTheme {
                SignUpScreen(state, {}, {}, {}, {}, {}, {}, {}, {}, {})
            }
        }

        compose.runOnIdle {
            state = state.copy(
                fieldErrors = mapOf(
                    "name" to "EMPTY",
                    "username" to "TOO_SHORT",
                    "email" to "INVALID_EMAIL",
                    "signUpPassword" to "WEAK_PASSWORD",
                ),
            )
        }

        listOf(
            R.string.auth_error_required,
            R.string.auth_error_username_short,
            R.string.auth_error_invalid_email,
            R.string.auth_error_weak_password,
        ).forEach { compose.onNodeWithText(context.getString(it), substring = true).assertExists() }
    }

    /** A name found to be taken while typing keeps its message when submitting reports it as a field error. */
    @Test
    fun aTakenUsernameKeepsItsMessageAfterSubmitting() {
        var state by mutableStateOf(AuthUiState(username = "lethu"))
        compose.setContent {
            HealthOsTheme {
                SignUpScreen(state, {}, {}, {}, {}, {}, {}, {}, {}, {})
            }
        }

        compose.runOnIdle { state = state.copy(usernameAvailable = false) }
        compose.onNodeWithText(context.getString(R.string.auth_error_already_taken), substring = true).assertExists()

        compose.runOnIdle { state = state.copy(fieldErrors = mapOf("username" to "TAKEN", "name" to "EMPTY")) }
        compose.onNodeWithText(context.getString(R.string.auth_error_already_taken), substring = true).assertExists()
    }
}
