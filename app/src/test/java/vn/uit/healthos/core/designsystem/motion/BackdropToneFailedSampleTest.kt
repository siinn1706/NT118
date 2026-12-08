package vn.uit.healthos.core.designsystem.motion

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackdropToneFailedSampleTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `unreadable samples are throttled like readable ones`() = runTest {
        val state = BackdropToneState(GlassTone.Light)
        var attempts = 0
        val job = launch { state.runSampling(now = { testScheduler.currentTime }) { attempts++; null } }
        runCurrent()
        // A one second scroll: a request every 16 ms frame.
        repeat(63) {
            state.requestSample()
            advanceTimeBy(16L)
            runCurrent()
        }
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue("expected about four attempts a second, got $attempts", attempts in 4..6)
        assertEquals(GlassTone.Light, state.tone)
        job.cancel()
    }
}
