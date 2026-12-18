package vn.uit.healthos.feature.chat

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import vn.uit.healthos.navigation.ChatRoute

fun NavGraphBuilder.chatGraph(
    onOpenSafety: () -> Unit,
) {
    composable<ChatRoute> { entry ->
        val viewModel: ChatViewModel = hiltViewModel()
        val state by viewModel.state.collectAsStateWithLifecycle()
        val context = LocalContext.current
        LifecycleResumeEffect(viewModel) {
            viewModel.onVisible()
            onPauseOrDispose { }
        }

        // A prompt handed over by navigation (the Ask AI widget) only prefills the composer, once per unique prompt.
        val route = entry.toRoute<ChatRoute>()
        val prompt = route.prompt
        var lastAppliedPrompt by rememberSaveable(entry.id) { mutableStateOf<String?>(null) }
        LaunchedEffect(prompt, lastAppliedPrompt) {
            if (!prompt.isNullOrBlank() && lastAppliedPrompt != prompt) {
                viewModel.onInputChange(prompt)
                lastAppliedPrompt = prompt
            }
        }

        // A shared image is queued in ChatViewModel until conversationId is ready, then uploaded and cleaned up.
        val sharedImagePath = route.sharedImagePath
        var lastQueuedSharedPath by rememberSaveable(entry.id) { mutableStateOf<String?>(null) }
        LaunchedEffect(sharedImagePath, lastQueuedSharedPath) {
            if (!sharedImagePath.isNullOrBlank() && lastQueuedSharedPath != sharedImagePath) {
                lastQueuedSharedPath = sharedImagePath
                viewModel.enqueueSharedImage(sharedImagePath)
            }
        }

        ChatScreen(
            state = state,
            onInputChange = viewModel::onInputChange,
            onSend = { viewModel.sendPrompt() },
            onSendPrompt = { prompt -> viewModel.sendPrompt(overrideText = prompt) },
            onStopStreaming = viewModel::stopStreaming,
            onRetryLast = viewModel::retryLastFailed,
            onLoadMore = viewModel::loadMoreHistory,
            onAttachImage = { uri -> viewModel.attachPhoto(context, uri) },
            onRemoveAttachment = viewModel::removeAttachment,
            onOpenQuickReminder = viewModel::openQuickReminder,
            onUpdateReminderDraft = viewModel::updateReminderDraft,
            onDismissReminderDraft = viewModel::dismissReminderDraft,
            onSaveReminder = viewModel::saveQuickReminder,
            onOpenSafety = onOpenSafety,
            onReload = viewModel::loadConversation,
        )
    }
}
