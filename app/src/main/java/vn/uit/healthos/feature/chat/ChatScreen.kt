package vn.uit.healthos.feature.chat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import dagger.hilt.android.EntryPointAccessors
import vn.uit.healthos.BuildConfig
import vn.uit.healthos.R
import vn.uit.healthos.core.network.ApiImageLoaderEntryPoint
import vn.uit.healthos.core.network.isChatAttachmentUrl
import vn.uit.healthos.core.network.resolveApiImageUrl
import vn.uit.healthos.core.designsystem.component.ErrorState
import vn.uit.healthos.core.designsystem.component.GlassBanner
import vn.uit.healthos.core.designsystem.component.GlassBannerTone
import vn.uit.healthos.core.designsystem.component.GlassDialog
import vn.uit.healthos.core.designsystem.component.GlassIconButton
import vn.uit.healthos.core.designsystem.component.GlassSegmentedControl
import vn.uit.healthos.core.designsystem.component.GlassSpinner
import vn.uit.healthos.core.designsystem.component.GlassTextField
import vn.uit.healthos.core.designsystem.component.LargeTitleHeader
import vn.uit.healthos.core.designsystem.component.SecondaryButton
import vn.uit.healthos.core.designsystem.component.SyncedBasicTextField
import vn.uit.healthos.core.designsystem.glass.GlassStyle
import vn.uit.healthos.core.designsystem.glass.GlassTokens
import vn.uit.healthos.core.designsystem.glass.LocalBottomChromeInset
import vn.uit.healthos.core.designsystem.glass.LocalGlassBackdrops
import vn.uit.healthos.core.designsystem.glass.LocalInsideGlass
import vn.uit.healthos.core.designsystem.glass.ScrollEdge
import vn.uit.healthos.core.designsystem.glass.ScrollEdgeEffect
import vn.uit.healthos.core.designsystem.glass.glassInset
import vn.uit.healthos.core.designsystem.glass.liquidGlass
import vn.uit.healthos.core.designsystem.theme.LocalReducedMotion
import vn.uit.healthos.core.ui.BackgroundRefreshBar
import vn.uit.healthos.core.ui.SkeletonList
import vn.uit.healthos.core.ui.asString

/** Image attachments are uploaded to storage and forwarded by ID to the AI stream endpoint. */
private const val IMAGE_ATTACH_ENABLED = true

