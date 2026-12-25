package vn.uit.healthos.feature.chat

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import vn.uit.healthos.R

/**
 * Wraps Android [SpeechRecognizer] for Vietnamese (`vi-VN`) partial and final voice dictation.
 *
 * When the recognizer ends a session on its own, the final text or error is delivered first and
 * `onListeningChanged(false)` follows, so callers waiting for a result always learn that none is coming.
 */
class VoiceInput(
    private val context: Context,
    private val onPartialText: (String) -> Unit,
    private val onFinalText: (String) -> Unit,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onError: (Int) -> Unit,
) {
    private var recognizer: SpeechRecognizer? = null
    private var stopRequested = false

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun startListening() {
        if (!isAvailable()) {
            onError(R.string.chat_voice_unavailable)
            return
        }
        cancel()
        stopRequested = false
        var ready = false
        val sr = SpeechRecognizer.createSpeechRecognizer(context, fallbackRecognizer())
        sr.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    ready = true
                    onListeningChanged(true)
                }

                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onError(error: Int) {
                    release()
                    // Without a message the end signal below still lets the caller leave its waiting state.
                    voiceErrorMessage(error, ready, stopRequested)?.let(onError)
                    onListeningChanged(false)
                }

                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    release()
                    if (!text.isNullOrBlank()) onFinalText(text)
                    onListeningChanged(false)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!text.isNullOrBlank()) onPartialText(text)
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            },
        )
        recognizer = sr
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        sr.startListening(intent)
    }

    /** Null keeps the phone's own choice of recognition service. */
    private fun fallbackRecognizer(): ComponentName? {
        val selected = runCatching {
            Settings.Secure.getString(context.contentResolver, SELECTED_RECOGNIZER_SETTING)
        }.getOrNull()
        val installed = context.packageManager
            .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name).flattenToString() }
        return recognizerToUse(selected, installed)?.let(ComponentName::unflattenFromString)
    }

    /** Ends dictation but still delivers the final result through onResults, which then releases the recognizer. */
    fun stopListening() {
        stopRequested = true
        recognizer?.stopListening()
    }

    /**
     * Drops the session without a result, e.g. when the screen goes away. The caller asked for this, so it is not
     * reported back through onListeningChanged.
     */
    fun cancel() {
        recognizer?.cancel()
        release()
    }

    private fun release() {
        recognizer?.destroy()
        recognizer = null
    }
}

private const val SELECTED_RECOGNIZER_SETTING = "voice_recognition_service"
private val GOOGLE_RECOGNIZER_PACKAGES = listOf("com.google.android.tts", "com.google.android.googlequicksearchbox")

/**
 * The service to ask for by name, or null to use the one [selected] on the phone. Some phones (HyperOS) select none
 * and offer no working setting for it, although Google's recognizer is among the [installed] components.
 */
internal fun recognizerToUse(selected: String?, installed: List<String>): String? {
    if (!selected.isNullOrBlank()) return null
    return GOOGLE_RECOGNIZER_PACKAGES.firstNotNullOfOrNull { name ->
        installed.firstOrNull { it.substringBefore('/') == name }
    }
}

/**
 * The message for a recognizer [error], or null when there is nothing to tell. `ERROR_CLIENT` after the caller stopped
 * is just a quick tap; before the recognizer was ever [ready] and with nobody stopping it, the phone has no working
 * recognition service (another app can declare one, so `isRecognitionAvailable` is true while none is selected).
 */
internal fun voiceErrorMessage(error: Int, ready: Boolean, stopRequested: Boolean): Int? = when (error) {
    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.chat_voice_no_match
    SpeechRecognizer.ERROR_CLIENT -> if (ready || stopRequested) null else R.string.chat_voice_no_service
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> R.string.chat_voice_network
    else -> R.string.chat_voice_failed
}
