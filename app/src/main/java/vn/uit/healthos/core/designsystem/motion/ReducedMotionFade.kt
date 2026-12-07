package vn.uit.healthos.core.designsystem.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable

/**
 * The short fade that stands in for a morph when reduced motion is on: the shapes jump to their new form and
 * [restart] fades that form in over [GlassMorphController.ReducedMotionFadeMs], as GlassMorphController does for its
 * platter. [alpha] is 1 at rest, so a layer reading it costs nothing until a fade runs. Read it in a layer block.
 */
@Stable
class ReducedMotionFade {
    private val fade = Animatable(1f)

    /** Opacity of the content the fade covers: 1 at rest. */
    val alpha: Float get() = fade.value

    /** Hides the covered content and fades it back in. */
    suspend fun restart() {
        fade.snapTo(0f)
        fade.animateTo(1f, tween(GlassMorphController.ReducedMotionFadeMs, easing = LinearEasing))
    }
}
