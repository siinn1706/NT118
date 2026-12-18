package vn.uit.healthos.feature.coach.breathing

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.component.GlassIconButton
import vn.uit.healthos.core.designsystem.component.GlassSegmentedControl
import vn.uit.healthos.core.designsystem.component.PrimaryButton
import vn.uit.healthos.core.designsystem.component.SecondaryButton
import vn.uit.healthos.core.designsystem.component.VitalOrb
import vn.uit.healthos.core.designsystem.component.VitalOrbDefaults
import vn.uit.healthos.core.designsystem.glass.LocalOverlaysSuppressed
import vn.uit.healthos.core.designsystem.theme.LocalReducedMotion
import vn.uit.healthos.core.designsystem.theme.LocalVitalColors
import vn.uit.healthos.core.designsystem.theme.tabular

/**
 * 1-minute guided haptic breathing sheet reusing [VitalOrb] (with Phase 4 WCAG AA contrast) and [GlassSegmentedControl].
 *
 * - Supports 4-7-8 (`CALM_478`, bedtime wind-down) and 4-4-4-4 (`BOX_4444`, PPG heart-rate recovery).
 * - Honors [LocalReducedMotion]: locks `orbScale = 1.0f` and updates only countdown, phase label and static ring.
 * - Cancels vibration immediately in `DisposableEffect.onDispose`, `LifecycleEventEffect(ON_STOP)`, on mute, and while
 *   the app lock overlay suppresses overlays (`LocalOverlaysSuppressed`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BreathingSheet(
    initialMode: BreathingMode,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    completionActionLabel: String? = null,
    onCompletionAction: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val overlaysSuppressed = LocalOverlaysSuppressed.current
    val reducedMotion = LocalReducedMotion.current
    val haptics = remember(context) { BreathingHaptics(context) }

    var modeWire by rememberSaveable(initialMode) { mutableStateOf(initialMode.wire) }
    val mode = BreathingMode.fromWire(modeWire) ?: initialMode
    var elapsedMs by rememberSaveable(modeWire) { mutableLongStateOf(0L) }
    var sessionRunId by rememberSaveable(modeWire) { mutableIntStateOf(0) }
    var muted by rememberSaveable { mutableStateOf(false) }
    var lifecycleActive by remember { mutableStateOf(true) }

    var lastPlayedCue by remember(mode, sessionRunId) { mutableStateOf<Pair<Int, BreathingPhase>?>(null) }
    var playedCompletedCue by remember(mode, sessionRunId) { mutableStateOf(false) }

    val isRunning = lifecycleActive && !overlaysSuppressed

    DisposableEffect(haptics) {
        onDispose { haptics.cancel() }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        lifecycleActive = false
        haptics.cancel()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        lifecycleActive = true
    }

    LaunchedEffect(overlaysSuppressed) {
        if (overlaysSuppressed) haptics.cancel()
    }

    if (overlaysSuppressed) return

    val frame = BreathingCycle.frameAt(
        elapsedMs = elapsedMs,
        mode = mode,
        reducedMotion = reducedMotion,
    )

    LaunchedEffect(mode, isRunning, reducedMotion, sessionRunId) {
        if (!isRunning) return@LaunchedEffect
        val totalMs = mode.totalDurationMs
        if (elapsedMs >= totalMs) return@LaunchedEffect
        if (reducedMotion) {
            var lastWallMs = SystemClock.uptimeMillis()
            while (elapsedMs < totalMs) {
                delay(REDUCED_MOTION_TICK_MS)
                val now = SystemClock.uptimeMillis()
                val delta = (now - lastWallMs).coerceIn(0L, 500L)
                lastWallMs = now
                elapsedMs = (elapsedMs + delta).coerceAtMost(totalMs)
            }
        } else {
            var lastFrameMs = withFrameMillis { it }
            while (elapsedMs < totalMs) {
                val nowFrameMs = withFrameMillis { it }
                val delta = (nowFrameMs - lastFrameMs).coerceIn(0L, 100L)
                lastFrameMs = nowFrameMs
                elapsedMs = (elapsedMs + delta).coerceAtMost(totalMs)
            }
        }
    }

    LaunchedEffect(mode, sessionRunId, frame.cycleIndex, frame.phase, frame.completed, muted, isRunning) {
        if (!isRunning || muted) {
            haptics.cancel()
            return@LaunchedEffect
        }
        if (frame.completed) {
            if (!playedCompletedCue) {
                playedCompletedCue = true
                haptics.playCompleted()
            }
        } else {
            val cueKey = frame.cycleIndex to frame.phase
            if (lastPlayedCue != cueKey) {
                lastPlayedCue = cueKey
                haptics.playPhaseTransition(frame.phase)
            }
        }
    }

    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    val dismissSafely = {
        haptics.cancel()
        onDismiss()
    }

    ModalBottomSheet(
        onDismissRequest = dismissSafely,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = modifier,
    ) {
        val view = LocalView.current
        DisposableEffect(isRunning && !frame.completed) {
            val keepOn = isRunning && !frame.completed
            view.keepScreenOn = keepOn
            onDispose { view.keepScreenOn = false }
        }

        val scheme = MaterialTheme.colorScheme
        val vitalColors = LocalVitalColors.current
        val isDark = scheme.background.luminance() < 0.5f
        val orbScore = orbScoreFor(frame)
        val orbInk = VitalOrbDefaults.contentColorFor(score = orbScore, isDark = isDark, colors = vitalColors)
        val ringTrackColor = scheme.outlineVariant.copy(alpha = 0.45f)
        val ringProgressColor = if (frame.completed) vitalColors.good else scheme.primary

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.breathing_sheet_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = if (frame.completed) {
                            stringResource(R.string.breathing_completed_subtitle)
                        } else {
                            stringResource(R.string.breathing_remaining_seconds, frame.totalRemainingSec)
                        },
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = scheme.onSurfaceVariant,
                    )
                }
                GlassIconButton(
                    onClick = {
                        val nextMuted = !muted
                        muted = nextMuted
                        if (nextMuted) haptics.cancel()
                    },
                    contentDescription = stringResource(
                        if (muted) R.string.breathing_unmute_haptics_cd else R.string.breathing_mute_haptics_cd,
                    ),
                ) {
                    Icon(
                        imageVector = if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.Rounded.Vibration,
                        contentDescription = null,
                        tint = if (muted) scheme.onSurfaceVariant else scheme.primary,
                    )
                }
                GlassIconButton(
                    onClick = dismissSafely,
                    contentDescription = stringResource(R.string.action_close),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = null)
                }
            }

            val modes = remember { listOf(BreathingMode.CALM_478, BreathingMode.BOX_4444) }
            val modeLabels = listOf(
                stringResource(R.string.breathing_mode_478),
                stringResource(R.string.breathing_mode_4444),
            )
            GlassSegmentedControl(
                options = modeLabels,
                selectedIndex = modes.indexOf(mode).coerceAtLeast(0),
                onSelect = { idx ->
                    val next = modes[idx]
                    if (next != mode) {
                        haptics.cancel()
                        modeWire = next.wire
                        elapsedMs = 0L
                        sessionRunId = 0
                        lastPlayedCue = null
                        playedCompletedCue = false
                    }
                },
            )

            Box(
                modifier = Modifier.size(RING_CONTAINER_SIZE),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(RING_CONTAINER_SIZE)) {
                    val strokePx = RING_STROKE_WIDTH.toPx()
                    val inset = strokePx / 2f
                    val arcSize = Size(size.width - strokePx, size.height - strokePx)
                    val topLeft = Offset(inset, inset)
                    drawArc(
                        color = ringTrackColor,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                    val sweep = 360f * frame.totalProgress.coerceIn(0f, 1f)
                    if (sweep > 0f) {
                        drawArc(
                            color = ringProgressColor,
                            startAngle = -90f,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round),
                        )
                    }
                }

                VitalOrb(
                    score = orbScore,
                    size = BASE_ORB_SIZE,
                    breathsPerMinute = 4f,
                    modifier = Modifier.graphicsLayer {
                        scaleX = frame.orbScale
                        scaleY = frame.orbScale
                    },
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (frame.completed) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = orbInk,
                                modifier = Modifier.size(34.dp),
                            )
                            Text(
                                text = stringResource(R.string.breathing_phase_done),
                                style = MaterialTheme.typography.titleMedium,
                                color = orbInk,
                            )
                        } else {
                            Text(
                                text = phaseLabel(frame.phase),
                                style = MaterialTheme.typography.titleMedium,
                                color = orbInk,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            Text(
                                text = "${frame.phaseRemainingSec}s",
                                style = MaterialTheme.typography.displaySmall.tabular(),
                                color = orbInk,
                            )
                        }
                    }
                }
            }

            Text(
                text = if (frame.completed) {
                    stringResource(R.string.breathing_cue_done)
                } else {
                    phaseCue(frame.phase)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 12.dp),
            )

            if (frame.completed) {
                if (completionActionLabel != null && onCompletionAction != null) {
                    PrimaryButton(
                        text = completionActionLabel,
                        onClick = {
                            haptics.cancel()
                            onCompletionAction()
                        },
                        leadingIcon = Icons.Rounded.Favorite,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SecondaryButton(
                        text = stringResource(R.string.action_close),
                        onClick = dismissSafely,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    PrimaryButton(
                        text = stringResource(R.string.action_close),
                        onClick = dismissSafely,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SecondaryButton(
                        text = stringResource(R.string.breathing_repeat_action),
                        onClick = {
                            elapsedMs = 0L
                            lastPlayedCue = null
                            playedCompletedCue = false
                            sessionRunId++
                        },
                        leadingIcon = Icons.Rounded.Replay,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                SecondaryButton(
                    text = stringResource(R.string.action_close),
                    onClick = dismissSafely,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun orbScoreFor(frame: BreathingFrame): Float = when {
    frame.completed -> 0.90f
    frame.phase == BreathingPhase.INHALE -> 0.85f
    frame.phase == BreathingPhase.HOLD -> 0.72f
    frame.phase == BreathingPhase.EXHALE -> 0.80f
    else -> 0.75f
}

@Composable
private fun phaseLabel(phase: BreathingPhase): String = when (phase) {
    BreathingPhase.INHALE -> stringResource(R.string.breathing_phase_inhale)
    BreathingPhase.HOLD -> stringResource(R.string.breathing_phase_hold)
    BreathingPhase.EXHALE -> stringResource(R.string.breathing_phase_exhale)
    BreathingPhase.REST -> stringResource(R.string.breathing_phase_rest)
}

@Composable
private fun phaseCue(phase: BreathingPhase): String = when (phase) {
    BreathingPhase.INHALE -> stringResource(R.string.breathing_cue_inhale)
    BreathingPhase.HOLD -> stringResource(R.string.breathing_cue_hold)
    BreathingPhase.EXHALE -> stringResource(R.string.breathing_cue_exhale)
    BreathingPhase.REST -> stringResource(R.string.breathing_cue_rest)
}

private val RING_CONTAINER_SIZE = 228.dp
private val BASE_ORB_SIZE = 176.dp
private val RING_STROKE_WIDTH = 6.dp
private const val REDUCED_MOTION_TICK_MS = 200L
