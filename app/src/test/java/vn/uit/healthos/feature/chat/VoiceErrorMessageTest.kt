package vn.uit.healthos.feature.chat

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.uit.healthos.R

class VoiceErrorMessageTest {

    @Test
    fun clientErrorBeforeListeningStartedNamesTheMissingService() {
        assertEquals(
            R.string.chat_voice_no_service,
            voiceErrorMessage(SpeechRecognizer.ERROR_CLIENT, ready = false, stopRequested = false),
        )
    }

    @Test
    fun clientErrorCausedByTheUserStoppingStaysSilent() {
        assertNull(voiceErrorMessage(SpeechRecognizer.ERROR_CLIENT, ready = false, stopRequested = true))
        assertNull(voiceErrorMessage(SpeechRecognizer.ERROR_CLIENT, ready = true, stopRequested = false))
    }

    @Test
    fun otherErrorsAlwaysSayWhatWentWrong() {
        assertEquals(
            R.string.chat_voice_no_match,
            voiceErrorMessage(SpeechRecognizer.ERROR_NO_MATCH, ready = true, stopRequested = true),
        )
        assertEquals(
            R.string.chat_voice_network,
            voiceErrorMessage(SpeechRecognizer.ERROR_NETWORK, ready = true, stopRequested = false),
        )
        assertEquals(
            R.string.chat_voice_failed,
            voiceErrorMessage(SpeechRecognizer.ERROR_AUDIO, ready = false, stopRequested = false),
        )
    }
}
