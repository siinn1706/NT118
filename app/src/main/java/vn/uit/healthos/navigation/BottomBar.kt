package vn.uit.healthos.navigation

import androidx.compose.foundation.text.BasicText
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import com.kyant.backdrop.backdrops.LayerBackdrop
import kotlinx.coroutines.CoroutineScope
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.glass.rememberInteractiveHighlight
import vn.uit.healthos.core.designsystem.motion.CollapsingBarBodies
import vn.uit.healthos.core.designsystem.motion.GlassMorphController
import vn.uit.healthos.core.designsystem.motion.GlassMorphPair
import vn.uit.healthos.core.designsystem.motion.LiquidSprings
import vn.uit.healthos.core.designsystem.motion.collapsingBarBlend
import vn.uit.healthos.core.designsystem.motion.collapsingBarBodies
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastFirstOrNull
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import kotlinx.coroutines.launch
import vn.uit.healthos.core.designsystem.glass.DampedDragAnimation
import vn.uit.healthos.core.designsystem.glass.FixedGlassLight
import vn.uit.healthos.core.designsystem.glass.GlassColors
import vn.uit.healthos.core.designsystem.glass.GlassLight
import vn.uit.healthos.core.designsystem.glass.GlassRendering
import vn.uit.healthos.core.designsystem.glass.GlassStyle
import vn.uit.healthos.core.designsystem.glass.GlassTokens
import vn.uit.healthos.core.designsystem.glass.InteractiveHighlight
import vn.uit.healthos.core.designsystem.glass.LocalGlassBackdrops
import vn.uit.healthos.core.designsystem.glass.LocalGlassColors
import vn.uit.healthos.core.designsystem.glass.LocalGlassLight
import vn.uit.healthos.core.designsystem.glass.glassRendering
import vn.uit.healthos.core.designsystem.glass.liquidGlass
import vn.uit.healthos.core.designsystem.theme.LocalReducedMotion
import vn.uit.healthos.core.designsystem.theme.DarkColors
import vn.uit.healthos.core.designsystem.theme.LightColors
import vn.uit.healthos.core.designsystem.theme.VbMotion
import vn.uit.healthos.core.designsystem.glass.lerp
import vn.uit.healthos.core.designsystem.glass.withAppearance
import vn.uit.healthos.core.designsystem.motion.BackdropToneState
import vn.uit.healthos.core.designsystem.motion.GlassTone
import vn.uit.healthos.core.designsystem.motion.ReducedMotionFade
import vn.uit.healthos.core.designsystem.motion.sampleBackdropLightness
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import kotlin.math.abs
import kotlin.math.sign

private val BarInnerPadding = 4.dp
private val LensHeight = GlassTokens.TabBarHeight - BarInnerPadding * 2

/** Vertical space the floating tab bar occupies above the system navigation bar. */
val TabBarFootprint = GlassTokens.TabBarHeight + 16.dp

/** Scale of the tab glyphs: 1 in the visible row, grows with the lens press inside the magnified copy. */
private val LocalTabGlyphScale = staticCompositionLocalOf<() -> Float> { { 1f } }

/**
 * Floating Liquid Glass tab bar in the iOS 26 style, ported from Kyant's LiquidBottomTabs.
 *
 * Layers, bottom to top: the Chrome glass bar holding the real tabs (semantics, clicks); an invisible copy of the
 * bar whose glyphs are tinted with the accent, recorded as a layer; and the selection lens, which samples that copy.
 * At rest the lens shows the accent glyphs of the selected tab on a quiet capsule. On touch down anywhere on the bar
 * the lens lifts (it grows, gains a specular rim, shadow and inner shadow, and refracts the magnified accent glyphs
 * with chromatic aberration); dragging moves it under the finger with velocity squash and stretch while the whole bar
 * rubber-bands a few dp along the drag, and releasing settles it on the nearest tab and selects it.
 *
 * Every animated value is read in layer and draw lambdas only, so the bar never recomposes during an animation, and
 * the modifier chains keep the same shape (alphas animate instead of nodes being added or removed). RTL aware.
 * Snaps instead of springing when reduced motion is on.
 *
 * While [collapsed] returns true (the tab screen scrolled towards its end) the bar is a small glass capsule at its
 * start edge showing only the selected tab's glyph; tapping it calls [onExpand]. On the way there the bar body shrinks
 * on the wide trigger collapse spring while the selected tab travels as a drop on the slower platter spring, so the
 * drop pulls away from the bar through an SDF neck and merges with it in the capsule. Expanding plays the reverse on
 * the splash and close springs, with the drop leading. Only the bodies and glyphs move, read in draw and layer lambdas;
 * the bar's layout box never changes size. Reduced motion jumps between the two forms and fades the new one in.
 * Keyboard or switch focus inside the bar follows it into the new form (the selected tab or the capsule).
 *
 * With a [tone] state the glass follows the brightness of the content behind it: over dark content in a light theme
 * (or light content in a dark theme) it takes the other appearance's glass and glyph colours, crossfading in a quarter
 * of a second. The tone is sampled only while content moves under the bar (see [BackdropToneState]), never while the
 * screen is still. Opaque glass (reduced transparency, Android 10 and 11) keeps the theme colours.
 */
