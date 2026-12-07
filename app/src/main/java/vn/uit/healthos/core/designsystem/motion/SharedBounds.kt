package vn.uit.healthos.core.designsystem.motion

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import vn.uit.healthos.core.designsystem.glass.GlassTokens
import vn.uit.healthos.core.designsystem.theme.LocalReducedMotion

/**
 * Identifies a card on screen [origin] (its navigation route) that opens the screen named [target]. Keys carry the
 * origin so that cards on two tabs opening the same screen never morph into each other during a tab crossfade.
 */
@Immutable
data class SharedBoundsKey(val origin: String, val target: String)

/** The back button of a screen opened from the card with [screen], which grows out of that same card. */
private data class SharedBackButtonKey(val screen: SharedBoundsKey)

/**
 * How the current navigation destination takes part in card-to-screen transitions: its [visibilityScope] (the
 * NavHost's AnimatedContentScope), its own [route] when its cards can open screens, and [openedFrom], the card it grew
 * out of, when it is a pushed screen.
 */
@Immutable
class SharedBoundsEntry(
    val visibilityScope: AnimatedVisibilityScope,
    val route: String?,
    val openedFrom: SharedBoundsKey?,
)

/** The [SharedTransitionScope] around the NavHost, or null where screens are shown without one (previews, tests). */
val LocalSharedTransitionScope = staticCompositionLocalOf<SharedTransitionScope?> { null }

/** The destination the content belongs to; see [SharedBoundsEntry]. */
val LocalSharedBoundsEntry = compositionLocalOf<SharedBoundsEntry?> { null }

/**
 * A card that grows into the screen named [target] when tapped: the card and the opened screen share bounds, so the
 * screen expands out of the card and shrinks back into it on return, and the screen's round back button morphs out of
 * the card too. [shape] clips the moving bounds. Without a shared transition scope or with reduced motion the card is
 * plain and the screens just crossfade.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun SharedBoundsSource(
    target: String,
    modifier: Modifier = Modifier,
    shape: Shape = GlassTokens.CardShape,
    content: @Composable () -> Unit,
) {
    val shared = LocalSharedTransitionScope.current
    val entry = LocalSharedBoundsEntry.current
    val route = entry?.route
    val reducedMotion = LocalReducedMotion.current
    var card: Modifier = Modifier
    var backTwin: Modifier = Modifier
    if (shared != null && entry != null && route != null && !reducedMotion) {
        val key = SharedBoundsKey(route, target)
        with(shared) {
            card = Modifier.sharedBounds(
                sharedContentState = rememberSharedContentState(key),
                animatedVisibilityScope = entry.visibilityScope,
                boundsTransform = LiquidBoundsTransform,
                clipInOverlayDuringTransition = OverlayClip(shape),
            )
            backTwin = Modifier.sharedBounds(
                sharedContentState = rememberSharedContentState(SharedBackButtonKey(key)),
                animatedVisibilityScope = entry.visibilityScope,
                boundsTransform = LiquidBoundsTransform,
                resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
            )
        }
    }
    Box(modifier.then(card), propagateMinConstraints = true) {
        content()
        // An empty twin of the card the back button of the opened screen morphs out of.
        Box(Modifier.matchParentSize().then(backTwin))
    }
}

/**
 * Shared bounds for the root of a pushed screen that grew out of a card ([SharedBoundsEntry.openedFrom]), clipped to
 * [shape] while it moves. Plain [Modifier] when the screen was not opened from a card or motion is reduced.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun sharedScreenBoundsModifier(shape: Shape = GlassTokens.CardShape): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return Modifier
    val entry = LocalSharedBoundsEntry.current ?: return Modifier
    val key = entry.openedFrom ?: return Modifier
    if (LocalReducedMotion.current) return Modifier
    return with(shared) {
        Modifier.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = entry.visibilityScope,
            boundsTransform = LiquidBoundsTransform,
            clipInOverlayDuringTransition = OverlayClip(shape),
        )
    }
}

/**
 * Shared bounds for the round back button of a pushed screen that grew out of a card: the button is remeasured from
 * the card's bounds down to its circle (and back on return), so its glass morphs out of the card.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun sharedBackButtonBoundsModifier(): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return Modifier
    val entry = LocalSharedBoundsEntry.current ?: return Modifier
    val key = entry.openedFrom ?: return Modifier
    if (LocalReducedMotion.current) return Modifier
    return with(shared) {
        Modifier.sharedBounds(
            sharedContentState = rememberSharedContentState(SharedBackButtonKey(key)),
            animatedVisibilityScope = entry.visibilityScope,
            boundsTransform = LiquidBoundsTransform,
            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
        )
    }
}

/**
 * Spring for shared bounds moving from [initial] to [target]: growing (a card opening its screen) flies like a
 * platter opening, shrinking (the screen returning into its card) like a platter closing.
 */
fun sharedBoundsSpring(initial: Rect, target: Rect): LiquidSpring =
    if (target.width * target.height >= initial.width * initial.height) {
        LiquidSprings.OpenPlatter
    } else {
        LiquidSprings.ClosePlatter
    }

private val LiquidBoundsTransform = BoundsTransform { initial, target ->
    sharedBoundsSpring(initial, target).spec(Rect.VisibilityThreshold)
}
