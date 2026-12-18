package vn.uit.healthos.core.designsystem.glass

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import vn.uit.healthos.core.designsystem.theme.LocalReducedMotion
import vn.uit.healthos.core.designsystem.theme.VbMotion

/**
 * Root of the glass world: paints the ambient backdrop once, records it as a layer and exposes it through
 * [LocalGlassBackdrops]; provides the tilt-driven [LocalGlassLight]; hosts in-window overlays such as GlassDialog
 * ([LocalGlassOverlayHost]) above [content]. Screens draw on top with a transparent background.
 *
 * Roots can be nested (for example a screen previewing another theme): the aurora is laid out in window coordinates
 * so nested roots line up with their parent, and the parent's light sensor is reused.
 *
 * [foreground] is drawn above the overlays (the app lock screen). While [overlaysSuppressed] is true the overlays are
 * not composed at all, so they cannot be seen, focused or tapped, and they no longer hide [content] from
 * accessibility services; they come back unchanged when it turns false.
 */
@Composable
fun GlassRoot(
    modifier: Modifier = Modifier,
    overlaysSuppressed: Boolean = false,
    foreground: @Composable BoxScope.() -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    val background = rememberLayerBackdrop()
    val contentLayer = rememberLayerBackdrop()
    val backdrops = remember(background) { GlassBackdrops(background = background, chrome = background) }
    val parentLight = LocalGlassLight.current
    val light = parentLight ?: rememberGlassLight(enabled = !LocalReducedMotion.current)
    val host = remember { GlassOverlayHost() }
    val overlayBackdrop = rememberCombinedBackdrop(background, contentLayer)
    val overlayBackdrops = remember(overlayBackdrop) { GlassBackdrops(overlayBackdrop, overlayBackdrop) }
    SideEffect { host.suppressed = overlaysSuppressed }

    Box(modifier.fillMaxSize()) {
        AmbientBackground(Modifier.fillMaxSize().layerBackdrop(background))
        CompositionLocalProvider(
            LocalGlassBackdrops provides backdrops,
            LocalGlassLight provides light,
            LocalGlassOverlayHost provides host,
            LocalOverlaysSuppressed provides overlaysSuppressed,
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .layerBackdrop(contentLayer)
                    // A modal overlay hides everything behind it from accessibility services and keyboard focus, like
                    // a real dialog window.
                    .then(
                        if (host.hasModal && !overlaysSuppressed) {
                            Modifier
                                .clearAndSetSemantics {}
                                .focusProperties { onEnter = { cancelFocusChange() } }
                                .focusGroup()
                        } else {
                            Modifier
                        },
                    ),
            ) {
                content()
            }
            if (!overlaysSuppressed) {
                CompositionLocalProvider(LocalGlassBackdrops provides overlayBackdrops) {
                    GlassOverlayLayer(host)
                }
            }
            // A dialog opened from the foreground falls back to its own window, which stays above everything.
            CompositionLocalProvider(LocalGlassOverlayHost provides null) {
                foreground()
            }
        }
    }
}

/**
 * Static aurora of soft accent-coloured light behind every screen. It gives glass something to refract; it is kept
 * still on purpose so that frosted cards do not have to re-render every frame. Blobs are placed in window
 * coordinates, so the background is continuous across nested roots. With an empty aurora only the base is painted.
 */
@Composable
fun AmbientBackground(modifier: Modifier = Modifier) {
    val colors = LocalGlassColors.current
    val windowInfo = LocalWindowInfo.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    Spacer(
        modifier
            .onPlaced { origin = it.positionInWindow() }
            .drawWithCache {
                val window = windowInfo.containerSize
                val w = if (window.width > 0) window.width.toFloat() else size.width
                val h = if (window.height > 0) window.height.toFloat() else size.height
                val topLeft = origin
                val blobs = if (colors.aurora.isEmpty()) {
                    emptyList()
                } else {
                    AuroraLayout.mapIndexed { index, (fx, fy, fr) ->
                        val color = colors.aurora[index % colors.aurora.size]
                        val center = Offset(w * fx, h * fy)
                        val radius = w * fr
                        Triple(
                            Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), center = center, radius = radius),
                            center,
                            radius,
                        )
                    }
                }
                onDrawBehind {
                    // Painted over the whole window (also outside this node when nested) so no seam shows.
                    translate(-topLeft.x, -topLeft.y) {
                        drawRect(colors.base, size = Size(w, h))
                        blobs.forEach { (brush, center, radius) ->
                            drawCircle(brush = brush, radius = radius, center = center)
                        }
                    }
                }
            },
    )
}

/** Blob centres and radii as fractions of the window (x, y of the centre, radius relative to the width). */
private val AuroraLayout = listOf(
    Triple(0.05f, 0.04f, 0.85f),
    Triple(1.0f, 0.34f, 0.75f),
    Triple(0.0f, 0.70f, 0.72f),
    Triple(0.95f, 1.0f, 0.80f),
)

/** Overlays (dialogs) drawn inside the nearest [GlassRoot], above its content, in the same window. */
val LocalGlassOverlayHost = staticCompositionLocalOf<GlassOverlayHost?> { null }

/**
 * True while the enclosing [GlassRoot] is suppressing overlays (e.g. while `AppLockOverlay` is active).
 * Separate-window sheets such as `ModalBottomSheet` observe this so they never draw or vibrate over the lock screen.
 */
val LocalOverlaysSuppressed = compositionLocalOf { false }

/** Keeps the overlays shown by GlassDialog and GlassMorphPopover. One per [GlassRoot]. */
@Stable
class GlassOverlayHost internal constructor() {
    internal val entries = mutableStateListOf<GlassOverlayEntry>()

    /** True while at least one modal overlay is shown or entering. */
    val hasModal: Boolean get() = entries.any { it.visibility.targetState }

    internal fun show(entry: GlassOverlayEntry) {
        if (entry !in entries) entries.add(entry)
        entry.visibility.targetState = true
    }

    /** Set while the root does not draw its overlays; a dialog closed meanwhile then leaves without an animation. */
    internal var suppressed = false
        set(value) {
            field = value
            if (value) entries.removeAll { !it.visibility.targetState }
        }

    internal fun hide(entry: GlassOverlayEntry) {
        entry.visibility.targetState = false
        if (suppressed) entries.remove(entry)
    }
}

/**
 * One overlay; [content] is refreshed on every recomposition of its owner and kept for the exit animation. With
 * [fades] false the layer adds no fade of its own: the overlay materializes its glass itself, from its
 * AnimatedVisibilityScope transition or while its owner keeps it shown.
 */
internal class GlassOverlayEntry(
    val fades: Boolean = true,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    val visibility = MutableTransitionState(false)
    var content by mutableStateOf(content)
}

@Composable
private fun GlassOverlayLayer(host: GlassOverlayHost) {
    val reducedMotion = LocalReducedMotion.current
    host.entries.forEach { entry ->
        key(entry) {
            AnimatedVisibility(
                visibleState = entry.visibility,
                enter = if (entry.fades) fadeIn(VbMotion.orSnap(reducedMotion, VbMotion.enter())) else EnterTransition.None,
                exit = if (entry.fades) fadeOut(VbMotion.orSnap(reducedMotion, VbMotion.exit())) else ExitTransition.None,
            ) {
                entry.content(this)
            }
            if (entry.visibility.isIdle && !entry.visibility.currentState && !entry.visibility.targetState) {
                LaunchedEffect(entry) { host.entries.remove(entry) }
            }
        }
    }
}