@Composable
fun BottomBar(
    currentDestination: NavDestination?,
    onSelect: (TopLevelDestination) -> Unit,
    modifier: Modifier = Modifier,
    collapsed: () -> Boolean = { false },
    onExpand: () -> Unit = {},
    tone: BackdropToneState? = null,
) {
    val destinations = TopLevelDestination.entries
    val count = destinations.size
    val selectedIndex = destinations.indexOfFirst { currentDestination.isOn(it) }.coerceAtLeast(0)

    val chromeBackdrop = LocalGlassBackdrops.current?.chrome
    val backdrop: Backdrop = chromeBackdrop ?: emptyBackdrop()
    val rendering = glassRendering(chromeBackdrop)
    val themeColors = LocalGlassColors.current
    val scheme = MaterialTheme.colorScheme
    val light = LocalGlassLight.current ?: FixedGlassLight
    val reduced = rememberUpdatedState(LocalReducedMotion.current)

    // Light or dark glass after the content behind the bar; recomposes only when the tone flips and while it fades.
    val themeTone = if (themeColors.base.luminance() < 0.5f) GlassTone.Dark else GlassTone.Light
    val adapts = tone != null && chromeBackdrop != null && rendering != GlassRendering.Solid
    SideEffect { tone?.syncTheme(themeTone) }
    val otherTone = adapts && tone.tone != themeTone
    val toneProgress by animateFloatAsState(
        targetValue = if (otherTone) 1f else 0f,
        animationSpec = tween(
            if (reduced.value) GlassMorphController.ReducedMotionFadeMs else VbMotion.MEDIUM_MS,
            easing = LinearEasing,
        ),
        label = "tabBarTone",
    )
    val otherColors = remember(themeColors, themeTone) { themeColors.withAppearance(dark = themeTone == GlassTone.Light) }
    val colors = when (toneProgress) {
        0f -> themeColors
        1f -> otherColors
        else -> lerp(themeColors, otherColors, toneProgress)
    }
    val otherGlyph = if (themeTone == GlassTone.Dark) LightColors.onSurface else DarkColors.onSurface
    val glyphColor = lerp(scheme.onSurface, otherGlyph, toneProgress)
    val accent = lerp(scheme.primary, scheme.inversePrimary, toneProgress)
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val tabsLayer = rememberLayerBackdrop()
    val lensBackdrop = rememberCombinedBackdrop(backdrop, tabsLayer)

    val scope = rememberCoroutineScope()
    // Raw horizontal drag distance; the bar follows a few dp of it (rubber band), see [panelShift].
    val panelDrag = remember { Animatable(0f) }
    val animation = remember(scope, count) {
        DampedDragAnimation(
            animationScope = scope,
            initialValue = selectedIndex.toFloat(),
            valueRange = 0f..(count - 1).toFloat(),
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = PressedLensScale,
            reducedMotion = { reduced.value },
            onDrag = { _, _ -> },
        )
    }
    val density = LocalDensity.current
    val highlight = remember(scope, animation, isLtr, count, density) {
        InteractiveHighlight(
            animationScope = scope,
            reducedMotion = { reduced.value },
            // The glow sits on the lens, not under the raw finger position.
            position = { size, _ ->
                with(density) {
                    val geometry = TabGeometry(size.width, BarInnerPadding.toPx(), count, isLtr)
                    Offset(
                        geometry.lensCenterX(animation.value) + panelShift(panelDrag.value, size.width),
                        size.height / 2f,
                    )
                }
            },
        )
    }

    // Selection made elsewhere (a tab click, back navigation): the lens travels there, lifting on the way.
    LaunchedEffect(animation, selectedIndex) {
        if (animation.targetValue.fastRoundToInt() != selectedIndex) animation.animateToValue(selectedIndex.toFloat())
    }

    // Both rows span the whole bar, so the bar width is their own width.
    val panelLayer: GraphicsLayerScope.() -> Unit = remember(panelDrag) {
        { translationX = panelShift(panelDrag.value, size.width) }
    }
    val barPressLayer: GraphicsLayerScope.() -> Unit = remember(animation) {
        {
            val scale = lerp(1f, 1f + 16.dp.toPx() / size.width.coerceAtLeast(1f), animation.pressProgress)
            scaleX = scale
            scaleY = scale
        }
    }
    val copySurface = remember(backdrop, rendering, colors, animation) {
        tabCopySurface(backdrop, rendering, colors, animation)
    }
    val lens = remember(lensBackdrop, rendering, animation, isLtr, count, panelDrag, colors, light) {
        selectionLens(lensBackdrop, rendering, animation, isLtr, count, panelDrag, colors, light)
    }

    // Collapse progress of the bar body and of the selected-tab drop: 0 expanded, 1 collapsed. Their different springs
    // are what pull the two apart and merge them again.
    val isCollapsed = collapsed()
    val barT = remember { Animatable(if (isCollapsed) 1f else 0f, CollapseVisibilityThreshold) }
    val dropT = remember { Animatable(if (isCollapsed) 1f else 0f, CollapseVisibilityThreshold) }
    val reducedFade = remember { ReducedMotionFade() }
    // Input focus (keyboard, switch access) inside the bar when its form starts to change is handed to the same place
    // in the new form once it has settled: the selected tab, or the capsule.
    val barFocus = remember { BarFocus() }
    val selectedTabFocus = remember { FocusRequester() }
    val capsuleFocus = remember { FocusRequester() }
    LaunchedEffect(isCollapsed) {
        // The old form is still composed here; the change of form only starts with the animation below.
        barFocus.restore = barFocus.restore || barFocus.inside
        val target = if (isCollapsed) 1f else 0f
        // Already there (first composition): starting a no-op spring would flash the morphing form for a frame.
        if (barT.value == target && dropT.value == target) return@LaunchedEffect
        if (reduced.value) {
            barT.snapTo(target)
            dropT.snapTo(target)
            // The new form fades in instead of morphing.
            reducedFade.restart()
        } else {
            val barSpring = if (isCollapsed) LiquidSprings.WideTriggerCollapse else LiquidSprings.WideTriggerSplash
            val dropSpring = if (isCollapsed) LiquidSprings.OpenPlatter else LiquidSprings.ClosePlatter
            launch { barT.animateTo(target, barSpring.spec(CollapseVisibilityThreshold)) }
            dropT.animateTo(target, dropSpring.spec(CollapseVisibilityThreshold))
        }
    }
    // Recomposes only when the form changes, never on animation frames.
    val form by remember(barT, dropT) {
        derivedStateOf {
            when {
                barT.isRunning || dropT.isRunning -> BarForm.Morphing
                barT.value >= 0.5f -> BarForm.Collapsed
                else -> BarForm.Expanded
            }
        }
    }
    val barSize = remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(form) {
        if (form == BarForm.Morphing || !barFocus.restore) return@LaunchedEffect
        barFocus.restore = false
        (if (form == BarForm.Expanded) selectedTabFocus else capsuleFocus).requestFocus()
    }

    // Plain holder, not state: the coordinates are only read when a sample runs.
    val barCoordinates = remember { BarCoordinates() }
    if (adapts) {
        LaunchedEffect(tone, chromeBackdrop, density, themeColors, isLtr) {
            tone.runSampling {
                val coordinates = barCoordinates.value ?: return@runSampling null
                val size = coordinates.size
                val capsule = with(density) { CollapsedTabBarWidth.toPx() }.coerceAtMost(size.width.toFloat())
                // Only the glass that is actually there: the whole bar, or the capsule at its start edge.
                val region = when {
                    form != BarForm.Collapsed -> Rect(0f, 0f, size.width.toFloat(), size.height.toFloat())
                    isLtr -> Rect(0f, 0f, capsule, size.height.toFloat())
                    else -> Rect(size.width - capsule, 0f, size.width.toFloat(), size.height.toFloat())
                }
                sampleBackdropLightness(chromeBackdrop, coordinates, region, density, themeColors.base)
            }
        }
        LaunchedEffect(tone, form) {
            if (form != BarForm.Morphing) tone.requestSample()
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = GlassTokens.TabBarMargin, vertical = 8.dp)
            .height(GlassTokens.TabBarHeight)
            .onSizeChanged { barSize.value = it }
            .onPlaced {
                val first = barCoordinates.value == null
                barCoordinates.value = it
                if (first) tone?.requestSample()
            }
            .graphicsLayer { alpha = reducedFade.alpha }
            .onFocusChanged { barFocus.inside = it.hasFocus },
        contentAlignment = Alignment.CenterStart,
    ) {
        CompositionLocalProvider(LocalGlassColors provides colors) {
            when (form) {
                BarForm.Morphing -> MorphingBar(
                    destinations = destinations,
                    selectedIndex = selectedIndex,
                    barSize = barSize,
                    barT = barT,
                    dropT = dropT,
                    isLtr = isLtr,
                    backdrop = chromeBackdrop,
                    accent = accent,
                    glyphColor = glyphColor,
                    restFill = lensRestFill(colors),
                )
                BarForm.Collapsed -> CollapsedTabCapsule(
                    destination = destinations[selectedIndex],
                    accent = accent,
                    backdrop = chromeBackdrop,
                    onExpand = onExpand,
                    focusRequester = capsuleFocus,
                )
                BarForm.Expanded -> ExpandedBarLayers(
                    destinations = destinations,
                    selectedIndex = selectedIndex,
                    accent = accent,
                    glyphColor = glyphColor,
                    rendering = rendering,
                    chromeBackdrop = chromeBackdrop,
                    animation = animation,
                    highlight = highlight,
                    panelDrag = panelDrag,
                    panelLayer = panelLayer,
                    barPressLayer = barPressLayer,
                    copySurface = copySurface,
                    lens = lens,
                    tabsLayer = tabsLayer,
                    isLtr = isLtr,
                    reduced = reduced,
                    scope = scope,
                    onSelect = onSelect,
                    selectedTabFocus = selectedTabFocus,
                )
            }
        }
    }
}

