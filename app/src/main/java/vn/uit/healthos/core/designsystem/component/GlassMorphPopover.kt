package vn.uit.healthos.core.designsystem.component

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.kyant.shapes.RoundedRectangle
import vn.uit.healthos.core.designsystem.glass.GlassOverlayEntry
import vn.uit.healthos.core.designsystem.glass.GlassStyle
import vn.uit.healthos.core.designsystem.glass.LocalContainerRadius
import vn.uit.healthos.core.designsystem.glass.LocalGlassColors
import vn.uit.healthos.core.designsystem.glass.LocalGlassOverlayHost
import vn.uit.healthos.core.designsystem.glass.LocalInsideGlass
import vn.uit.healthos.core.designsystem.glass.concentricRadius
import vn.uit.healthos.core.designsystem.glass.liquidGlass
import vn.uit.healthos.core.designsystem.glass.rememberInteractiveHighlight
import vn.uit.healthos.core.designsystem.motion.GlassMorphAnchor
import vn.uit.healthos.core.designsystem.motion.GlassMorphController
import vn.uit.healthos.core.designsystem.motion.glassMaterialize
import vn.uit.healthos.core.designsystem.motion.glassMorphAnchor
import vn.uit.healthos.core.designsystem.motion.rememberGlassMorphAnchor
import vn.uit.healthos.core.designsystem.motion.rememberGlassMorphController
import vn.uit.healthos.core.designsystem.motion.morphContentAlpha
import vn.uit.healthos.core.designsystem.motion.originMorphLayer
import vn.uit.healthos.core.designsystem.motion.placeBesideAnchor
import kotlin.math.roundToInt

private val PopoverRadius = 28.dp
private val PopoverPadding = 8.dp
private val PopoverShape = RoundedRectangle(PopoverRadius)
private val PopoverMinWidth = 200.dp
private val PopoverMaxWidth = 320.dp
private val AnchorGap = 8.dp
private val ScreenMargin = 12.dp
private val MenuItemShape = RoundedCornerShape(PopoverRadius - PopoverPadding)

/**
 * A small Liquid Glass platter (menu or confirmation) that grows out of its trigger, the iOS 26 way: [controller]
 * opens it along a J curve from the trigger marked with [anchor] (`Modifier.glassMorphAnchor`), its glass
 * materializes instead of fading, and closing pulls it back into the trigger. Open it with `controller.open()`; it
 * stays drawn while `controller.isShowing`, so the close morph plays out before it leaves.
 *
 * It is placed next to the trigger, on the side with room, and drawn as an overlay of the nearest GlassRoot, so it
 * floats above the tab bar and stays hidden behind the app lock like GlassDialog. While open it behaves as a modal
 * pane: system back, a tap outside it and the TalkBack dismiss action call [onDismissRequest] (normally
 * `controller.close()`); everything behind it is hidden from accessibility services; it announces [paneTitle] and
 * takes keyboard focus. While it closes it no longer reacts, so an action cannot fire twice. With [dimBehind] the
 * screen behind it is dimmed as it opens (for confirmations).
 *
 * The morph values are only read in the layer and draw phases, so opening and closing redraw without recomposing.
 * The glass samples the screen behind it only while the platter is shown. Outside a GlassRoot it falls back to a
 * regular dialog window while open.
 */
@Composable
fun GlassMorphPopover(
    controller: GlassMorphController,
    anchor: GlassMorphAnchor,
    onDismissRequest: () -> Unit,
    paneTitle: String,
    modifier: Modifier = Modifier,
    dimBehind: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val showing by remember(controller) { derivedStateOf { controller.isShowing } }
    if (showing) {
        PopoverHost(controller, anchor, onDismissRequest, paneTitle, modifier, dimBehind, content)
    }
}

@Composable
private fun PopoverHost(
    controller: GlassMorphController,
    anchor: GlassMorphAnchor,
    onDismissRequest: () -> Unit,
    paneTitle: String,
    modifier: Modifier,
    dimBehind: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val host = LocalGlassOverlayHost.current
    if (host == null) {
        if (controller.isOpen) {
            Dialog(onDismissRequest = onDismissRequest) {
                PopoverPanel(
                    paneTitle = paneTitle,
                    onDismissRequest = onDismissRequest,
                    active = true,
                    isOpen = { controller.isOpen },
                    modifier = modifier.liquidGlass(PopoverShape, GlassStyle.Chrome),
                    contentAlpha = null,
                    content = content,
                )
            }
        }
        return
    }
    val overlay: @Composable AnimatedVisibilityScope.() -> Unit = {
        PopoverOverlay(controller, anchor, onDismissRequest, paneTitle, modifier, dimBehind, content)
    }
    val entry = remember { GlassOverlayEntry(fades = false, content = overlay) }
    SideEffect { entry.content = overlay }
    DisposableEffect(host, entry) {
        host.show(entry)
        onDispose { host.hide(entry) }
    }
}

