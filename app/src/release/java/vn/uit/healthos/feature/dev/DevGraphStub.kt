package vn.uit.healthos.feature.dev

import androidx.navigation.NavGraphBuilder

/** No-op in non-debug builds so [DesignGalleryScreen] is never packaged into release or benchmark APKs. */
@Suppress("UnusedReceiverParameter", "UNUSED_PARAMETER")
fun NavGraphBuilder.devGraph(onBack: () -> Unit) = Unit