private enum class BarForm { Expanded, Morphing, Collapsed }

/** Last placement of the bar box, kept outside snapshot state. */
private class BarCoordinates {
    var value: LayoutCoordinates? = null
}

/** Whether input focus is inside the bar, and whether the next settled form should take it back. Not state. */
private class BarFocus {
    var inside: Boolean = false
    var restore: Boolean = false
}

/** The interactive, expanded bar: glass with the real tabs, the accent copy for the lens, and the lens itself. */
@Composable
private fun ExpandedBarLayers(
    destinations: List<TopLevelDestination>,
    selectedIndex: Int,
    accent: Color,
    glyphColor: Color,
    rendering: GlassRendering,
    chromeBackdrop: Backdrop?,
    animation: DampedDragAnimation,
    highlight: InteractiveHighlight,
    panelDrag: Animatable<Float, AnimationVector1D>,
    panelLayer: GraphicsLayerScope.() -> Unit,
    barPressLayer: GraphicsLayerScope.() -> Unit,
    copySurface: Modifier,
    lens: Modifier,
    tabsLayer: LayerBackdrop,
    isLtr: Boolean,
    reduced: State<Boolean>,
    scope: CoroutineScope,
    onSelect: (TopLevelDestination) -> Unit,
    selectedTabFocus: FocusRequester,
) {
    val count = destinations.size
    val currentSelected by rememberUpdatedState(selectedIndex)
    val currentOnSelect by rememberUpdatedState(onSelect)
    // The bar can collapse under a finger that is still down; do not leave the lens lifted for when it comes back.
    DisposableEffect(animation, highlight) {
        onDispose {
            if (animation.pressProgress > 0f) animation.release()
            if (highlight.pressProgress > 0f) highlight.release()
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Touch handling for the whole bar: lift on touch down, drag the lens, settle on release. The parent sees
            // events after the tabs, never consumes the down or a tap (so tab clicks and accessibility actions keep
            // working) and consumes a horizontal drag past the touch slop, which cancels the click under the finger.
            .pointerInput(animation, highlight, isLtr, count) {
                awaitEachGesture {
                    val geometry = TabGeometry(size.width.toFloat(), BarInnerPadding.toPx(), count, isLtr)
                    val down = awaitFirstDown(requireUnconsumed = false)
                    animation.press()
                    highlight.press(down.position)
                    val touched = geometry.indexAt(down.position.x)
                    // Grabbing the lens keeps the finger where it held it; elsewhere the lens comes to the finger.
                    val grab = (animation.value - touched).takeIf { abs(it) < 0.5f } ?: 0f
                    var dragging = false
                    var travelled = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.fastFirstOrNull { it.id == down.id } ?: break
                        if (change.changedToUpIgnoreConsumed() || !change.pressed) break
                        val dx = change.positionChange().x
                        travelled += dx
                        if (!dragging && abs(travelled) > viewConfiguration.touchSlop) dragging = true
                        if (dragging) {
                            change.consume()
                            val target = (geometry.indexAt(change.position.x) + grab)
                                .fastCoerceIn(0f, (count - 1).toFloat())
                            animation.updateValue(target)
                            scope.launch { panelDrag.snapTo(panelDrag.value + dx) }
                        }
                    }
                    animation.release()
                    highlight.release()
                    scope.launch {
                        if (reduced.value) panelDrag.snapTo(0f) else panelDrag.animateTo(0f, PanelSpring)
                    }
                    if (dragging) {
                        val target = animation.targetValue.fastRoundToInt().coerceIn(0, count - 1)
                        animation.animateToValue(target.toFloat())
                        if (target != currentSelected) currentOnSelect(destinations[target])
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        // 1. The bar with the real, accessible tabs.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .graphicsLayer(panelLayer)
                .liquidGlass(
                    shape = Capsule(),
                    style = GlassStyle.Chrome,
                    backdrop = chromeBackdrop,
                    layerBlock = barPressLayer,
                )
                .then(highlight.modifier)
                .padding(BarInnerPadding)
                .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            destinations.forEachIndexed { index, destination ->
                val isSelected = index == selectedIndex
                TabItem(
                    destination = destination,
                    selected = isSelected,
                    color = if (rendering == GlassRendering.Solid && isSelected) accent else glyphColor,
                    onClick = { onSelect(destination) },
                    focusRequester = if (isSelected) selectedTabFocus else null,
                )
            }
        }

        // 2. Invisible copy of the bar with accent glyphs, only recorded for the lens to sample and magnify.
        CompositionLocalProvider(
            LocalTabGlyphScale provides { lerp(1f, MagnifiedGlyphScale, animation.pressProgress) },
        ) {
            Row(
                modifier = Modifier
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(tabsLayer)
                    .graphicsLayer(panelLayer)
                    .then(copySurface)
                    .height(LensHeight)
                    .fillMaxWidth()
                    .padding(horizontal = BarInnerPadding)
                    .graphicsLayer(colorFilter = ColorFilter.tint(accent)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                destinations.forEachIndexed { index, destination ->
                    TabItem(destination = destination, selected = index == selectedIndex, color = accent, onClick = null)
                }
            }
        }

        // 3. The selection lens, drawn last, samples the bar copy. It has no pointer input, so touches reach the tabs.
        Box(
            Modifier
                .padding(horizontal = BarInnerPadding)
                .then(lens)
                .height(LensHeight)
                .fillMaxWidth(1f / count),
        )
    }
}

/** Horizontal layout of the tabs inside a bar [barWidth] px wide with [inner] px of padding at each end. */
private class TabGeometry(val barWidth: Float, val inner: Float, val count: Int, val isLtr: Boolean) {
    val tabWidth: Float = ((barWidth - inner * 2f) / count).coerceAtLeast(1f)

    /** Fractional tab index whose centre is under [x] (bar coordinates). */
    fun indexAt(x: Float): Float {
        val fromStart = if (isLtr) x else barWidth - x
        return (fromStart - inner) / tabWidth - 0.5f
    }

    /** Centre of the lens in bar coordinates for a fractional [value]. */
    fun lensCenterX(value: Float): Float {
        val fromStart = inner + (value + 0.5f) * tabWidth
        return if (isLtr) fromStart else barWidth - fromStart
    }
}

/** The few dp the whole bar follows a drag, easing out towards the bar width. */
private fun Density.panelShift(drag: Float, barWidth: Float): Float {
    if (barWidth <= 0f) return 0f
    val fraction = (drag / barWidth).fastCoerceIn(-1f, 1f)
    return 4.dp.toPx() * fraction.sign * EaseOut.transform(abs(fraction))
}

/**
 * Surface of the invisible bar copy: the same frosted glass as the bar, whose own lens grows with the press so the
 * glyphs bend as they are magnified. Opaque fill when glass renders solid.
 */
private fun tabCopySurface(
    backdrop: Backdrop,
    rendering: GlassRendering,
    colors: GlassColors,
    animation: DampedDragAnimation,
): Modifier = if (rendering == GlassRendering.Solid) {
    Modifier.background(colors.solidFill, Capsule())
} else {
    Modifier.drawBackdrop(
        backdrop = backdrop,
        shape = { Capsule() },
        effects = {
            val progress = animation.pressProgress
            vibrancy()
            blur(8.dp.toPx())
            lens(24.dp.toPx() * progress, 24.dp.toPx() * progress)
        },
        highlight = null,
        shadow = null,
        // Only the lens reads this copy, and only while pressed: at rest, sampling and blurring the whole screen into
        // an invisible layer cost a full extra screen draw on every frame.
        onDrawBackdrop = { drawBackdrop -> if (animation.pressProgress > 0f) drawBackdrop() },
        onDrawSurface = { drawRect(colors.chromeFill) },
    )
}

/**
 * The selection lens. Shadow, inner shadow and rim are always present and fade with the press, so the node chain never
 * changes shape mid-animation. The squash and stretch come from the drag velocity.
 */
private fun selectionLens(
    backdrop: Backdrop,
    rendering: GlassRendering,
    animation: DampedDragAnimation,
    isLtr: Boolean,
    count: Int,
    panelDrag: Animatable<Float, *>,
    colors: GlassColors,
    light: GlassLight,
): Modifier {
    val restFill = lensRestFill(colors)
    val translate = Modifier.graphicsLayer {
        // The lens box is laid out at the start edge and is exactly one tab wide.
        val tabWidth = size.width
        val barWidth = tabWidth * count + BarInnerPadding.toPx() * 2f
        val travel = animation.value * tabWidth
        translationX = (if (isLtr) travel else -travel) + panelShift(panelDrag.value, barWidth)
    }
    if (rendering == GlassRendering.Solid) {
        // Honour reduced transparency / Android 10-11: flat capsule indicator with no backdrop sampling or lens shader.
        return translate.background(restFill, Capsule())
    }
    return translate
        .drawBackdrop(
            backdrop = backdrop,
            shape = { Capsule() },
            effects = {
                val progress = animation.pressProgress
                lens(10.dp.toPx() * progress, 14.dp.toPx() * progress, chromaticAberration = true)
            },
            highlight = {
                Highlight(
                    width = GlassTokens.Hairline,
                    alpha = animation.pressProgress,
                    style = HighlightStyle.Default(angle = light.angle, falloff = 1.5f),
                )
            },
            shadow = { Shadow(radius = 12.dp, color = colors.shadow, alpha = animation.pressProgress) },
            innerShadow = {
                val progress = animation.pressProgress
                InnerShadow(radius = 8.dp * progress, alpha = progress)
            },
            layerBlock = {
                val velocity = animation.velocity / 10f
                scaleX = animation.scaleX / (1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f))
                scaleY = animation.scaleY * (1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f))
            },
            // At rest the lens is a flat tinted pill: skip drawing (and re-rendering) the sampled backdrop until pressed.
            onDrawBackdrop = { drawBackdrop -> if (animation.pressProgress > 0f) drawBackdrop() },
            onDrawSurface = {
                val progress = animation.pressProgress
                drawRect(restFill, alpha = 1f - progress)
                drawRect(Color.Black.copy(alpha = 0.03f * progress))
            },
        )
}

/** Quiet pill the selection lens shows at rest. */
private fun lensRestFill(colors: GlassColors): Color =
    if (colors.base.luminance() < 0.5f) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)