@Composable
private fun PopoverOverlay(
    controller: GlassMorphController,
    anchor: GlassMorphAnchor,
    onDismissRequest: () -> Unit,
    paneTitle: String,
    modifier: Modifier,
    dimBehind: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    // While closing the platter no longer reacts, so a second tap cannot fire an action twice.
    val active = controller.isOpen
    BackHandler(enabled = active) { onDismissRequest() }
    val dark = LocalGlassColors.current.base.luminance() < 0.5f
    val scrim = Color.Black.copy(alpha = if (dark) 0.48f else 0.28f)
    // Window offset of the overlay layer and the platter's final bounds in window coordinates: written in the layout
    // phase, read in layout and in the morph layer.
    val overlayOrigin = remember { mutableStateOf(Offset.Zero) }
    val target = remember { mutableStateOf<Rect?>(null) }
    val glassProgress = remember(controller) { { controller.glassProgress } }
    val morphLayer = remember(controller, anchor) {
        originMorphLayer(origin = { anchor.boundsInWindow() }, target = { target.value }, pathT = { controller.pathT })
    }
    val insets = WindowInsets.safeDrawing

    Box(
        Modifier
            .fillMaxSize()
            .onPlaced { overlayOrigin.value = it.positionInWindow() }
            .then(
                if (dimBehind) {
                    Modifier.drawBehind { drawRect(scrim, alpha = controller.glassProgress.coerceIn(0f, 1f)) }
                } else {
                    Modifier
                },
            )
            .pointerInput(active) {
                // Swallows every touch outside the platter, so nothing behind it reacts; a tap closes it.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false).consume()
                    val up = waitForUpOrCancellation()
                    up?.consume()
                    if (up != null && active) onDismissRequest()
                }
            }
            .clearAndSetSemantics {},
    )
    Layout(
        content = {
            PopoverPanel(
                paneTitle = paneTitle,
                onDismissRequest = onDismissRequest,
                active = active,
                isOpen = { controller.isOpen },
                modifier = modifier.glassMaterialize(
                    progress = glassProgress,
                    shape = PopoverShape,
                    style = GlassStyle.Chrome,
                    layerBlock = morphLayer,
                ),
                contentAlpha = glassProgress,
                content = content,
            )
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val margin = ScreenMargin.toPx()
        val bounds = Rect(
            left = insets.getLeft(this, layoutDirection) + margin,
            top = insets.getTop(this) + margin,
            right = width - insets.getRight(this, layoutDirection) - margin,
            bottom = height - insets.getBottom(this) - margin,
        )
        val placeable = measurables.first().measure(
            Constraints(
                maxWidth = bounds.width.roundToInt().coerceAtLeast(0),
                maxHeight = bounds.height.roundToInt().coerceAtLeast(0),
            ),
        )
        val size = Size(placeable.width.toFloat(), placeable.height.toFloat())
        val origin = overlayOrigin.value
        val anchorBounds = anchor.boundsInWindow()?.translate(-origin)
        val topLeft = if (anchorBounds != null) {
            placeBesideAnchor(anchorBounds, size, bounds, AnchorGap.toPx())
        } else {
            Offset(bounds.center.x - size.width / 2f, bounds.center.y - size.height / 2f)
        }
        val x = topLeft.x.roundToInt()
        val y = topLeft.y.roundToInt()
        target.value = Rect(Offset(x + origin.x, y + origin.y), size)
        layout(width, height) { placeable.place(x, y) }
    }
}

