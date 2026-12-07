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
    const val SAFETY = "safety"
    const val FRIENDS = "friends"
    const val SETTINGS = "settings"
}

/** Route of the destination under the current one on the back stack, provided by AppNavHost. */
internal val LocalPreviousRoute = staticCompositionLocalOf<() -> String?> { { null } }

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
 * Content of the pushed screen named [target] (one of [SharedScreens]). It grows out of the card that opened it when
 * that card's screen is the one below it on the back stack; the origin is read once, when the screen first appears,
 * so the return still finds the card after the back stack has changed.
 */
@Composable
fun AnimatedContentScope.SharedBoundsScreen(target: String, content: @Composable () -> Unit) {
    val scope = this
    val previousRoute = LocalPreviousRoute.current
    val value = remember(scope, target) {
        val origin = previousRoute()
        SharedBoundsEntry(
            visibilityScope = scope,
            route = null,
            openedFrom = origin?.let { SharedBoundsKey(origin = it, target = target) },
        )
    }
    CompositionLocalProvider(LocalSharedBoundsEntry provides value, content = content)
}
