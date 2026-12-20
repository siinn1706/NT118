package vn.uit.healthos.feature.meds.ocr

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.component.AdaptiveColumns
import vn.uit.healthos.core.designsystem.component.BentoCard
import vn.uit.healthos.core.designsystem.component.GlassBanner
import vn.uit.healthos.core.designsystem.component.GlassBannerTone
import vn.uit.healthos.core.designsystem.component.GlassIconButton
import vn.uit.healthos.core.designsystem.component.GlassSpinner
import vn.uit.healthos.core.designsystem.component.PrimaryButton
import vn.uit.healthos.core.designsystem.component.SecondaryButton
import vn.uit.healthos.core.designsystem.glass.GlassStyle
import vn.uit.healthos.core.designsystem.glass.GlassTokens
import vn.uit.healthos.core.designsystem.glass.LocalInsideGlass
import vn.uit.healthos.core.designsystem.glass.LocalOverlaysSuppressed
import vn.uit.healthos.core.designsystem.glass.liquidGlass
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bottom sheet for capturing or picking a medication box/blister/prescription photo to scan offline with ML Kit.
 * Temp camera captures are handed to [onImageCaptured] and deleted immediately after OCR.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedLabelScanSheet(
    scanning: Boolean,
    scanError: String?,
    onImageCaptured: (Uri) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (LocalOverlaysSuppressed.current) return

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnImageCaptured by rememberUpdatedState(onImageCaptured)

    var capturing by remember { mutableStateOf(false) }
    val busy = capturing || scanning
    // The sheet state is remembered once, so its veto callback must read the latest value rather than capture it:
    // while a photo is being captured or scanned the sheet cannot be swiped, tapped or back-pressed away, otherwise
    // the result would arrive for a sheet that is no longer shown.
    val latestBusy by rememberUpdatedState(busy)
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        confirmValueChange = { target -> !latestBusy || target != SheetValue.Hidden },
    )

    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var captureFailed by remember { mutableStateOf(false) }
    val disposed = remember { AtomicBoolean(false) }

    DisposableEffect(Unit) {
        disposed.set(false)
        onDispose {
            disposed.set(true)
        }
    }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> cameraGranted = granted }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null && !disposed.get()) {
            captureFailed = false
            latestOnImageCaptured(uri)
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = sheetState,
        sheetGesturesEnabled = !busy,
        containerColor = MaterialTheme.colorScheme.surface,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !busy),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.meds_ocr_sheet_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.meds_ocr_sheet_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                GlassIconButton(
                    onClick = { if (!busy) onDismiss() },
                    enabled = !busy,
                    contentDescription = stringResource(R.string.action_close),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = null)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(320.dp)
                    .clip(GlassTokens.CardShape),
                contentAlignment = Alignment.Center,
            ) {
                if (cameraGranted) {
                    MedCameraPreview(
                        imageCapture = imageCapture,
                        lifecycleOwner = lifecycleOwner,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    BentoCard(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(24.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                        ) {
                            Text(
                                text = stringResource(R.string.meds_ocr_camera_permission_needed),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            PrimaryButton(
                                text = stringResource(R.string.meds_ocr_grant_camera_action),
                                enabled = !busy,
                                onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                            )
                        }
                    }
                }

                if (scanning) {
                    Box(
                        modifier = Modifier
                            .padding(24.dp)
                            .liquidGlass(GlassTokens.CardShape, GlassStyle.Material),
                    ) {
                        CompositionLocalProvider(LocalInsideGlass provides true) {
                            Column(
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                GlassSpinner(
                                    size = 36.dp,
                                    contentDescription = stringResource(R.string.meds_ocr_scanning),
                                )
                                Text(
                                    text = stringResource(R.string.meds_ocr_scanning),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                            }
                        }
                    }
                }
            }

            val errorText = scanError ?: if (captureFailed) stringResource(R.string.meds_ocr_capture_failed) else null
            if (errorText != null) {
                GlassBanner(
                    message = errorText,
                    tone = GlassBannerTone.Error,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            AdaptiveColumns(
                modifier = Modifier.fillMaxWidth(),
                maxColumns = 2,
                horizontalSpacing = 12.dp,
            ) {
                SecondaryButton(
                    text = stringResource(R.string.meds_ocr_pick_gallery),
                    enabled = !busy,
                    leadingIcon = Icons.Rounded.PhotoLibrary,
                    onClick = {
                        if (busy) return@SecondaryButton
                        galleryLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                )
                if (cameraGranted) {
                    PrimaryButton(
                        text = stringResource(R.string.meds_ocr_capture_action),
                        enabled = !busy,
                        loading = busy,
                        leadingIcon = Icons.Rounded.CameraAlt,
                        onClick = {
                            if (busy) return@PrimaryButton
                            capturing = true
                            captureFailed = false
                            val cacheDir = context.cacheDir
                            val file = MedScanPhotoCache.newTempFile(cacheDir)
                            val opts = ImageCapture.OutputFileOptions.Builder(file).build()
                            imageCapture.takePicture(
                                opts,
                                ContextCompat.getMainExecutor(context),
                                object : ImageCapture.OnImageSavedCallback {
                                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                        if (disposed.get()) {
                                            MedScanPhotoCache.deleteTempFile(cacheDir, file)
                                            return
                                        }
                                        capturing = false
                                        latestOnImageCaptured(Uri.fromFile(file))
                                    }

                                    override fun onError(exc: ImageCaptureException) {
                                        Log.w("MedLabelScanSheet", "Label photo capture failed", exc)
                                        MedScanPhotoCache.deleteTempFile(cacheDir, file)
                                        if (!disposed.get()) {
                                            capturing = false
                                            captureFailed = true
                                        }
                                    }
                                },
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MedCameraPreview(
    imageCapture: ImageCapture,
    lifecycleOwner: LifecycleOwner,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val previewView = remember {
        PreviewView(context).apply {
            // COMPATIBLE uses TextureView so rounded corners and bottom-sheet transitions clip cleanly.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    DisposableEffect(lifecycleOwner) {
        var disposed = false
        val future = ProcessCameraProvider.getInstance(context)
        val listener = Runnable {
            if (disposed) return@Runnable
            val provider = runCatching { future.get() }.getOrNull() ?: return@Runnable
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = previewView.surfaceProvider
            }
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture,
                )
            }
        }
        future.addListener(listener, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            if (future.isDone) {
                runCatching { future.get().unbindAll() }
            }
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier,
    )
}
