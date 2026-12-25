package vn.uit.healthos.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import dagger.hilt.android.EntryPointAccessors
import vn.uit.healthos.BuildConfig
import vn.uit.healthos.core.network.ApiImageLoader
import vn.uit.healthos.core.network.ApiImageLoaderEntryPoint
import vn.uit.healthos.core.network.isTrustedApiImageUrl
import vn.uit.healthos.core.network.resolveApiImageUrl

/**
 * Renders a trusted first-party meal photo or user avatar using the authenticated [ApiImageLoader] when its
 * resolved URL matches [isTrustedApiImageUrl], or the unauthenticated Coil loader otherwise. Shows [fallback]
 * when [url] is blank, while loading, or if loading fails.
 */
@Composable
fun TrustedApiImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    fallback: @Composable BoxScope.() -> Unit,
) {
    val resolvedUrl = remember(url) {
        url?.trim()?.takeIf { it.isNotEmpty() }?.let { resolveApiImageUrl(it, BuildConfig.HEALTHOS_BASE_URL) }
    }
    val needsAuth = remember(resolvedUrl) {
        resolvedUrl != null && isTrustedApiImageUrl(resolvedUrl, BuildConfig.HEALTHOS_BASE_URL)
    }
    val apiImageLoader = rememberApiImageLoader()
    val canLoad = resolvedUrl != null && (!needsAuth || apiImageLoader != null)
    var loaded by remember(resolvedUrl) { mutableStateOf(false) }
    var failed by remember(resolvedUrl) { mutableStateOf(false) }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (!canLoad || !loaded || failed) {
            fallback()
        }
        if (canLoad && !failed) {
            if (needsAuth && apiImageLoader != null) {
                AsyncImage(
                    model = resolvedUrl,
                    imageLoader = apiImageLoader.imageLoader,
                    contentDescription = contentDescription,
                    contentScale = contentScale,
                    onSuccess = { loaded = true },
                    onError = { failed = true },
                    modifier = Modifier.matchParentSize(),
                )
            } else {
                AsyncImage(
                    model = resolvedUrl,
                    contentDescription = contentDescription,
                    contentScale = contentScale,
                    onSuccess = { loaded = true },
                    onError = { failed = true },
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
    }
}

/** The authenticated image loader, or null where the app's Hilt graph is not available. */
@Composable
internal fun rememberApiImageLoader(): ApiImageLoader? {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                ApiImageLoaderEntryPoint::class.java,
            ).apiImageLoader()
        }.getOrNull()
    }
}