@Composable
private fun PopoverPanel(
    paneTitle: String,
    onDismissRequest: () -> Unit,
    active: Boolean,
    isOpen: () -> Boolean,
    modifier: Modifier,
    contentAlpha: (() -> Float)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(focusRequester) { runCatching { focusRequester.requestFocus() } }
    CompositionLocalProvider(
        LocalOverlayOpen provides isOpen,
        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
        LocalInsideGlass provides true,
        LocalContainerRadius provides concentricRadius(PopoverRadius, PopoverPadding),
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = PopoverMinWidth, max = PopoverMaxWidth)
                .then(modifier)
                .inertWhileClosing(active)
                .semantics {
                    this.paneTitle = paneTitle
                    dismiss {
                        onDismissRequest()
                        true
                    }
                }
                .focusRequester(focusRequester)
                .focusable()
                .verticalScroll(rememberScrollState())
                .padding(PopoverPadding),
        ) {
            Column(
                modifier = if (contentAlpha != null) {
                    Modifier.graphicsLayer { alpha = morphContentAlpha(contentAlpha()) }
                } else {
                    Modifier
                },
                content = content,
            )
        }
    }
}

/**
 * One row of a [GlassMorphPopover] menu: an optional [icon] and a [label] that wraps at large font sizes, at least
 * 48 dp tall, glowing under the finger. Error-coloured when [destructive]. Close the menu in [onClick].
 */
@Composable
fun GlassMenuItem(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    destructive: Boolean = false,
) {
    val highlight = rememberInteractiveHighlight()
    val color = if (destructive) MaterialTheme.colorScheme.error else LocalContentColor.current
    val isOpen = LocalOverlayOpen.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(MenuItemShape)
            .then(highlight.modifier)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = runWhileOpen(isOpen, onClick))
            .then(highlight.gestureModifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        }
        Text(label, style = MaterialTheme.typography.bodyLarge, color = color, modifier = Modifier.weight(1f))
    }
}

/**
 * A [GlassToolbarItem] that opens a glass menu morphing out of it ([GlassMorphPopover]); closing pulls the menu back
 * into the slot, which recoils slightly. While the menu is open the slot splits out of its [GlassToolbar] group.
 * [menu] receives a `close` lambda: call it from each [GlassMenuItem] before running the item's action. [menuTitle]
 * is announced when the menu opens.
 */
@Composable
fun GlassToolbarMenuItem(
    icon: ImageVector,
    contentDescription: String,
    menuTitle: String,
    modifier: Modifier = Modifier,
    menu: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    val anchor = rememberGlassMorphAnchor()
    // Toolbar menus open below and towards the start of the slot, so the landing nudges the slot up and out (towards
    // the end edge; the controller mirrors the direction in right to left layouts).
    val controller = rememberGlassMorphController(recoilDirection = ToolbarRecoilDirection, recoilDistance = 4.dp)
    val recoilLayer = remember(controller) { controller.triggerRecoilLayer() }
    val close = remember(controller) { { controller.close(); Unit } }
    GlassToolbarItem(
        icon = icon,
        contentDescription = contentDescription,
        onClick = { controller.open() },
        modifier = modifier
            .glassMorphAnchor(anchor)
            .graphicsLayer(recoilLayer),
        // The slot splits out of its toolbar group while its menu is open.
        split = controller.isOpen,
    )
    GlassMorphPopover(
        controller = controller,
        anchor = anchor,
        onDismissRequest = close,
        paneTitle = menuTitle,
    ) {
        menu(close)
    }
}

private val ToolbarRecoilDirection = Offset(0.6f, -0.8f)

/**
 * Whether the overlay around the reader is still open, read when an action fires rather than when it was composed.
 * Outside a glass overlay it is always open.
 */
internal val LocalOverlayOpen = staticCompositionLocalOf<() -> Boolean> { { true } }

/**
 * [action], run only while [isOpen] still says the overlay is open. An overlay closes synchronously before its close
 * animation plays, so a second activation that arrives during that animation (a quick second tap, a TalkBack double
 * tap, a keyboard Enter) is dropped instead of running the action again.
 */
internal fun runWhileOpen(isOpen: () -> Boolean, action: () -> Unit): () -> Unit = { if (isOpen()) action() }

/**
 * While an overlay closes ([active] false) its panel no longer reacts by any route: touches are taken before any
 * control sees them, key events are swallowed, its controls leave the accessibility tree (so TalkBack cannot activate
 * them) and the panel cannot take focus.
 */
internal fun Modifier.inertWhileClosing(active: Boolean): Modifier =
    if (active) {
        this
    } else {
        this
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).consume()
                }
            }
            .onPreviewKeyEvent { true }
            .clearAndSetSemantics {}
            .focusProperties { canFocus = false }
    }