/** How far the bottom scroll edge reaches above the floating composer. */
private val ComposerEdgeFade = 24.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    state: ChatUiState,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onSendPrompt: (String) -> Unit,
    onStopStreaming: () -> Unit,
    onRetryLast: () -> Unit,
    onLoadMore: () -> Unit,
    onAttachImage: (Uri) -> Unit,
    onRemoveAttachment: (Int) -> Unit,
    onOpenQuickReminder: (String) -> Unit,
    onUpdateReminderDraft: (ReminderDraftUi) -> Unit,
    onDismissReminderDraft: () -> Unit,
    onSaveReminder: () -> Unit,
    onOpenSafety: () -> Unit,
    onReload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    var voiceMicState by remember { mutableStateOf(VoiceMicState()) }
    var speakingMessageId by remember { mutableStateOf<String?>(null) }
    var voiceError by remember { mutableStateOf<Int?>(null) }
    // Dictation appends to what was already typed instead of replacing it.
    var voiceBase by remember { mutableStateOf("") }
    var pendingPermissionFromToggle by remember { mutableStateOf(false) }

    val currentInputText by rememberUpdatedState(state.inputText)
    val currentOnInputChange by rememberUpdatedState(onInputChange)
    val currentOnSendPrompt by rememberUpdatedState(onSendPrompt)
    val voiceInputHolder = remember { arrayOfNulls<VoiceInput>(1) }

    fun combineVoiceDraft(transcript: String): String {
        val trimmed = transcript.trim()
        return if (trimmed.isEmpty()) voiceBase.trimEnd() else voiceBase + trimmed
    }

    val dispatchVoiceEvent: (VoiceMicEvent) -> Unit = { event ->
        if (event is VoiceMicEvent.PressStart || event is VoiceMicEvent.AccessibilityToggle) {
            voiceError = null
            if (!voiceMicState.isActive) {
                voiceBase = currentInputText.trimEnd().let { if (it.isEmpty()) it else "$it " }
            }
        }
        val transition = reduceVoiceMic(voiceMicState, event)
        voiceMicState = transition.state
        val sr = voiceInputHolder[0]
        transition.effects.forEach { effect ->
            when (effect) {
                VoiceMicEffect.HapticStart -> haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                VoiceMicEffect.StartListening -> sr?.startListening()
                VoiceMicEffect.StopListening -> sr?.stopListening()
                VoiceMicEffect.CancelListening -> sr?.cancel()
                is VoiceMicEffect.UpdateDraft -> currentOnInputChange(combineVoiceDraft(effect.text))
                VoiceMicEffect.RestoreDraft -> currentOnInputChange(voiceBase.trimEnd())
                is VoiceMicEffect.SendTranscript -> {
                    val message = combineVoiceDraft(effect.text).trim()
                    currentOnInputChange("")
                    if (message.isNotEmpty()) currentOnSendPrompt(message)
                }
                is VoiceMicEffect.ShowError -> voiceError = effect.errorRes
            }
        }
    }
    val currentDispatchVoice by rememberUpdatedState(dispatchVoiceEvent)

    val voiceOutput = remember(context) {
        VoiceOutput(context) { finishedId ->
            if (speakingMessageId == finishedId) speakingMessageId = null
        }
    }
    val voiceInput = remember(context) {
        VoiceInput(
            context = context,
            onPartialText = { partial -> currentDispatchVoice(VoiceMicEvent.PartialResult(partial)) },
            onFinalText = { finalText -> currentDispatchVoice(VoiceMicEvent.FinalResult(finalText)) },
            onListeningChanged = { listening ->
                if (!listening) currentDispatchVoice(VoiceMicEvent.ListeningEnded)
            },
            onError = { err -> currentDispatchVoice(VoiceMicEvent.Error(err)) },
        ).also { voiceInputHolder[0] = it }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, voiceInput, voiceOutput) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                voiceOutput.stop()
                speakingMessageId = null
                voiceInput.cancel()
                if (voiceMicState.isActive) {
                    voiceMicState = VoiceMicState()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // The reply stream belongs to the ViewModel, so leaving the composition (rotation, tab switch) does not stop it.
    DisposableEffect(Unit) {
        onDispose {
            voiceInput.cancel()
            voiceOutput.shutdown()
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val fromToggle = pendingPermissionFromToggle
        pendingPermissionFromToggle = false
        if (granted && fromToggle) {
            currentDispatchVoice(VoiceMicEvent.AccessibilityToggle)
        }
    }

    fun hasRecordAudioPermission(): Boolean = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED

    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) onAttachImage(uri)
    }

    ChatAutoScrollEffect(listState = listState, messages = state.messages)

    state.reminderDraft?.let { draft ->
        QuickReminderDialog(
            draft = draft,
            saving = state.savingReminder,
            onUpdate = onUpdateReminderDraft,
            onDismiss = onDismissReminderDraft,
            onSave = onSaveReminder,
        )
    }

    if (state.conversationId == null && state.errorMessage != null) {
        ErrorState(message = state.errorMessage.asString(), onRetry = onReload, modifier = modifier)
        return
    }

    val glass = LocalGlassBackdrops.current
    val messagesLayer = rememberLayerBackdrop()
    val composerBackdrop: Backdrop? = glass?.let { rememberCombinedBackdrop(it.background, messagesLayer) }
    val density = LocalDensity.current
    var composerHeightPx by remember { mutableIntStateOf(0) }
    val composerHeight = with(density) { composerHeightPx.toDp() }
    val bottomInset = if (WindowInsets.isImeVisible) 0.dp else LocalBottomChromeInset.current

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        LargeTitleHeader(
            title = stringResource(R.string.nav_chat),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Text(
            text = stringResource(R.string.chat_disclaimer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
        )
        BackgroundRefreshBar(
            visible = state.loading && state.messages.isNotEmpty(),
            modifier = Modifier.padding(horizontal = 20.dp),
        )

        if (state.emergencyBannerVisible) {
            EmergencyBanner(
                onCall115 = {
                    val dial = Intent(Intent.ACTION_DIAL, Uri.parse("tel:115"))
                    runCatching { context.startActivity(dial) }
                },
                onOpenSafety = onOpenSafety,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            // The messages are recorded as a layer so the floating composer refracts what scrolls beneath it.
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = composerHeight + bottomInset + 12.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (glass != null) Modifier.layerBackdrop(messagesLayer) else Modifier),
            ) {
                if (state.hasMoreHistory) {
                    item(key = "load_more") {
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            if (state.loadingMore) {
                                GlassSpinner(contentDescription = stringResource(R.string.chat_loading_older))
                            } else {
                                SecondaryButton(
                                    text = stringResource(R.string.chat_load_older),
                                    onClick = onLoadMore,
                                )
                            }
                        }
                    }
                }

                if (state.loading && state.messages.isEmpty()) {
                    // First ever load: placeholder bubbles instead of a spinner.
                    item(key = "skeleton") { SkeletonList(count = 4, itemHeight = 56.dp) }
                } else if (state.messages.isEmpty()) {
                    item(key = "welcome_empty") {
                        Text(
                            text = stringResource(R.string.chat_empty_prompt),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp),
                        )
                    }
                }

                items(state.messages, key = { it.id }) { msg ->
                    val speaking = speakingMessageId == msg.id
                    MessageBubble(
                        message = msg,
                        canRetry = state.retryAvailable && msg.id == state.messages.last().id,
                        isSpeaking = speaking,
                        onToggleSpeak = {
                            if (speaking) {
                                voiceOutput.stop()
                                speakingMessageId = null
                            } else {
                                if (voiceOutput.speak(msg.content, utteranceId = msg.id)) {
                                    speakingMessageId = msg.id
                                }
                            }
                        },
                        onCreateReminder = { onOpenQuickReminder(msg.content) },
                    )
                }
            }

            ScrollEdgeEffect(
                edge = ScrollEdge.Top,
                backdrop = composerBackdrop,
                visibility = { if (listState.canScrollBackward) 1f else 0f },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(ComposerEdgeFade),
            )
            ScrollEdgeEffect(
                edge = ScrollEdge.Bottom,
                backdrop = composerBackdrop,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(composerHeight + bottomInset + ComposerEdgeFade),
            )

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged { composerHeightPx = it.height }
                    .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp + bottomInset),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // In a composable of its own: with the banner inline here, clearing it rebuilt the composer below, which
                // dropped the press that had just cleared it.
                ComposerBanner(state = state, voiceError = voiceError, onRetryLast = onRetryLast)

                Composer(
                    state = state,
                    voiceMicState = voiceMicState,
                    backdrop = composerBackdrop,
                    onInputChange = onInputChange,
                    onSend = onSend,
                    onSendPrompt = onSendPrompt,
                    onStopStreaming = onStopStreaming,
                    onRemoveAttachment = onRemoveAttachment,
                    onPickPhoto = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    onVoicePressStart = {
                        if (hasRecordAudioPermission()) {
                            currentDispatchVoice(VoiceMicEvent.PressStart)
                        } else {
                            pendingPermissionFromToggle = false
                            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onVoiceDragDistance = { distancePx, thresholdPx ->
                        currentDispatchVoice(VoiceMicEvent.DragMoved(distancePx, thresholdPx))
                    },
                    onVoicePressRelease = {
                        currentDispatchVoice(VoiceMicEvent.PressReleased)
                    },
                    onVoicePressCancel = {
                        currentDispatchVoice(VoiceMicEvent.PressCancelled)
                    },
                    onVoiceAccessibilityToggle = {
                        if (voiceMicState.isActive || hasRecordAudioPermission()) {
                            currentDispatchVoice(VoiceMicEvent.AccessibilityToggle)
                        } else {
                            pendingPermissionFromToggle = true
                            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ComposerBanner(state: ChatUiState, voiceError: Int?, onRetryLast: () -> Unit) {
    val error = state.errorMessage?.asString()
        ?: voiceError?.let { stringResource(it) }
        ?: if (state.retryAvailable) stringResource(R.string.chat_stream_failed) else null
    if (error != null) {
        val canRetry = state.retryAvailable && !state.isStreaming
        GlassBanner(
            message = error,
            tone = GlassBannerTone.Error,
            actionLabel = if (canRetry) stringResource(R.string.action_retry) else null,
            onAction = if (canRetry) onRetryLast else null,
            modifier = Modifier.fillMaxWidth(),
        )
    } else if (state.infoMessage != null) {
        GlassBanner(
            message = state.infoMessage.asString(),
            tone = GlassBannerTone.Success,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Keeps the list where the reader is: loading older history never jumps to the end, a sent message always shows,
 * and a reply (and its streaming text) is followed only while the reader is already at the bottom.
 */
@Composable
private fun ChatAutoScrollEffect(
    listState: androidx.compose.foundation.lazy.LazyListState,
    messages: List<ChatMessageUi>,
) {
    var followingBottom by remember { mutableStateOf(true) }
    var previous by remember { mutableStateOf<ChatAutoScroll.Snapshot?>(null) }

    LaunchedEffect(listState) {
        // Only the reader's own scrolling changes whether the list follows new content.
        snapshotFlow { listState.isScrollInProgress to listState.canScrollForward }
            .collect { (scrolling, canScrollForward) ->
                if (scrolling) followingBottom = !canScrollForward
            }
    }

    val snapshot = ChatAutoScroll.snapshotOf(messages)
    LaunchedEffect(snapshot) {
        val scroll = ChatAutoScroll.shouldScrollToEnd(previous, snapshot, followingBottom)
        previous = snapshot
        if (scroll) {
            val lastIndex = listState.layoutInfo.totalItemsCount - 1
            if (lastIndex >= 0) {
                listState.scrollToItem(lastIndex)
                // A tall last bubble (a long or growing reply) is shown down to its end.
                listState.scrollBy(Float.MAX_VALUE / 4)
            }
            followingBottom = true
        }
    }
}

@Composable
private fun EmergencyBanner(onCall115: () -> Unit, onOpenSafety: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        GlassBanner(
            message = stringResource(R.string.chat_emergency_banner_text),
            tone = GlassBannerTone.Error,
            actionLabel = stringResource(R.string.chat_call_115),
            onAction = onCall115,
            modifier = Modifier.fillMaxWidth(),
        )
        SecondaryButton(
            text = stringResource(R.string.chat_open_sos),
            onClick = onOpenSafety,
            leadingIcon = Icons.Rounded.Shield,
            destructive = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Floating Liquid Glass composer. The glass panel is the text field (iOS Messages style), so the field itself is
 * borderless; controls inside are insets ([LocalInsideGlass]).
 */
@Composable
private fun Composer(
    state: ChatUiState,
    voiceMicState: VoiceMicState,
    backdrop: Backdrop?,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onSendPrompt: (String) -> Unit,
    onStopStreaming: () -> Unit,
    onRemoveAttachment: (Int) -> Unit,
    onPickPhoto: () -> Unit,
    onVoicePressStart: () -> Unit,
    onVoiceDragDistance: (Float, Float) -> Unit,
    onVoicePressRelease: () -> Unit,
    onVoicePressCancel: () -> Unit,
    onVoiceAccessibilityToggle: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val apiImageLoader = remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                ApiImageLoaderEntryPoint::class.java,
            ).apiImageLoader()
        }.getOrNull()
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(shape = GlassTokens.CardShape, style = GlassStyle.Chrome, backdrop = backdrop),
    ) {
        CompositionLocalProvider(LocalInsideGlass provides true) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SuggestedPrompts(onSelectPrompt = onSendPrompt)

                if (voiceMicState.isActive) {
                    val hint = when {
                        voiceMicState.dragCancelled -> stringResource(R.string.chat_voice_hint_release_to_cancel)
                        voiceMicState.isHolding -> stringResource(R.string.chat_voice_hint_holding)
                        else -> stringResource(R.string.chat_voice_hint_toggle)
                    }
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (voiceMicState.dragCancelled) scheme.error else scheme.tertiary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                if (state.pendingAttachments.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        state.pendingAttachments.forEachIndexed { index, item ->
                            Row(
                                modifier = Modifier
                                    .glassInset(Capsule(), tint = scheme.secondaryContainer.copy(alpha = 0.5f))
                                    .padding(start = 6.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val resolvedUrl = resolveApiImageUrl(item.attachment.url, BuildConfig.HEALTHOS_BASE_URL)
                                val useAuthenticatedLoader = shouldUseAuthenticatedComposerImageLoader(
                                    hasLocalPreview = item.previewUri != null,
                                    rawUrl = item.attachment.url,
                                    baseUrl = BuildConfig.HEALTHOS_BASE_URL,
                                )
                                if (useAuthenticatedLoader && apiImageLoader != null) {
                                    AsyncImage(
                                        model = resolvedUrl,
                                        imageLoader = apiImageLoader.imageLoader,
                                        contentDescription = stringResource(R.string.chat_attached_image_cd),
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(RoundedCornerShape(10.dp)),
                                    )
                                } else {
                                    AsyncImage(
                                        model = item.previewUri ?: resolvedUrl,
                                        contentDescription = stringResource(R.string.chat_attached_image_cd),
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(RoundedCornerShape(10.dp)),
                                    )
                                }
                                Text(
                                    text = item.attachment.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = scheme.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 120.dp),
                                )
                                GlassIconButton(
                                    onClick = { onRemoveAttachment(index) },
                                    contentDescription = stringResource(R.string.chat_remove_attachment_cd),
                                ) { Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp)) }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (IMAGE_ATTACH_ENABLED) {
                        GlassIconButton(
                            onClick = onPickPhoto,
                            contentDescription = stringResource(R.string.chat_attach_photo),
                            // The upload is scoped to a conversation, so it waits until the chat has loaded.
                            enabled = state.conversationId != null &&
                                !state.uploadingImage &&
                                !state.isStreaming &&
                                state.pendingAttachments.size < MAX_CHAT_ATTACHMENTS,
                        ) {
                            if (state.uploadingImage) {
                                GlassSpinner(size = 20.dp)
                            } else {
                                Icon(Icons.Rounded.AttachFile, contentDescription = null)
                            }
                        }
                    }

                    ComposerField(
                        value = state.inputText,
                        onValueChange = onInputChange,
                        modifier = Modifier.weight(1f),
                    )

                    HoldToTalkMicButton(
                        voiceMicState = voiceMicState,
                        enabled = !state.isStreaming,
                        onPressStart = onVoicePressStart,
                        onDragDistance = onVoiceDragDistance,
                        onPressRelease = onVoicePressRelease,
                        onPressCancel = onVoicePressCancel,
                        onAccessibilityToggle = onVoiceAccessibilityToggle,
                    )

                    if (state.isStreaming) {
                        GlassIconButton(
                            onClick = onStopStreaming,
                            contentDescription = stringResource(R.string.chat_stop_stream),
                        ) { Icon(Icons.Rounded.Stop, contentDescription = null, tint = scheme.error) }
                    } else {
                        SendButton(
                            enabled = state.inputText.isNotBlank() || state.pendingAttachments.isNotEmpty(),
                            onClick = onSend,
                        )
                    }
                }
            }
        }
    }
}

private val VoiceCancelThreshold = 56.dp

@Composable
private fun HoldToTalkMicButton(
    voiceMicState: VoiceMicState,
    enabled: Boolean,
    onPressStart: () -> Unit,
    onDragDistance: (Float, Float) -> Unit,
    onPressRelease: () -> Unit,
    onPressCancel: () -> Unit,
    onAccessibilityToggle: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    val cancelThresholdPx = with(LocalDensity.current) { VoiceCancelThreshold.toPx() }
    val micLabel = stringResource(R.string.chat_voice_hold_cd)
    val toggleActionLabel = stringResource(
        if (voiceMicState.isActive) R.string.chat_voice_toggle_action_stop else R.string.chat_voice_toggle_action_start,
    )
    val stateDesc = when {
        voiceMicState.dragCancelled -> stringResource(R.string.chat_voice_state_cancelling)
        voiceMicState.isActive -> stringResource(R.string.chat_voice_state_listening)
        else -> null
    }
    val currentPressStart by rememberUpdatedState(onPressStart)
    val currentDragDistance by rememberUpdatedState(onDragDistance)
    val currentPressRelease by rememberUpdatedState(onPressRelease)
    val currentPressCancel by rememberUpdatedState(onPressCancel)
    val currentAccessibilityToggle by rememberUpdatedState(onAccessibilityToggle)
    val micTint = when {
        !enabled -> scheme.onSurface.copy(alpha = 0.38f)
        voiceMicState.dragCancelled -> scheme.error
        voiceMicState.isActive -> scheme.tertiary
        else -> scheme.onSurfaceVariant
    }
    val circleTint = when {
        voiceMicState.dragCancelled -> scheme.errorContainer.copy(alpha = 0.7f)
        voiceMicState.isActive -> scheme.tertiaryContainer.copy(alpha = 0.7f)
        else -> androidx.compose.ui.graphics.Color.Unspecified
    }

    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(GlassTokens.NavButtonSize)
            .graphicsLayer {
                val scale = if (voiceMicState.isHolding && !reducedMotion) 1.08f else 1f
                scaleX = scale
                scaleY = scale
            }
            .glassInset(Capsule(), tint = circleTint)
            .pointerInput(enabled, cancelThresholdPx) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    currentPressStart()
                    val origin = down.position
                    var released = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            // A gesture the system cancels also ends as "not pressed", already consumed. Nobody let go,
                            // so it must not send what was heard.
                            released = !change.isConsumed
                            break
                        }
                        change.consume()
                        currentDragDistance((change.position - origin).getDistance(), cancelThresholdPx)
                    }
                    if (released) currentPressRelease() else currentPressCancel()
                }
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = micLabel
                if (stateDesc != null) stateDescription = stateDesc
                if (enabled) {
                    onClick(label = toggleActionLabel) {
                        currentAccessibilityToggle()
                        true
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Mic,
            contentDescription = null,
            tint = micTint,
        )
    }
}

@Composable
private fun ComposerField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val label = stringResource(R.string.chat_input_label)
    val placeholder = stringResource(R.string.chat_input_placeholder)
    SyncedBasicTextField(
        value = value,
        onValueChange = onValueChange,
        maxLines = 4,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
        cursorBrush = SolidColor(scheme.primary),
        modifier = modifier
            .heightIn(min = GlassTokens.MinTouchTarget)
            .semantics { contentDescription = label },
        decorationBox = { text, inner ->
            Box(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) {
                    // One line: a hint that wraps makes the empty field look taller than what it holds. The full
                    // text stays available to TalkBack through the field label.
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyLarge,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                inner()
            }
        },
    )
}

/** Solid accent circle (not glass, so it never stacks on the composer glass) with a 48dp target. */
@Composable
private fun SendButton(enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val label = stringResource(R.string.chat_send_action)
    Box(
        modifier = Modifier
            .size(GlassTokens.MinTouchTarget)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (enabled) scheme.primary else scheme.onSurface.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Rounded.Send,
                contentDescription = null,
                tint = if (enabled) scheme.onPrimary else scheme.onSurface.copy(alpha = 0.38f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private val ReminderTypes = listOf(
    "medicine" to R.string.reminder_type_medicine,
    "exercise" to R.string.reminder_type_exercise,
    "appointment" to R.string.reminder_type_appointment,
)

@Composable
private fun QuickReminderDialog(
    draft: ReminderDraftUi,
    saving: Boolean,
    onUpdate: (ReminderDraftUi) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    // The dialog body is composed by the GlassRoot overlay, which receives a new body one frame after this function
    // recomposes. Text read from `draft` would reach the field a frame late and reset its cursor, so the fields keep
    // their text in state read inside the body and report every edit to the ViewModel.
    var title by remember { mutableStateOf(draft.title) }
    var time by remember { mutableStateOf(draft.time) }
    val latestDraft by rememberUpdatedState(draft)
    val timeErrorText = draft.errorMessage?.asString()
        ?: if (time.isNotBlank() && !isValidReminderTime(time)) {
            stringResource(R.string.meds_error_time_format)
        } else {
            null
        }
    GlassDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.chat_quick_reminder_title),
        confirmLabel = stringResource(R.string.action_save),
        onConfirm = onSave,
        dismissLabel = stringResource(R.string.action_cancel),
        confirmEnabled = !saving && title.isNotBlank() && isValidReminderTime(time),
    ) {
        GlassTextField(
            value = title,
            onValueChange = {
                title = it
                onUpdate(latestDraft.copy(title = it, time = time, errorMessage = null))
            },
            label = stringResource(R.string.chat_reminder_name_label),
        )
        GlassTextField(
            value = time,
            onValueChange = {
                time = it.take(5)
                onUpdate(latestDraft.copy(title = title, time = time, errorMessage = null))
            },
            label = stringResource(R.string.chat_reminder_time_label),
            errorText = timeErrorText,
        )
        Text(
            text = stringResource(R.string.chat_reminder_type_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        GlassSegmentedControl(
            options = ReminderTypes.map { stringResource(it.second) },
            selectedIndex = ReminderTypes.indexOfFirst { it.first == draft.type }.coerceAtLeast(0),
            onSelect = {
                onUpdate(latestDraft.copy(title = title, time = time, type = ReminderTypes[it].first, errorMessage = null))
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

internal fun shouldUseAuthenticatedComposerImageLoader(
    hasLocalPreview: Boolean,
    rawUrl: String,
    baseUrl: String,
): Boolean {
    if (hasLocalPreview) return false
    val resolvedUrl = resolveApiImageUrl(rawUrl, baseUrl)
    return isChatAttachmentUrl(resolvedUrl, baseUrl)
}
