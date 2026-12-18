package vn.uit.healthos.core.designsystem.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import vn.uit.healthos.core.designsystem.theme.DarkVitalColors
import vn.uit.healthos.core.designsystem.theme.LightVitalColors
import vn.uit.healthos.core.designsystem.theme.LocalReducedMotion
import vn.uit.healthos.core.designsystem.theme.LocalVitalColors
import vn.uit.healthos.core.designsystem.theme.VbMotion
import vn.uit.healthos.core.designsystem.theme.VitalColors
import vn.uit.healthos.core.designsystem.theme.vitalColorFor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

private const val ORB_POINTS = 8
private const val BreathCycles = 2
private const val TWO_PI = (2 * PI).toFloat()

/** Accessible defaults for content rendered on top of [VitalOrb]. */
object VitalOrbDefaults {
    /** Deep teal-black ink for bright orb centres (WCAG AA >= 4.5:1 across all VitalColors bands). */
    val DarkInk = Color(0xFF04201C)

    /** Pure white ink for dark orb regions. */
    val LightInk = Color(0xFFFFFFFF)

    /** Effective orb-centre colour under the top-left radial highlight (`lerp(base, White, 0.21f)`). */
    internal fun centerColorFor(score: Float, colors: VitalColors): Color =
        lerp(vitalColorFor(score, colors), Color.White, ORB_CENTER_HIGHLIGHT_FRACTION)

    /**
     * Returns an accessible foreground colour (`>= 4.5:1` WCAG AA) for text/icons centred on [VitalOrb]
     * at [score] in light (`isDark = false`) or dark (`isDark = true`) mode.
     */
    fun contentColorFor(
        score: Float,
        isDark: Boolean,
        colors: VitalColors = if (isDark) DarkVitalColors else LightVitalColors,
    ): Color {
        val base = vitalColorFor(score, colors)
        val center = centerColorFor(score, colors)
        val darkMin = minOf(contrastRatio(base, DarkInk), contrastRatio(center, DarkInk))
        val lightMin = minOf(contrastRatio(base, LightInk), contrastRatio(center, LightInk))
        return if (darkMin >= lightMin) DarkInk else LightInk
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun relativeLuminance(c: Color): Double {
        fun linear(channel: Float): Double {
            val v = channel.toDouble()
            return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
    }

    private const val ORB_CENTER_HIGHLIGHT_FRACTION = 0.21f
}

/**
 * Soft, breathing blob whose colour follows a 0..1 health [score] (teal = good, amber = watch, coral = alert).
 * Breathing speed follows [breathsPerMinute]; motion stops when [LocalReducedMotion] is enabled.
 * Provides an accessible [LocalContentColor] via [VitalOrbDefaults.contentColorFor] for its overlay [content].
 */
@Composable
fun VitalOrb(
    score: Float,
    modifier: Modifier = Modifier,
    size: Dp = 220.dp,
    breathsPerMinute: Float = 6f,
    contentDescription: String? = null,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val vitalColors = LocalVitalColors.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val reducedMotion = LocalReducedMotion.current
    val color by animateColorAsState(
        targetValue = vitalColorFor(score, vitalColors),
        animationSpec = VbMotion.orSnap(reducedMotion, tween(durationMillis = 600)),
        label = "orbColor",
    )
    val contentColor = VitalOrbDefaults.contentColorFor(score = score, isDark = isDark, colors = vitalColors)
    val motion = if (reducedMotion) 0f else 1f
    val breathMs = (60_000f / breathsPerMinute.coerceIn(2f, 30f) / 2f).toInt()
    // The orb breathes a couple of times when it appears and when the health band changes, then rests: an endless
    // idle animation made every frame redraw the whole screen and the glass sampling it.
    val breathAnim = remember { Animatable(1f) }
    val phaseAnim = remember { Animatable(0f) }
    val band = vitalBand(score)
    LaunchedEffect(band, breathMs, reducedMotion) {
        if (reducedMotion) {
            breathAnim.snapTo(1f)
            phaseAnim.snapTo(0f)
            return@LaunchedEffect
        }
        launch {
            phaseAnim.snapTo(0f)
            phaseAnim.animateTo(TWO_PI, tween(breathMs * 2 * BreathCycles, easing = LinearEasing))
        }
        repeat(BreathCycles) {
            breathAnim.animateTo(0f, tween(breathMs, easing = FastOutSlowInEasing))
            breathAnim.animateTo(1f, tween(breathMs, easing = FastOutSlowInEasing))
        }
    }
    val breath by breathAnim.asState()
    val phase by phaseAnim.asState()

    Box(
        modifier = modifier
            .size(size)
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val radiusMax = this.size.minDimension / 2f
            val scale = 1f - 0.06f * motion * (1f - breath)
            val base = radiusMax * 0.8f * scale
            val wobble = 0.07f * motion

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(color.copy(alpha = 0.32f), Color.Transparent),
                    center = center,
                    radius = radiusMax,
                ),
                radius = radiusMax,
            )

            val points = List(ORB_POINTS) { i ->
                val angle = TWO_PI * i / ORB_POINTS
                val r = base * (1f + wobble * (0.6f * sin(phase * 2f + i * 1.7f) + 0.4f * sin(phase * 3f - i * 0.9f)))
                Offset(center.x + cos(angle) * r, center.y + sin(angle) * r)
            }
            drawPath(
                path = smoothClosedPath(points),
                brush = Brush.radialGradient(
                    colors = listOf(lerp(color, Color.White, 0.45f), color, lerp(color, Color.Black, 0.25f)),
                    center = Offset(center.x - base * 0.3f, center.y - base * 0.35f),
                    radius = base * 1.7f,
                ),
            )
            // Specular sheen so the orb reads as a glass bead lit from the top left.
            val sheenCenter = Offset(center.x - base * 0.28f, center.y - base * 0.5f)
            drawOval(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0f)),
                    center = sheenCenter,
                    radius = base * 0.5f,
                ),
                topLeft = Offset(sheenCenter.x - base * 0.5f, sheenCenter.y - base * 0.28f),
                size = Size(base, base * 0.56f),
            )
        }
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            content()
        }
    }
}

/** Closed Catmull-Rom spline through [points], converted to cubic Bézier segments. */
private fun smoothClosedPath(points: List<Offset>): Path {
    val n = points.size
    return Path().apply {
        moveTo(points[0].x, points[0].y)
        for (i in 0 until n) {
            val p0 = points[(i - 1 + n) % n]
            val p1 = points[i]
            val p2 = points[(i + 1) % n]
            val p3 = points[(i + 2) % n]
            val c1 = p1 + (p2 - p0) / 6f
            val c2 = p2 - (p3 - p1) / 6f
            cubicTo(c1.x, c1.y, c2.x, c2.y, p2.x, p2.y)
        }
        close()
    }
}

/** Coarse health band; the orb breathes again only when the score crosses into another band. */
private fun vitalBand(score: Float): Int = when {
    score.isNaN() -> 0
    score >= 0.7f -> 2
    score >= 0.5f -> 1
    else -> 0
}
