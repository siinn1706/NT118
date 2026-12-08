package vn.uit.healthos.core.designsystem.motion

import androidx.compose.ui.geometry.Rect

/** The two glass bodies of a toolbar group while one slot splits out of it: the rest of the group and the slot. */
data class ToolbarSplitBodies(val body: Rect, val slot: Rect) {
    /** Horizontal shift of the split slot from its laid out position, for its icon. */
    fun slotShift(laidOut: Rect): Float = slot.center.x - laidOut.center.x
}

/**
 * Geometry of slot [slot] splitting out of a toolbar capsule [group] (both in the same absolute pixel coordinates) at
 * progress [t]: 0 merged, 1 split; it may overshoot slightly.
 *
 * Merged, the slot is the end cap of the capsule, so the union of the two bodies is exactly the group. Split, the
 * slot is its own circle pushed [travel] px outwards and the body is a capsule around the remaining slots only.
 * Only a slot at either end of a group with other slots can split: a lone slot or a slot in the middle returns null.
 */
fun toolbarSplitBodies(group: Rect, slot: Rect, travel: Float, t: Float): ToolbarSplitBodies? {
    if (slot.width <= 0f || group.width <= 0f) return null
    val startInset = slot.left - group.left
    val endInset = group.right - slot.right
    // An end slot only has the group's padding between it and that end; another slot fills the other side.
    val edge = slot.width / 2f
    val atLeft = startInset < edge && endInset >= edge
    val atRight = endInset < edge && startInset >= edge
    if (!atLeft && !atRight) return null

    val mergedSlot: Rect
    val splitSlot: Rect
    val splitBody: Rect
    if (atLeft) {
        mergedSlot = Rect(group.left, group.top, slot.right + startInset, group.bottom)
        splitSlot = slot.translate(-travel, 0f)
        splitBody = Rect(slot.right - startInset, group.top, group.right, group.bottom)
    } else {
        mergedSlot = Rect(slot.left - endInset, group.top, group.right, group.bottom)
        splitSlot = slot.translate(travel, 0f)
        splitBody = Rect(group.left, group.top, slot.left + endInset, group.bottom)
    }
    return ToolbarSplitBodies(body = lerpRect(group, splitBody, t), slot = lerpRect(mergedSlot, splitSlot, t))
}

/**
 * Smooth-union radius between a splitting slot and its group: zero merged and split, so both resting shapes are
 * exact, and [maxBlend] halfway, where the slot pulls away through a neck.
 */
fun toolbarSplitBlend(t: Float, maxBlend: Float): Float = collapsingBarBlend(t, t, maxBlend)
