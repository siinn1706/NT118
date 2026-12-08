package vn.uit.healthos.navigation

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation.NavBackStackEntry
import vn.uit.healthos.core.designsystem.motion.LocalSharedBoundsEntry
import vn.uit.healthos.core.designsystem.motion.SharedBoundsEntry
import vn.uit.healthos.core.designsystem.motion.SharedBoundsKey
import vn.uit.healthos.core.designsystem.motion.SharedBoundsSource

/** Names of the pushed screens that grow out of the card that opened them ([SharedBoundsSource] targets). */
object SharedScreens {
    const val LEADERBOARD = "leaderboard"
    const val PPG = "ppg"
    const val PPG_HEART_RATE_TILE = "ppg_heart_rate_tile"
    const val SAFETY = "safety"
    const val FRIENDS = "friends"
    const val SETTINGS = "settings"
}

/** Shared-bounds key for PPG when opened from the Home heart-rate tile, or null when opened from elsewhere on Home. */
internal fun ppgSharedBoundsTarget(fromHeartRateTile: Boolean): String? =
    if (fromHeartRateTile) SharedScreens.PPG_HEART_RATE_TILE else null

internal fun sharedBoundsKey(origin: String?, target: String?): SharedBoundsKey? =
    if (origin != null && target != null) SharedBoundsKey(origin = origin, target = target) else null

/** The current and previous back stack entries, provided by AppNavHost. */
internal class BackStackTop(
    val currentEntryId: () -> String?,
    val previousRoute: () -> String?,
)

internal val LocalBackStackTop = staticCompositionLocalOf { BackStackTop({ null }, { null }) }

/**
 * The card a pushed screen grew out of: the one remembered for its entry ([saved]) if any, otherwise the screen under
 * it, which is the previous back stack entry only while the screen is on top ([isTop]). A screen revealed under
 * another one (a predictive back gesture, where the screen being left is still on top) has no way to tell what is
 * under it, so without a remembered origin it simply has none.
 */
internal fun sharedBoundsOrigin(saved: String?, isTop: Boolean, previousRoute: () -> String?): String? =
    saved ?: if (isTop) previousRoute() else null

private const val SharedBoundsOriginKey = "sharedBoundsOrigin"

/** Content of a destination whose cards can grow into the screens they open ([SharedBoundsSource]). */
@Composable
fun AnimatedContentScope.SharedBoundsOrigin(entry: NavBackStackEntry, content: @Composable () -> Unit) {
    val scope = this
    val value = remember(scope, entry) {
        SharedBoundsEntry(visibilityScope = scope, route = entry.destination.route, openedFrom = null)
    }
    CompositionLocalProvider(LocalSharedBoundsEntry provides value, content = content)
}

/**
 * Content of the pushed screen [entry] named [target] (one of [SharedScreens]). It grows out of the card that opened
 * it when that card's screen is the one below [entry] on the back stack; the origin is read when the screen is first
 * pushed and kept with [entry], so the return still finds the card after the back stack has changed.
 */
@Composable
fun AnimatedContentScope.SharedBoundsScreen(
    entry: NavBackStackEntry,
    target: String?,
    content: @Composable () -> Unit,
) {
    val scope = this
    val top = LocalBackStackTop.current
    val value = remember(scope, entry.id, target) {
        // Kept with the entry, so a screen composed again later (after a predictive back reveals it, or after the
        // process was recreated) still returns to the card that opened it.
        val handle = entry.savedStateHandle
        val origin = sharedBoundsOrigin(
            saved = handle.get<String>(SharedBoundsOriginKey),
            isTop = top.currentEntryId() == entry.id,
            previousRoute = top.previousRoute,
        )
        if (origin != null) handle[SharedBoundsOriginKey] = origin
        SharedBoundsEntry(
            visibilityScope = scope,
            route = null,
            openedFrom = sharedBoundsKey(origin = origin, target = target),
        )
    }
    CompositionLocalProvider(LocalSharedBoundsEntry provides value, content = content)
}
