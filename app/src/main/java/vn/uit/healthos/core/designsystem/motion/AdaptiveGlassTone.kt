package vn.uit.healthos.core.designsystem.motion

import android.graphics.Bitmap
import android.graphics.Picture
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.kyant.backdrop.Backdrop
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlin.math.cbrt
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.pow

/** Which treatment floating glass uses: light glass with dark glyphs, or dark glass with light glyphs. */
enum class GlassTone { Light, Dark }

/**
 * Tone for glass over content of mean CIE [lightness] (L*, 0 to 100), starting from [current]. Hysteresis keeps the
 * tone until the content is clearly on the other side: it turns dark below [darkBelow] and light above [lightAbove],
 * and anything in between keeps [current], so content hovering around mid grey never makes the glass flicker.
 */
fun nextGlassTone(
    current: GlassTone,
    lightness: Float,
    darkBelow: Float = ToneDarkBelow,
    lightAbove: Float = ToneLightAbove,
): GlassTone = when {
    lightness.isNaN() -> current
    lightness < darkBelow -> GlassTone.Dark
    lightness > lightAbove -> GlassTone.Light
    else -> current
}

/**
 * Mean CIE lightness (L*, 0 to 100) of ARGB [pixels], each composited over the opaque [backgroundArgb] first. The
 * luminance is averaged in linear light, which is what the eye integrates over an area, and converted to L* once.
 * Returns the background's lightness for an empty array.
 */
fun meanLightness(pixels: IntArray, backgroundArgb: Int): Float {
    if (pixels.isEmpty()) return lightnessOf(relativeLuminance(backgroundArgb))
    var sum = 0.0
    for (pixel in pixels) {
        sum += relativeLuminance(compositeOver(pixel, backgroundArgb))
    }
    return lightnessOf(sum / pixels.size)
}

/**
 * Milliseconds to wait before the next sample so samples are at least [minIntervalMillis] apart: 0 for the first
 * sample ([lastSampleAt] null) or once the interval has passed since [lastSampleAt].
 */
fun sampleDelayMillis(now: Long, lastSampleAt: Long?, minIntervalMillis: Long): Long =
    if (lastSampleAt == null) 0L else max(0L, lastSampleAt + minIntervalMillis - now)

/**
 * Tone of floating chrome (the tab bar) that follows the brightness of the content behind it, like iOS glass.
 *
 * It never samples on its own: content moving under the chrome ([nestedScrollConnection] sees every scroll step of
 * the screens) or an explicit [requestSample] (a screen change) asks for a sample, and [runSampling] takes at most
 * one every [SampleIntervalMillis], plus one after the last request so the tone matches where the content came to
 * rest. A static screen therefore costs nothing. [tone] changes only when [nextGlassTone] flips it.
 */
@Stable
class BackdropToneState(themeTone: GlassTone) {
    /** Tone of the app theme the state was last synced to; [tone] returns to it when the theme changes. */
    var themeTone: GlassTone = themeTone
        private set

    var tone: GlassTone by mutableStateOf(themeTone)
        private set

    private val requests = Channel<Unit>(Channel.CONFLATED)

    /** Observes scrolling below it without consuming anything; every step that moved content asks for a sample. */
    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (consumed != Offset.Zero) requests.trySend(Unit)
            return Offset.Zero
        }
    }

    /** Asks for one sample, for content that changed without scrolling (a tab change, a screen coming back). */
    fun requestSample() {
        requests.trySend(Unit)
    }

    /** Follows a theme change: the tone restarts from the new theme's tone until the next sample. */
    fun syncTheme(theme: GlassTone) {
        if (theme == themeTone) return
        themeTone = theme
        tone = theme
    }

    /**
     * Serves sample requests until cancelled: waits for a request, keeps samples [minIntervalMillis] apart, then runs
     * [sample] (mean L* of what is behind the chrome, or null when it cannot be read right now) and updates [tone].
     */
    suspend fun runSampling(
        minIntervalMillis: Long = SampleIntervalMillis,
        now: () -> Long = { SystemClock.uptimeMillis() },
        sample: () -> Float?,
    ) {
        var lastSampleAt: Long? = null
        while (true) {
            requests.receive()
            val wait = sampleDelayMillis(now(), lastSampleAt, minIntervalMillis)
            if (wait > 0L) delay(wait)
            // Requests that arrived while waiting are answered by this sample.
            requests.tryReceive()
            // A failed read counts toward the interval too, so a backdrop that cannot be read is not retried every frame.
            lastSampleAt = now()
            val lightness = sample() ?: continue
            tone = nextGlassTone(tone, lightness)
        }
    }
}

