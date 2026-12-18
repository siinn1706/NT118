package vn.uit.healthos.feature.chat

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Text-to-Speech controller for reading AI doctor answers aloud in the active [ChatLocale]. */
class VoiceOutput(
    context: Context,
    private val onUtteranceFinished: (String) -> Unit = {},
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var ready = false
    @Volatile
    private var released = false
    private var tts: TextToSpeech? = null

    init {
        var pendingSyncStatus: Int? = null
        val created = TextToSpeech(context.applicationContext) { status ->
            if (tts == null) {
                pendingSyncStatus = status
            } else {
                onEngineInit(status)
            }
        }
        tts = created
        pendingSyncStatus?.let(::onEngineInit)
    }

    private fun onEngineInit(status: Int) {
        if (released || status != TextToSpeech.SUCCESS) return
        val engine = tts ?: return
        val locale = ttsLocaleFor(Locale.getDefault())
        val res = engine.setLanguage(locale)
        ready = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
        if (ready) {
            engine.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit

                    override fun onDone(utteranceId: String?) {
                        notifyFinished(utteranceId)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        notifyFinished(utteranceId)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        notifyFinished(utteranceId)
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        notifyFinished(utteranceId)
                    }
                },
            )
        }
    }

    private fun notifyFinished(utteranceId: String?) {
        if (released || utteranceId == null) return
        mainHandler.post {
            if (!released) onUtteranceFinished(utteranceId)
        }
    }

    fun speak(text: String, utteranceId: String = DEFAULT_UTTERANCE_ID): Boolean {
        val engine = tts
        if (released || !ready || engine == null || text.isBlank()) return false
        val cleaned = text.replace("**", "").replace("*", "").replace("#", "").trim()
        if (cleaned.isEmpty()) return false
        return engine.speak(cleaned, TextToSpeech.QUEUE_FLUSH, null, utteranceId) == TextToSpeech.SUCCESS
    }

    fun stop() {
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        released = true
        ready = false
        val engine = tts
        tts = null
        mainHandler.removeCallbacksAndMessages(null)
        runCatching {
            engine?.setOnUtteranceProgressListener(null)
            engine?.stop()
            engine?.shutdown()
        }
    }

    internal companion object {
        const val DEFAULT_UTTERANCE_ID = "healthos_ai_tts"

        /** Picks the TTS locale matching [ChatLocale] so spoken output matches the AI reply language. */
        fun ttsLocaleFor(deviceLocale: Locale): Locale =
            if (ChatLocale.of(deviceLocale) == "vi") Locale.forLanguageTag("vi-VN") else Locale.US
    }
}
