package vn.uit.healthos.core.designsystem.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

/**
 * Decides from vertical scroll deltas whether floating chrome (the tab bar) should be collapsed, with hysteresis so
 * small scrolls and jitter never flip it: the content must travel [collapseAfterPx] in one direction towards its end
 * to collapse, and [expandAfterPx] back towards its start to expand. A reversal restarts the count. Pulling past the
 * start edge (the screen is at its top) expands at once.
 *
 * Deltas follow nested scroll: negative y moves towards the end of the content (the finger travels up).
 */
class ScrollCollapseHysteresis(private val collapseAfterPx: Float, private val expandAfterPx: Float) {

    init {
        require(collapseAfterPx > 0f && expandAfterPx > 0f) { "Thresholds must be positive" }
    }

    var collapsed: Boolean = false
        private set

    private var travelled = 0f

    /**
     * Feeds one scroll step: [consumedY] is what the content scrolled, [unconsumedY] what was left over at an edge.
     * Returns [collapsed] after the step.
     */
    fun onScroll(consumedY: Float, unconsumedY: Float): Boolean {
        if (unconsumedY > 0f) {
            // Pulled down with nothing left to scroll: the content is at its top.
            travelled = 0f
            collapsed = false
            return collapsed
        }
        if (consumedY == 0f) return collapsed
        if (travelled != 0f && (travelled > 0f) != (consumedY > 0f)) travelled = 0f
        travelled += consumedY
        if (!collapsed && travelled <= -collapseAfterPx) {
            collapsed = true
            travelled = 0f
        } else if (collapsed && travelled >= expandAfterPx) {
            collapsed = false
            travelled = 0f
        }
        return collapsed
    }

    /** Back to expanded with no travel counted. */
    fun reset() {
        travelled = 0f
        collapsed = false
    }
}

/**
 * Shared collapse signal for floating chrome. Attach [nestedScrollConnection] to a container of scrolling screens
 * (with `Modifier.nestedScroll`): every scrollable inside reports to it, so screens need no code of their own. It only
 * observes, it never consumes scroll. [collapsed] changes only when a threshold is crossed, never per scroll frame.
 * While [enabled] is false, scrolling is ignored.
 */
@Stable
class ChromeCollapseState(collapseAfterPx: Float, expandAfterPx: Float) {
    private val hysteresis = ScrollCollapseHysteresis(collapseAfterPx, expandAfterPx)

    var collapsed: Boolean by mutableStateOf(false)
        private set

    var enabled: Boolean = true

    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (enabled) {
                val next = hysteresis.onScroll(consumed.y, available.y)
                if (next != collapsed) collapsed = next
            }
            return Offset.Zero
        }
    }

    /** Expands, for a tap on the collapsed chrome, a tab change or a screen coming back. */
    fun expand() {
        hysteresis.reset()
        if (collapsed) collapsed = false
    }
}

/** Remembers a [ChromeCollapseState] with thresholds in dp. */
@Composable
fun rememberChromeCollapseState(
    collapseAfter: Dp = DefaultCollapseAfter,
    expandAfter: Dp = DefaultExpandAfter,
): ChromeCollapseState {
    val density = LocalDensity.current
    return remember(density, collapseAfter, expandAfter) {
        with(density) { ChromeCollapseState(collapseAfter.toPx(), expandAfter.toPx()) }
    }
}

/** Scroll towards the end needed to collapse the tab bar. */
val DefaultCollapseAfter: Dp = 48.dp

/** Scroll back towards the start needed to expand it again. */
val DefaultExpandAfter: Dp = 32.dp

/** The two glass bodies of a collapsing bar: the bar itself and the drop that carries the selected item. */
data class CollapsingBarBodies(val bar: Rect, val drop: Rect)

/**
 * Geometry of a floating bar [barWidth] x [barHeight] px collapsing into a capsule [collapsedWidth] px wide at its
 * start edge. The bar body shrinks from full width towards the capsule as [barT] goes from 0 to 1; the drop moves from
 * the slot of item [selected] (one of [count] equal slots inside [inner] px of padding) to the capsule as [dropT] goes
 * from 0 to 1. Both may overshoot slightly. Absolute (left to right) pixel coordinates; [isLtr] picks the start edge.
 */
fun collapsingBarBodies(
    barWidth: Float,
    barHeight: Float,
    inner: Float,
    count: Int,
    selected: Int,
    isLtr: Boolean,
    collapsedWidth: Float,
    barT: Float,
    dropT: Float,
): CollapsingBarBodies {
    val capsuleWidth = collapsedWidth.coerceAtMost(barWidth)
    val collapsed = if (isLtr) {
        Rect(0f, 0f, capsuleWidth, barHeight)
    } else {
        Rect(barWidth - capsuleWidth, 0f, barWidth, barHeight)
    }
    val full = Rect(0f, 0f, barWidth, barHeight)
    val slots = count.coerceAtLeast(1)
    val slotWidth = ((barWidth - inner * 2f) / slots).coerceAtLeast(0f)
    val fromStart = inner + selected.coerceIn(0, slots - 1) * slotWidth
    val slotLeft = if (isLtr) fromStart else barWidth - fromStart - slotWidth
    val slot = Rect(slotLeft, inner, slotLeft + slotWidth, barHeight - inner)
    return CollapsingBarBodies(bar = lerpRect(full, collapsed, barT), drop = lerpRect(slot, collapsed, dropT))
}

/**
 * Smooth-union radius between the bar and its drop: zero at rest (expanded or collapsed), so the resting shapes stay
 * exact, and [maxBlend] halfway through, where the drop pulls away from the shrinking bar through a neck.
 */
fun collapsingBarBlend(barT: Float, dropT: Float, maxBlend: Float): Float {
    val m = ((barT + dropT) / 2f).coerceIn(0f, 1f)
    return maxBlend * 4f * m * (1f - m)
}

internal fun lerpRect(from: Rect, to: Rect, t: Float): Rect {
    val left = lerp(from.left, to.left, t)
    val right = lerp(from.right, to.right, t)
    val top = lerp(from.top, to.top, t)
    val bottom = lerp(from.bottom, to.bottom, t)
    return Rect(left, top, maxOf(left, right), maxOf(top, bottom))
}
