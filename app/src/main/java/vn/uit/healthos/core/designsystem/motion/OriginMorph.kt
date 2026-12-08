package vn.uit.healthos.core.designsystem.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.toSize

/**
 * Remembers where a trigger (a button) is, so a platter, menu or dialog can grow out of it. Attach it to the trigger
 * with [glassMorphAnchor]; the bounds are only computed when [boundsInWindow] is asked for (when a morph starts or
 * runs), so a trigger in scrolling content costs nothing while it scrolls.
 */
@Stable
class GlassMorphAnchor {
    private var coordinates: LayoutCoordinates? = null
    private var lastBounds: Rect? = null

    internal fun attach(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
    }

    /** Bounds of the trigger in window coordinates; the last known bounds once it left the screen, null if never laid out. */
    fun boundsInWindow(): Rect? {
        val current = coordinates
        if (current != null && current.isAttached) {
            lastBounds = Rect(current.positionInWindow(), current.size.toSize())
        }
        return lastBounds
    }
}

/** Remembers a [GlassMorphAnchor] for one trigger. */
@Composable
fun rememberGlassMorphAnchor(): GlassMorphAnchor = remember { GlassMorphAnchor() }

/**
 * Marks this element as the trigger [anchor] points at. Place it before any graphicsLayer of the trigger (press bulge,
 * recoil) so the anchor sees the trigger at rest.
 */
fun Modifier.glassMorphAnchor(anchor: GlassMorphAnchor): Modifier = onPlaced { anchor.attach(it) }

/** Uniform scale of a platter at travel [pathT]: [GlassMorphController.ClosedPlatterScale] inside its trigger, 1 when open. */
fun morphPlatterScale(pathT: Float): Float {
    val closed = GlassMorphController.ClosedPlatterScale
    return closed + (1f - closed) * pathT.coerceAtLeast(0f)
}

/**
 * Translation that moves a platter laid out at [target] to its point on the J curve that starts at the centre of
 * [origin] (the trigger), at travel [pathT]: the full distance back to the trigger at 0, nothing at 1.
 */
fun originMorphOffset(origin: Rect, target: Rect, pathT: Float): Offset =
    jCurve(origin.center, target.center, pathT) - target.center

/**
 * Window-space bounds of the morphing platter at travel [pathT] as it travels along the J curve from [origin] to
 * [target] and scales with [morphPlatterScale].
 */
fun morphPlatterRect(origin: Rect, target: Rect, pathT: Float): Rect {
    val center = jCurve(origin.center, target.center, pathT)
    val scale = morphPlatterScale(pathT)
    val halfW = target.width * scale / 2f
    val halfH = target.height * scale / 2f
    return Rect(center.x - halfW, center.y - halfH, center.x + halfW, center.y + halfH)
}

/**
 * Layer block for a platter laid out at [target] (window coordinates) that grows out of [origin] (window coordinates):
 * it travels the J curve and scales with [morphPlatterScale] at [pathT]. Every value is read when the layer is
 * updated, so a running morph only redraws. Without an origin or a target the platter only scales in place.
 */
fun originMorphLayer(
    origin: () -> Rect?,
    target: () -> Rect?,
    pathT: () -> Float,
): GraphicsLayerScope.() -> Unit = {
    val t = pathT()
    val from = origin()
    val to = target()
    if (from != null && to != null) {
        val offset = originMorphOffset(from, to, t)
        translationX = offset.x
        translationY = offset.y
    } else {
        translationX = 0f
        translationY = 0f
    }
    val scale = morphPlatterScale(t)
    scaleX = scale
    scaleY = scale
}

/**
 * Opacity of the labels inside a platter at glass presence [glassProgress]: they appear only once the glass is dense
 * (second half of the way in) and leave first on the way out, so text never floats over half-formed glass.
 */
fun morphContentAlpha(glassProgress: Float): Float = ((glassProgress - 0.5f) * 2f).coerceIn(0f, 1f)

/**
 * Top-left corner for a platter of [size] that opens next to [anchor], inside [bounds] (all in the same coordinates),
 * [gap] away from the anchor.
 *
 * Horizontally it lines up with the anchor's end edge when the anchor sits in the end half of [bounds] (a toolbar
 * button at the top right opens its menu leftwards) and with its start edge otherwise. Vertically it opens below the
 * anchor when it fits, above when only that fits, and otherwise on the roomier side; it is always kept inside
 * [bounds] as far as its size allows.
 */
fun placeBesideAnchor(anchor: Rect, size: Size, bounds: Rect, gap: Float): Offset {
    val preferredX = if (anchor.center.x >= bounds.center.x) anchor.right - size.width else anchor.left
    val x = clampStart(preferredX, size.width, bounds.left, bounds.right)

    val below = anchor.bottom + gap
    val above = anchor.top - gap - size.height
    val preferredY = when {
        below + size.height <= bounds.bottom -> below
        above >= bounds.top -> above
        bounds.bottom - anchor.bottom >= anchor.top - bounds.top -> below
        else -> above
    }
    val y = clampStart(preferredY, size.height, bounds.top, bounds.bottom)
    return Offset(x, y)
}

/** Keeps a span of [length] starting at [start] inside [min]..[max]; pinned to [min] when it is longer than the room. */
private fun clampStart(start: Float, length: Float, min: Float, max: Float): Float =
    if (length >= max - min) min else start.coerceIn(min, max - length)
