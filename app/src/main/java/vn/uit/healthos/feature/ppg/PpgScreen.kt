package vn.uit.healthos.feature.ppg

import vn.uit.healthos.core.designsystem.component.GlassProgressBar
import vn.uit.healthos.core.designsystem.component.GlassBanner
import vn.uit.healthos.core.designsystem.component.GlassBannerTone
import android.Manifest
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.util.Range
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.component.BentoCard
import vn.uit.healthos.core.designsystem.component.DetailScaffold
import vn.uit.healthos.core.designsystem.component.PrimaryButton
import vn.uit.healthos.core.designsystem.component.SecondaryButton
import vn.uit.healthos.core.designsystem.component.VitalOrb
import vn.uit.healthos.core.designsystem.component.VitalOrbDefaults
import vn.uit.healthos.core.designsystem.theme.LocalVitalColors
import vn.uit.healthos.core.designsystem.theme.tabular
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import vn.uit.healthos.core.ui.asString
import vn.uit.healthos.feature.coach.breathing.BreathingMode
import vn.uit.healthos.feature.coach.breathing.BreathingSheet

@Composable
fun PpgScreen(
    state: PpgUiState,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onSample: (PpgSample) -> Unit,
    onCameraError: (String) -> Unit,
    onSave: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var showBreathingSheet by rememberSaveable { mutableStateOf(false) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        cameraGranted = granted
        if (granted) onStart()
    }

    if (showBreathingSheet) {
        BreathingSheet(
            initialMode = BreathingMode.BOX_4444,
            onDismiss = { showBreathingSheet = false },
            completionActionLabel = stringResource(R.string.breathing_remeasure_hr),
            onCompletionAction = {
                showBreathingSheet = false
                if (cameraGranted) {
                    onStart()
                } else {
                    permLauncher.launch(Manifest.permission.CAMERA)
                }
            },
        )
    }

    val view = LocalView.current
    DisposableEffect(state.phase == PpgPhase.MEASURING) {
        val keepOn = state.phase == PpgPhase.MEASURING
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val currentPhase by rememberUpdatedState(state.phase)
    val currentOnCancel by rememberUpdatedState(onCancel)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && currentPhase == PpgPhase.MEASURING) {
                currentOnCancel()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (state.phase == PpgPhase.MEASURING && cameraGranted) {
        PpgCameraBinding(
            fingerDetected = state.quality != PpgQuality.NO_FINGER,
            onSample = onSample,
            onError = onCameraError,
        )
    }

    DetailScaffold(
        title = stringResource(R.string.feature_ppg),
        onBack = {
            onCancel()
            onBack()
        },
        modifier = modifier,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
            val vitalColors = LocalVitalColors.current
            when (state.phase) {
                PpgPhase.GUIDE -> {
                    val guideScore = 0.85f
                    val guideInk = VitalOrbDefaults.contentColorFor(guideScore, isDark, vitalColors)
                    VitalOrb(score = guideScore, size = 148.dp) {
                        Icon(
                            Icons.Rounded.Fingerprint,
                            contentDescription = null,
                            tint = guideInk,
                            modifier = Modifier.size(52.dp),
                        )
                    }
                    Text(
                        text = stringResource(R.string.ppg_guide_title),
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                    )
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.ppg_guide_step_1), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.ppg_guide_step_2), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.ppg_guide_step_3), style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    state.errorMessage?.let { err ->
                        GlassBanner(
                            message = err.asString(),
                            tone = GlassBannerTone.Error,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    PrimaryButton(
                        text = stringResource(R.string.ppg_start_action),
                        onClick = {
                            if (cameraGranted) {
                                onStart()
                            } else {
                                permLauncher.launch(Manifest.permission.CAMERA)
                            }
                        },
                        leadingIcon = Icons.Rounded.Favorite,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                PpgPhase.MEASURING -> {
                    val statusText = when (state.quality) {
                        PpgQuality.NO_FINGER -> stringResource(R.string.ppg_status_no_finger)
                        PpgQuality.COLLECTING -> stringResource(R.string.ppg_status_collecting)
                        PpgQuality.LOW_QUALITY -> stringResource(R.string.ppg_status_reposition)
                        PpgQuality.GOOD -> stringResource(R.string.ppg_status_good)
                    }

                    val measuringScore = when (state.quality) {
                        PpgQuality.GOOD -> 0.85f
                        PpgQuality.COLLECTING -> 0.6f
                        else -> 0.25f
                    }
                    val measuringInk = VitalOrbDefaults.contentColorFor(measuringScore, isDark, vitalColors)
                    VitalOrb(
                        score = measuringScore,
                        size = 164.dp,
                        breathsPerMinute = (state.liveBpm?.div(4f) ?: 15f).coerceIn(6f, 28f),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = if (state.quality == PpgQuality.GOOD && state.liveBpm != null) {
                                    "${state.liveBpm}"
                                } else {
                                    "—"
                                },
                                style = MaterialTheme.typography.displayMedium.tabular(),
                                color = measuringInk,
                            )
                            Text(
                                text = stringResource(R.string.unit_bpm),
                                style = MaterialTheme.typography.labelMedium,
                                color = measuringInk,
                            )
                        }
                    }

                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        color = if (state.quality == PpgQuality.LOW_QUALITY || state.quality == PpgQuality.NO_FINGER) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )

                    GlassProgressBar(
                        progress = { state.progress },
                        modifier = Modifier.fillMaxWidth(),
                        height = 8.dp,
                    )
                    Text(
                        text = stringResource(
                            R.string.ppg_progress_seconds,
                            state.elapsedSeconds.roundToInt(),
                            PpgViewModel.TARGET_SECONDS.toInt(),
                        ),
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    PpgWaveformCard(waveform = state.waveform)

                    SecondaryButton(
                        text = stringResource(R.string.action_cancel),
                        onClick = onCancel,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                PpgPhase.RESULT -> {
                    val bpm = state.finalBpm ?: 0
                    val confidencePct = (state.confidence * 100f).roundToInt()

                    val resultScore = 0.85f
                    val resultInk = VitalOrbDefaults.contentColorFor(resultScore, isDark, vitalColors)
                    VitalOrb(score = resultScore, size = 164.dp) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "$bpm",
                                style = MaterialTheme.typography.displayMedium.tabular(),
                                color = resultInk,
                            )
                            Text(
                                text = stringResource(R.string.unit_bpm),
                                style = MaterialTheme.typography.labelMedium,
                                color = resultInk,
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.ppg_result_title),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = stringResource(R.string.ppg_confidence_label, confidencePct),
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = LocalVitalColors.current.good,
                    )

                    if (state.waveform.isNotEmpty()) {
                        PpgWaveformCard(waveform = state.waveform)
                    }

                    if (state.saved) {
                        GlassBanner(
                            message = stringResource(R.string.ppg_saved_confirmation),
                            tone = GlassBannerTone.Success,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        PrimaryButton(
                            text = stringResource(R.string.ppg_save_action),
                            onClick = onSave,
                            loading = state.saving,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (bpm >= HIGH_HR_BREATHING_THRESHOLD_BPM) {
                        SecondaryButton(
                            text = stringResource(R.string.ppg_high_hr_breathing_action),
                            onClick = { showBreathingSheet = true },
                            leadingIcon = Icons.Rounded.Air,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    SecondaryButton(
                        text = stringResource(R.string.ppg_measure_again),
                        onClick = onStart,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.ppg_medical_disclaimer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PpgWaveformCard(waveform: List<Float>) {
    val lineColor = MaterialTheme.colorScheme.tertiary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.ppg_waveform_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Box(modifier = Modifier.fillMaxWidth().height(110.dp)) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val midY = size.height / 2f
                drawLine(gridColor, Offset(0f, midY), Offset(size.width, midY), strokeWidth = 1.dp.toPx())
                if (waveform.size >= 2) {
                    val path = Path()
                    val stepX = size.width / (waveform.size - 1).coerceAtLeast(1)
                    val amp = size.height * 0.42f
                    waveform.forEachIndexed { idx, v ->
                        val x = idx * stepX
                        val y = midY - v * amp
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(
                        path = path,
                        color = lineColor,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            }
        }
    }
}

/**
 * Binds the back camera with the torch on while composed. Auto-exposure runs while the finger is being placed and is
 * locked shortly after the finger covers the lens, so exposure changes cannot masquerade as pulse.
 */
@OptIn(ExperimentalCamera2Interop::class)
@Composable
private fun PpgCameraBinding(
    fingerDetected: Boolean,
    onSample: (PpgSample) -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnSample by rememberUpdatedState(onSample)
    val currentOnError by rememberUpdatedState(onError)
    val cameraErrorText = stringResource(R.string.ppg_camera_error)
    val noFlashErrorText = stringResource(R.string.ppg_no_flash_error)
    var camera by remember { mutableStateOf<Camera?>(null) }

    DisposableEffect(lifecycleOwner) {
        val executor = Executors.newSingleThreadExecutor()
        val future = ProcessCameraProvider.getInstance(context)
        var disposed = false
        var analysis: ImageAnalysis? = null
        val listener = Runnable {
            if (disposed) return@Runnable
            runCatching {
                val provider = future.get()
                val backCameraInfo = CameraSelector.DEFAULT_BACK_CAMERA
                    .filter(provider.availableCameraInfos)
                    .firstOrNull()
                if (backCameraInfo != null && !backCameraInfo.hasFlashUnit()) {
                    currentOnError(noFlashErrorText)
                    return@Runnable
                }
                val availableFpsRanges = backCameraInfo?.let { info ->
                    runCatching {
                        Camera2CameraInfo.from(info)
                            .getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                    }.getOrNull()
                }
                val supportsFixed30Fps = availableFpsRanges?.any { it.lower == 30 && it.upper == 30 } == true

                val builder = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                if (supportsFixed30Fps) {
                    Camera2Interop.Extender(builder)
                        .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
                }
                val useCase = builder.build().apply {
                    setAnalyzer(executor, PpgAnalyzer { sample -> currentOnSample(sample) })
                }
                provider.unbindAll()
                val bound = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    useCase,
                )
                if (!bound.cameraInfo.hasFlashUnit()) {
                    useCase.clearAnalyzer()
                    provider.unbind(useCase)
                    currentOnError(noFlashErrorText)
                    return@Runnable
                }
                bound.cameraControl.enableTorch(true)
                analysis = useCase
                camera = bound
            }.onFailure {
                currentOnError(cameraErrorText)
            }
        }
        future.addListener(listener, ContextCompat.getMainExecutor(context))

        onDispose {
            disposed = true
            runCatching { camera?.cameraControl?.enableTorch(false) }
            camera = null
            analysis?.let { useCase ->
                useCase.clearAnalyzer()
                if (future.isDone) runCatching { future.get().unbind(useCase) }
            }
            executor.shutdown()
        }
    }

    LaunchedEffect(camera, fingerDetected) {
        val bound = camera ?: return@LaunchedEffect
        if (fingerDetected) delay(AE_SETTLE_MS)
        runCatching {
            Camera2CameraControl.from(bound.cameraControl).setCaptureRequestOptions(
                CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, fingerDetected)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, fingerDetected)
                    .build(),
            )
        }
    }
}

private const val AE_SETTLE_MS = 1_000L
private const val HIGH_HR_BREATHING_THRESHOLD_BPM = 90