/**
 * The bar between its two forms: the bar body and the selected-tab drop are one SDF union ([GlassMorphPair]), the
 * other tabs fade out inside the shrinking body and the drop carries the selected glyph while its label fades. Not
 * interactive and hidden from accessibility services; it only lasts for the spring.
 */
@Composable
private fun MorphingBar(
    destinations: List<TopLevelDestination>,
    selectedIndex: Int,
    barSize: State<IntSize>,
    barT: Animatable<Float, AnimationVector1D>,
    dropT: Animatable<Float, AnimationVector1D>,
    isLtr: Boolean,
    backdrop: Backdrop?,
    accent: Color,
    glyphColor: Color,
    restFill: Color,
) {
    val density = LocalDensity.current
    val count = destinations.size
    val bodies: () -> CollapsingBarBodies = remember(barSize, barT, dropT, isLtr, count, selectedIndex, density) {
        {
            val size = barSize.value
            with(density) {
                collapsingBarBodies(
                    barWidth = size.width.toFloat(),
                    barHeight = size.height.toFloat(),
                    inner = BarInnerPadding.toPx(),
                    count = count,
                    selected = selectedIndex,
                    isLtr = isLtr,
                    collapsedWidth = CollapsedTabBarWidth.toPx(),
                    barT = barT.value,
                    dropT = dropT.value,
                )
            }
        }
    }
    val bar = remember(bodies) { { bodies().bar } }
    val drop = remember(bodies) { { bodies().drop } }
    val blend = remember(barT, dropT, density) {
        { collapsingBarBlend(barT.value, dropT.value, with(density) { GlassMorphController.MaxBlendRadius.toPx() }) }
    }
    val slotWidth = with(density) {
        ((barSize.value.width - BarInnerPadding.toPx() * 2f) / count).coerceAtLeast(0f).toDp()
    }
    GlassMorphPair(
        first = bar,
        second = drop,
        blendRadius = blend,
        modifier = Modifier.fillMaxSize().clearAndSetSemantics {},
        style = GlassStyle.Chrome,
        backdrop = backdrop,
    ) {
        // The resting pill of the selection lens fades as the drop leaves its slot.
        Box(
            Modifier.matchParentSize().drawBehind {
                val alpha = (1f - dropT.value).fastCoerceIn(0f, 1f)
                if (alpha > 0f) {
                    val rect = drop()
                    drawRoundRect(
                        color = restFill,
                        topLeft = rect.topLeft,
                        size = rect.size,
                        cornerRadius = CornerRadius(rect.minDimension / 2f),
                        alpha = alpha,
                    )
                }
            },
        )
        // The other tabs fade out early, clipped to the shrinking body.
        Row(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer { alpha = (1f - barT.value / OtherTabsFadeEnd).fastCoerceIn(0f, 1f) }
                .drawWithContent {
                    val rect = bar()
                    clipRect(rect.left, rect.top, rect.right, rect.bottom) { this@drawWithContent.drawContent() }
                }
                .padding(BarInnerPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            destinations.forEachIndexed { index, destination ->
                if (index == selectedIndex) {
                    Spacer(Modifier.weight(1f))
                } else {
                    TabItem(destination = destination, selected = false, color = glyphColor, onClick = null)
                }
            }
        }
        DropGlyph(
            destination = destinations[selectedIndex],
            width = slotWidth,
            accent = accent,
            drop = drop,
            dropT = dropT,
        )
    }
}

/** The selected tab's glyph riding the drop; its label fades and the icon settles in the centre of the capsule. */
@Composable
private fun BoxScope.DropGlyph(
    destination: TopLevelDestination,
    width: Dp,
    accent: Color,
    drop: () -> Rect,
    dropT: Animatable<Float, AnimationVector1D>,
) {
    val density = LocalDensity.current
    // How far the icon sits above the centre of the column because of the label below it.
    val iconLift = remember { mutableFloatStateOf(0f) }
    Column(
        modifier = Modifier
            // Placed at the absolute top left; the drop rect is in absolute coordinates too.
            .align(AbsoluteAlignment.TopLeft)
            .size(width, LensHeight)
            .graphicsLayer {
                val rect = drop()
                val t = dropT.value.fastCoerceIn(0f, 1f)
                translationX = rect.center.x - size.width / 2f
                translationY = rect.center.y - size.height / 2f + iconLift.floatValue * t
            },
        verticalArrangement = Arrangement.spacedBy(TabGlyphSpacing, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TabGlyph(
            destination = destination,
            selected = true,
            color = accent,
            labelModifier = Modifier
                .onSizeChanged { iconLift.floatValue = (it.height + with(density) { TabGlyphSpacing.toPx() }) / 2f }
                .graphicsLayer { alpha = (1f - dropT.value * 2f).fastCoerceIn(0f, 1f) },
        )
    }
}

/** The collapsed bar: a glass capsule with the selected tab's glyph that expands the bar when tapped. */
@Composable
private fun CollapsedTabCapsule(
    destination: TopLevelDestination,
    accent: Color,
    backdrop: Backdrop?,
    onExpand: () -> Unit,
    focusRequester: FocusRequester,
) {
    val highlight = rememberInteractiveHighlight()
    val pressLayer = remember(highlight) { highlight.pressLayerBlock(bulge = 6.dp) }
    val description = stringResource(R.string.nav_tab_bar_collapsed, stringResource(destination.label))
    val expandLabel = stringResource(R.string.nav_tab_bar_expand)
    Box(
        modifier = Modifier
            .width(CollapsedTabBarWidth)
            .fillMaxHeight()
            .liquidGlass(shape = Capsule(), style = GlassStyle.Chrome, backdrop = backdrop, layerBlock = pressLayer)
            .then(highlight.modifier)
            .focusRequester(focusRequester)
            .clickable(
                interactionSource = null,
                indication = null,
                onClickLabel = expandLabel,
                role = Role.Button,
                onClick = onExpand,
            )
            .then(highlight.gestureModifier)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = destination.selectedIcon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(TabIconSize),
        )
    }
}

@Composable
private fun RowScope.TabItem(
    destination: TopLevelDestination,
    selected: Boolean,
    color: Color,
    onClick: (() -> Unit)?,
    focusRequester: FocusRequester? = null,
) {
    val glyphScale = LocalTabGlyphScale.current
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .then(
                if (onClick != null) {
                    Modifier.selectable(
                        selected = selected,
                        interactionSource = null,
                        indication = null,
                        role = Role.Tab,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .graphicsLayer {
                val scale = glyphScale()
                scaleX = scale
                scaleY = scale
            },
        verticalArrangement = Arrangement.spacedBy(TabGlyphSpacing, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TabGlyph(destination = destination, selected = selected, color = color)
    }
}

/** Icon over label of one tab. */
@Composable
private fun TabGlyph(
    destination: TopLevelDestination,
    selected: Boolean,
    color: Color,
    labelModifier: Modifier = Modifier,
) {
    Icon(
        imageVector = if (selected) destination.selectedIcon else destination.icon,
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(TabIconSize),
    )
    // Shrinks instead of truncating when the user's font size is large (Dynamic Type style).
    BasicText(
        text = stringResource(destination.label),
        modifier = labelModifier,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = color),
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 11.sp, stepSize = 0.5.sp),
    )
}

fun NavDestination?.isOn(destination: TopLevelDestination): Boolean =
    this?.hierarchy?.any { it.hasRoute(destination.route::class) } == true

/** Lens size while pressed relative to its resting size (78dp over 56dp, as in Kyant's catalog). */
private const val PressedLensScale = 78f / 56f
private const val MagnifiedGlyphScale = 1.2f
private val PanelSpring = spring(1f, 300f, 0.5f)

/** Width of the collapsed tab bar capsule (as tall as the bar, so well over the 48dp touch target). */
private val CollapsedTabBarWidth = 72.dp
private val TabIconSize = 24.dp
private val TabGlyphSpacing = 1.dp

/** Share of the collapse after which the unselected tabs are gone. */
private const val OtherTabsFadeEnd = 0.4f
private const val CollapseVisibilityThreshold = 0.001f
