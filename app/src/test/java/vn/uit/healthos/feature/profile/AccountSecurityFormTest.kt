package vn.uit.healthos.feature.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.R

class AccountSecurityFormTest {

    private val valid = ChangePasswordForm(current = "Old!Pass1", new = "New!Pass2", confirm = "New!Pass2")

    @Test
    fun completePasswordFormHasNoProblem() {
        assertNull(valid.problem())
    }

    @Test
    fun passwordFormReportsTheFirstProblem() {
        assertEquals(R.string.account_password_error_current, valid.copy(current = "").problem())
        assertEquals(R.string.account_password_error_rules, valid.copy(new = "short", confirm = "short").problem())
        assertEquals(R.string.account_password_error_mismatch, valid.copy(confirm = "New!Pass3").problem())
        assertEquals(R.string.error_password_unchanged, valid.copy(current = valid.new).problem())
    }

    @Test
    fun deletionNeedsTheAccountEmailAndAPassword() {
        val ready = AccountSecurityUiState(
            delete = DeleteAccountForm(email = " Alice@Example.com ", password = "x"),
            accountEmail = "alice@example.com",
        )
        assertTrue(ready.canDelete)
        assertFalse(ready.copy(accountEmail = null).canDelete)
        assertFalse(ready.copy(delete = ready.delete.copy(email = "bob@example.com")).canDelete)
        assertFalse(ready.copy(delete = ready.delete.copy(password = "")).canDelete)
        assertFalse(ready.copy(saving = true).canDelete)
    }
}
