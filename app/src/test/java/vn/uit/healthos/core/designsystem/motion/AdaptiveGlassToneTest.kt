package vn.uit.healthos.core.designsystem.motion

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveGlassToneTest {

    @Test
    fun `dark content turns the glass dark and light content turns it light`() {
        assertEquals(GlassTone.Dark, nextGlassTone(GlassTone.Light, 20f))
        assertEquals(GlassTone.Light, nextGlassTone(GlassTone.Dark, 85f))
    }

    @Test
    fun `lightness inside the hysteresis band keeps the current tone`() {
        for (lightness in listOf(ToneDarkBelow, 45f, 50f, 55f, ToneLightAbove)) {
            assertEquals(GlassTone.Light, nextGlassTone(GlassTone.Light, lightness))
            assertEquals(GlassTone.Dark, nextGlassTone(GlassTone.Dark, lightness))
        }
    }

    @Test
    fun `content hovering around mid grey never flickers`() {
        var tone = GlassTone.Light
        var flips = 0
        // Oscillates between L* 42 and 58, always inside the band.
        repeat(100) { i ->
            val next = nextGlassTone(tone, 50f + 8f * if (i % 2 == 0) 1f else -1f)
            if (next != tone) flips++
            tone = next
        }
        assertEquals(0, flips)
    }

    @Test
    fun `an unreadable sample keeps the tone`() {
        assertEquals(GlassTone.Dark, nextGlassTone(GlassTone.Dark, Float.NaN))
    }

    @Test
    fun `mean lightness of black and white`() {
        assertEquals(0f, meanLightness(IntArray(4) { BLACK }, WHITE), 0.01f)
        assertEquals(100f, meanLightness(IntArray(4) { WHITE }, BLACK), 0.01f)
    }

    @Test
    fun `mid grey has a lightness close to 50`() {
        // sRGB #777777 is the classic L* 50 grey.
        assertEquals(50f, meanLightness(intArrayOf(0xFF777777.toInt()), BLACK), 0.5f)
    }

    @Test
    fun `half black half white averages in linear light`() {
        // Luminance 0.5 is L* 76, well above the naive average of 50.
        val pixels = IntArray(8) { if (it % 2 == 0) BLACK else WHITE }
        assertEquals(76.07f, meanLightness(pixels, BLACK), 0.1f)
    }

    @Test
    fun `transparent pixels are seen through to the background`() {
        assertEquals(100f, meanLightness(IntArray(4) { 0x00000000 }, WHITE), 0.01f)
        assertEquals(0f, meanLightness(IntArray(4) { 0x00FFFFFF }, BLACK), 0.01f)
    }

    @Test
    fun `empty sample reads as the background`() {
        assertEquals(100f, meanLightness(IntArray(0), WHITE), 0.01f)
    }

    @Test
    fun `samples are spaced by the interval`() {
        assertEquals(0L, sampleDelayMillis(now = 1_000L, lastSampleAt = null, minIntervalMillis = 250L))
        assertEquals(150L, sampleDelayMillis(now = 1_100L, lastSampleAt = 1_000L, minIntervalMillis = 250L))
        assertEquals(0L, sampleDelayMillis(now = 1_400L, lastSampleAt = 1_000L, minIntervalMillis = 250L))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `no request means no sample`() = runTest {
        val state = BackdropToneState(GlassTone.Light)
        var samples = 0
        val job = launch { state.runSampling(now = { testScheduler.currentTime }) { samples++; 10f } }
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(0, samples)
        assertEquals(GlassTone.Light, state.tone)
        job.cancel()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a burst of requests is throttled with one trailing sample`() = runTest {
        val state = BackdropToneState(GlassTone.Light)
        var samples = 0
        val job = launch { state.runSampling(now = { testScheduler.currentTime }) { samples++; 10f } }
        runCurrent()
        // A one second scroll: a request every 16 ms frame.
        repeat(63) {
            state.requestSample()
            advanceTimeBy(16L)
            runCurrent()
        }
        advanceTimeBy(1_000L)
        runCurrent()
        // About four samples a second plus the trailing one, far fewer than the 63 frames.
        assertEquals(true, samples in 4..6)
        assertEquals(GlassTone.Dark, state.tone)
        job.cancel()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `an unreadable sample does not flip the tone`() = runTest {
        val state = BackdropToneState(GlassTone.Light)
        val job = launch { state.runSampling(now = { testScheduler.currentTime }) { null } }
        state.requestSample()
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(GlassTone.Light, state.tone)
        job.cancel()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a failing sampler is retried at most at the throttle rate`() = runTest {
        val state = BackdropToneState(GlassTone.Light)
        var attempts = 0
        val job = launch { state.runSampling(now = { testScheduler.currentTime }) { attempts++; null } }
        runCurrent()
        repeat(63) {
            state.requestSample()
            advanceTimeBy(16L)
            runCurrent()
        }
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(true, attempts in 4..6)
        assertEquals(GlassTone.Light, state.tone)
        job.cancel()
    }

    @Test
    fun `a theme change resets the tone to the new theme`() {
        val state = BackdropToneState(GlassTone.Light)
        state.syncTheme(GlassTone.Dark)
        assertEquals(GlassTone.Dark, state.tone)
        assertEquals(GlassTone.Dark, state.themeTone)
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}
