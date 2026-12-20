package vn.uit.healthos.core.data.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.data.buildAeadWithRecovery
import java.io.IOException
import java.security.GeneralSecurityException

class AppLockTest {

    @Test
    fun staysUnlockedBeforeTimeoutExpires() {
        assertFalse(
            shouldLockOnResume(
                lockEnabled = true,
                isSignedIn = true,
                backgroundedAtMs = 10_000L,
                nowMs = 69_999L,
            ),
        )
    }

    @Test
    fun locksAtAndAfterSixtySecondThreshold() {
        assertTrue(
            shouldLockOnResume(
                lockEnabled = true,
                isSignedIn = true,
                backgroundedAtMs = 10_000L,
                nowMs = 70_000L,
            ),
        )
    }

    @Test
    fun neverLocksWhenDisabledOrSignedOut() {
        assertFalse(shouldLockOnResume(lockEnabled = false, isSignedIn = true, backgroundedAtMs = 0L, nowMs = 999_999L))
        assertFalse(shouldLockOnResume(lockEnabled = true, isSignedIn = false, backgroundedAtMs = 0L, nowMs = 999_999L))
    }

    @Test
    fun aeadRecoveryResetsOnceOnSecurityOrIoException() {
        var attempts = 0
        var resets = 0
        val recovered = buildAeadWithRecovery(
            build = {
                attempts++
                if (attempts == 1) throw GeneralSecurityException("KeyStore invalidated")
                "fresh-aead"
            },
            reset = { resets++ },
        )
        assertEquals("fresh-aead", recovered)
        assertEquals(2, attempts)
        assertEquals(1, resets)

        var ioAttempts = 0
        var ioResets = 0
        val recoveredIo = buildAeadWithRecovery(
            build = {
                ioAttempts++
                if (ioAttempts == 1) throw IOException("corrupt keyset")
                "fresh-io-aead"
            },
            reset = { ioResets++ },
        )
        assertEquals("fresh-io-aead", recoveredIo)
        assertEquals(2, ioAttempts)
        assertEquals(1, ioResets)
    }

    @Test(expected = IllegalStateException::class)
    fun aeadRecoveryDoesNotSwallowUnexpectedRuntimeFailures() {
        var resets = 0
        try {
            buildAeadWithRecovery(
                build = { throw IllegalStateException("unexpected") },
                reset = { resets++ },
            )
        } finally {
            assertEquals(0, resets)
        }
    }
}
