package vn.uit.healthos.core.designsystem.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.kyant.backdrop.Backdrop
import com.kyant.shapes.Capsule
import kotlinx.coroutines.flow.first
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.glass.GlassStyle
import vn.uit.healthos.core.designsystem.glass.GlassTokens
import vn.uit.healthos.core.designsystem.glass.LocalGlassBackdrops
import vn.uit.healthos.core.designsystem.glass.LocalInsideGlass
import vn.uit.healthos.core.designsystem.glass.glassInset
import vn.uit.healthos.core.designsystem.glass.liquidGlass
import vn.uit.healthos.core.designsystem.glass.rememberInteractiveHighlight
import vn.uit.healthos.core.designsystem.motion.GlassMorphController
import vn.uit.healthos.core.designsystem.motion.GlassMorphPair
import vn.uit.healthos.core.designsystem.motion.LiquidSpring
import vn.uit.healthos.core.designsystem.motion.LiquidSprings
import vn.uit.healthos.core.designsystem.motion.ReducedMotionFade
import vn.uit.healthos.core.designsystem.motion.ToolbarSplitBodies
import vn.uit.healthos.core.designsystem.motion.toolbarSplitBlend
import vn.uit.healthos.core.designsystem.motion.toolbarSplitBodies
import vn.uit.healthos.core.designsystem.theme.LocalReducedMotion
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 44dp circular Liquid Glass button for toolbar actions (back, close, more), in the Chrome style with a 48dp touch
 * target. Glows under the finger and swells elastically. Inside glass it draws as an inset circle.
 */
@Composable
fun GlassIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = LocalGlassBackdrops.current?.chrome,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val shape = Capsule()
    val highlight = rememberInteractiveHighlight()
    val pressLayer = remember(highlight) { highlight.pressLayerBlock(bulge = 6.dp) }
    val surface = if (LocalInsideGlass.current) {
        Modifier.glassInset(shape, layerBlock = pressLayer)
    } else {
        Modifier.liquidGlass(shape = shape, style = GlassStyle.Chrome, backdrop = backdrop, layerBlock = pressLayer)
    }
    val onSurface = MaterialTheme.colorScheme.onSurface
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .size(GlassTokens.NavButtonSize)
            .then(surface)
            .then(highlight.modifier)
            .clickable(
                interactionSource = null,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .then(if (enabled) highlight.gestureModifier else Modifier)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides if (enabled) onSurface else onSurface.copy(alpha = 0.38f),
        ) {
            content()
        }
    }
}

/**
 * Grouped toolbar capsule (the iOS 26 GlassEffectContainer idiom): one Chrome glass surface samples the backdrop once
 * and holds several [GlassToolbarItem] slots, instead of a row of separate glass buttons.
 *
 * A slot at either end of the group splits out of it while it is busy (a spinning refresh) or while its menu is open:
 * the group and the slot are drawn as one smooth-union glass body ([GlassMorphPair]) that pulls apart through a neck
 * and merges back when the slot is done. At rest the group is a single capsule again. One slot splits at a time.
 */
