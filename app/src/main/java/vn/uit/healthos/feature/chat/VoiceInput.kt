package vn.uit.healthos.feature.chat

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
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

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun startListening() {
        if (!isAvailable()) {
            onError(R.string.chat_voice_unavailable)
            return
        }
        cancel()
        val sr = SpeechRecognizer.createSpeechRecognizer(context)
        sr.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = onListeningChanged(true)
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onError(error: Int) {
                    release()
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> onError(R.string.chat_voice_no_match)
                        // A stop right after start (quick tap) ends here without a message; the end signal below
                        // still lets the caller leave its waiting state.
                        SpeechRecognizer.ERROR_CLIENT -> Unit
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> onError(R.string.chat_voice_network)
                        else -> onError(R.string.chat_voice_failed)
                    }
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

    /** Ends dictation but still delivers the final result through onResults, which then releases the recognizer. */
    fun stopListening() {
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