/** Remembers a [BackdropToneState] starting from [themeTone]. */
@Composable
fun rememberBackdropToneState(themeTone: GlassTone): BackdropToneState = remember { BackdropToneState(themeTone) }

/**
 * Mean L* of what [backdrop] shows behind [region] (in the local pixels of [coordinates]), with transparent parts
 * composited over [background]. The region is rendered once into a tiny hardware bitmap
 * ([SampleColumns] x [SampleRows]) and read back; nothing on screen is invalidated. Null when the node is not attached
 * or the render fails. Main thread only.
 */
fun sampleBackdropLightness(
    backdrop: Backdrop,
    coordinates: LayoutCoordinates,
    region: Rect,
    density: Density,
    background: Color,
): Float? {
    if (!coordinates.isAttached || region.width < 1f || region.height < 1f) return null
    val picture = BackdropRegionPicture(backdrop, coordinates, region, density)
    val bitmap = try {
        Bitmap.createBitmap(picture, SampleColumns, SampleRows, Bitmap.Config.ARGB_8888)
    } catch (e: RuntimeException) {
        // A failed hardware render (for example while the window is being torn down) just skips this sample.
        return null
    }
    val pixels = IntArray(SampleColumns * SampleRows)
    bitmap.getPixels(pixels, 0, SampleColumns, 0, 0, SampleColumns, SampleRows)
    bitmap.recycle()
    return meanLightness(pixels, background.toArgb())
}

/**
 * A picture that draws [backdrop] as seen from [region] of [coordinates] when it is played back. Like Compose's own
 * layer snapshot it records nothing up front and asks for hardware playback, since backdrop layers are render nodes;
 * Bitmap.createBitmap scales it down to the requested size.
 */
private class BackdropRegionPicture(
    private val backdrop: Backdrop,
    private val coordinates: LayoutCoordinates,
    private val region: Rect,
    private val density: Density,
) : Picture() {
    private val drawScope = CanvasDrawScope()

    override fun getWidth(): Int = ceil(region.width).toInt()

    override fun getHeight(): Int = ceil(region.height).toInt()

    override fun requiresHardwareAcceleration(): Boolean = true

    override fun beginRecording(width: Int, height: Int): android.graphics.Canvas = android.graphics.Canvas()

    override fun endRecording() = Unit

    override fun draw(canvas: android.graphics.Canvas) {
        if (!coordinates.isAttached) return
        drawScope.draw(density, LayoutDirection.Ltr, Canvas(canvas), Size(region.width, region.height)) {
            translate(-region.left, -region.top) {
                with(backdrop) { drawBackdrop(this@BackdropRegionPicture.density, coordinates) }
            }
        }
    }
}

private fun compositeOver(argb: Int, backgroundArgb: Int): Int {
    val alpha = (argb ushr 24) and 0xFF
    if (alpha == 0xFF) return argb
    fun channel(shift: Int): Int {
        val top = (argb shr shift) and 0xFF
        val bottom = (backgroundArgb shr shift) and 0xFF
        return (top * alpha + bottom * (0xFF - alpha) + 0x7F) / 0xFF
    }
    return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

private fun relativeLuminance(argb: Int): Double {
    fun linear(shift: Int): Double {
        val c = ((argb shr shift) and 0xFF) / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
}

private fun lightnessOf(luminance: Double): Float {
    val epsilon = 216.0 / 24389.0
    val kappa = 24389.0 / 27.0
    val y = luminance.coerceIn(0.0, 1.0)
    val l = if (y > epsilon) 116.0 * cbrt(y) - 16.0 else kappa * y
    return l.toFloat()
}

/** L* below which the content behind glass counts as dark. */
const val ToneDarkBelow = 40f

/** L* above which the content behind glass counts as light. */
const val ToneLightAbove = 60f

/** Shortest time between two samples: at most four per second, only while something asks. */
const val SampleIntervalMillis = 250L

private const val SampleColumns = 16
private const val SampleRows = 4