@Composable
fun GlassToolbar(
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = LocalGlassBackdrops.current?.chrome,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = Capsule()
    if (LocalInsideGlass.current) {
        // Nested in another glass surface: an inset capsule, without its own backdrop sample to split.
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Row(
                modifier = modifier.glassInset(shape).padding(2.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
        return
    }
    val group = remember { GlassToolbarGroup() }
    // Recomposes only when the group starts or stops being split, never on animation frames.
    val split by remember(group) { derivedStateOf { group.isSplit } }
    CompositionLocalProvider(
        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
        LocalGlassToolbarGroup provides group,
    ) {
        Box(modifier.onPlaced { group.groupCoordinates = it }) {
            // With reduced motion the glass jumps to its new form and fades in; the icons stay put and legible.
            val glassFade = Modifier.matchParentSize().graphicsLayer { alpha = group.reducedFade.alpha }
            if (split) {
                SplitToolbarGlass(group = group, backdrop = backdrop, modifier = glassFade)
            } else {
                Box(glassFade.liquidGlass(shape = shape, style = GlassStyle.Chrome, backdrop = backdrop))
            }
            Row(
                modifier = Modifier.padding(2.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

/**
 * The group while a slot splits out: one [GlassMorphPair] for the rest of the group and the slot. It is drawn wider
 * than the group by the split travel on both sides, so the slot can leave the group's bounds.
 */
@Composable
private fun SplitToolbarGlass(group: GlassToolbarGroup, backdrop: Backdrop?, modifier: Modifier) {
    val density = LocalDensity.current
    val travel = with(density) { ToolbarSplitTravel.toPx() }
    // The glass box is wider than the group by a whole number of pixels on each side.
    val extra = travel.roundToInt()
    val maxBlend = with(density) { GlassMorphController.MaxBlendRadius.toPx() }
    val body = remember(group, travel, extra) {
        { group.bodies(travel)?.body?.translate(extra.toFloat(), 0f) ?: Rect.Zero }
    }
    val slot = remember(group, travel, extra) {
        { group.bodies(travel)?.slot?.translate(extra.toFloat(), 0f) ?: Rect.Zero }
    }
    val blend = remember(group, maxBlend) { { toolbarSplitBlend(group.progress, maxBlend) } }
    GlassMorphPair(
        first = body,
        second = slot,
        blendRadius = blend,
        style = GlassStyle.Chrome,
        backdrop = backdrop,
        modifier = modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(
                Constraints.fixed(constraints.maxWidth + extra * 2, constraints.maxHeight),
            )
            layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(-extra, 0) }
        },
    )
}

/**
 * Shared state of one [GlassToolbar]: where the group and its splitting slot are laid out and how far the slot has
 * split. Positions are plain fields read in draw and layer lambdas; only [progress] and the owner are snapshot state.
 */
@Stable
internal class GlassToolbarGroup {
    var groupCoordinates: LayoutCoordinates? = null

    private var owner: GlassToolbarSlot? by mutableStateOf(null)
    private val split = Animatable(0f, SplitVisibilityThreshold)

    /** Fade that replaces the split and merge morph when reduced motion is on. */
    val reducedFade = ReducedMotionFade()

    /** 0 merged, 1 split; overshoots slightly. */
    val progress: Float get() = split.value

    /** True while a slot is split or on its way out or back. */
    val isSplit: Boolean get() = owner != null && (split.isRunning || split.value != 0f)

    /** Bodies of the group and the split slot in the group's local pixels, or null when nothing can split. */
    fun bodies(travel: Float): ToolbarSplitBodies? {
        val slotRect = laidOutSlot(owner ?: return null) ?: return null
        val groupCoords = groupCoordinates ?: return null
        return toolbarSplitBodies(Rect(Offset.Zero, groupCoords.size.toSize()), slotRect, travel, split.value)
    }

    /** Horizontal shift of [slot]'s icon while it is split out; 0 for every other slot. */
    fun shiftOf(slot: GlassToolbarSlot, travel: Float): Float {
        if (owner !== slot) return 0f
        val laidOut = laidOutSlot(slot) ?: return 0f
        return bodies(travel)?.slotShift(laidOut) ?: 0f
    }

    /**
     * Splits [slot] out. While another slot is split out (or merging back) it waits for the group to be free, so a
     * menu opened during a refresh still splits once the refresh has merged back; cancelling the call stops waiting.
     */
    suspend fun detach(slot: GlassToolbarSlot, reducedMotion: Boolean) {
        // A slot that is busy from its first frame is not laid out yet.
        if (slot.coordinates == null) withFrameNanos { }
        // Checked again after every wake-up: another waiting slot may have taken the group first.
        while (true) {
            val current = owner
            if (current == null || current === slot) break
            snapshotFlow { owner }.first { it == null || it === slot }
        }
        if (toolbarSplitBodies(groupRect() ?: return, laidOutSlot(slot) ?: return, 1f, 1f) == null) return
        // Taken before suspending so no other waiting slot can claim the group in between.
        val fresh = owner == null
        owner = slot
        if (fresh) split.snapTo(0f)
        moveTo(1f, LiquidSprings.OpenPlatter, reducedMotion)
    }

    /** Merges [slot] back into the group if it is the one split out. */
    suspend fun attach(slot: GlassToolbarSlot, reducedMotion: Boolean) {
        if (owner !== slot) return
        moveTo(0f, LiquidSprings.ClosePlatter, reducedMotion)
        owner = null
    }

    /** Forgets [slot] at once when it leaves the toolbar; the group is a single capsule again. */
    fun release(slot: GlassToolbarSlot) {
        if (owner === slot) owner = null
    }

    private suspend fun moveTo(target: Float, spring: LiquidSpring, reducedMotion: Boolean) {
        if (reducedMotion) {
            if (split.value == target) return
            split.snapTo(target)
            reducedFade.restart()
        } else {
            split.animateTo(target, spring.spec(SplitVisibilityThreshold))
        }
    }

    private fun groupRect(): Rect? = groupCoordinates?.let { Rect(Offset.Zero, it.size.toSize()) }

    private fun laidOutSlot(slot: GlassToolbarSlot): Rect? {
        val groupCoords = groupCoordinates ?: return null
        val slotCoords = slot.coordinates ?: return null
        if (!groupCoords.isAttached || !slotCoords.isAttached) return null
        return groupCoords.localBoundingBoxOf(slotCoords, clipBounds = false)
    }
}

/** One slot of a [GlassToolbarGroup], identified by instance. */
internal class GlassToolbarSlot {
    var coordinates: LayoutCoordinates? = null
}

internal val LocalGlassToolbarGroup = staticCompositionLocalOf<GlassToolbarGroup?> { null }

/**
 * One 44dp icon slot inside a [GlassToolbar]: glows under the finger, icon dips slightly while pressed.
 *
 * While [busy] the icon spins (for a refresh in progress) and, at either end of a group with other slots, the slot
 * splits out of the group as its own glass circle; it merges back when the work is done. [split] splits it out
 * without spinning, for a slot whose menu is open. With reduced motion the icon does not spin and the split is
 * immediate, its glass fading in over 150 ms instead of morphing.
 */
@Composable
fun GlassToolbarItem(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
    busy: Boolean = false,
    split: Boolean = false,
) {
    val highlight = rememberInteractiveHighlight()
    val color = when {
        !enabled -> LocalContentColor.current.copy(alpha = 0.38f)
        tint.isSpecified -> tint
        else -> LocalContentColor.current
    }
    val reducedMotion = LocalReducedMotion.current
    val group = LocalGlassToolbarGroup.current
    val slot = remember { GlassToolbarSlot() }
    val detached = busy || split
    if (group != null) {
        LaunchedEffect(group, detached) {
            if (detached) group.detach(slot, reducedMotion) else group.attach(slot, reducedMotion)
        }
        DisposableEffect(group) {
            onDispose {
                group.release(slot)
                slot.coordinates = null
            }
        }
    }
    val travel = with(LocalDensity.current) { ToolbarSplitTravel.toPx() }
    val spin = rememberBusySpin(busy && !reducedMotion)
    val busyLabel = stringResource(R.string.state_refreshing)
    Box(
        modifier = modifier
            .onPlaced { slot.coordinates = it }
            .graphicsLayer { translationX = group?.shiftOf(slot, travel) ?: 0f }
            .minimumInteractiveComponentSize()
            .size(GlassTokens.NavButtonSize)
            .clip(Capsule())
            .then(highlight.modifier)
            .clickable(
                interactionSource = null,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .then(if (enabled) highlight.gestureModifier else Modifier)
            .semantics {
                this.contentDescription = contentDescription
                if (busy) stateDescription = busyLabel
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier
                .size(22.dp)
                .graphicsLayer {
                    val s = 1f - 0.08f * highlight.pressProgress
                    scaleX = s
                    scaleY = s
                    rotationZ = spin.value
                },
        )
    }
}

/**
 * Rotation of a busy icon in degrees: full turns while [spinning], then it finishes the current turn and rests at 0.
 * Nothing runs while idle.
 */
@Composable
private fun rememberBusySpin(spinning: Boolean): Animatable<Float, AnimationVector1D> {
    val spin = remember { Animatable(0f) }
    LaunchedEffect(spinning) {
        if (spinning) {
            while (true) {
                spin.animateTo(spin.value + 360f, tween(BusyTurnMillis, easing = LinearEasing))
            }
        } else if (spin.value % 360f != 0f) {
            spin.animateTo(ceil(spin.value / 360f) * 360f, LiquidSprings.Selection.spec())
            spin.snapTo(0f)
        }
    }
    return spin
}

/** How far a slot travels out of its group when it splits. */
private val ToolbarSplitTravel = 10.dp
private const val SplitVisibilityThreshold = 0.001f
private const val BusyTurnMillis = 900

/**
 * Large title header for tab screens (iOS large navigation title): a 34sp bold title with an optional subtitle on the
 * start side and an optional grouped [GlassToolbar] of actions on the end side. Place it as the first item of the
 * screen's scrolling content so it scrolls away like on iOS.
 */
@Composable
fun LargeTitleHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
        }
        if (actions != null) GlassToolbar(content = actions)
    }
}
