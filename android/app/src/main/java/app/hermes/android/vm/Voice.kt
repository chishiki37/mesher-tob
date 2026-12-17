package app.hermes.android.vm

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.hermes.android.core.AppContext
import app.hermes.android.core.AppScope
import app.hermes.android.core.Haptics
import app.hermes.android.core.PermissionBroker
import app.hermes.android.core.ServerSettings
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * On-device voice: dictation into the composer, read-aloud for replies, and a hands-free
 * conversation mode (listen → send after a pause → speak the reply → listen again).
 */
object Voice {
    var isListening by mutableStateOf(false)
    var isSpeaking by mutableStateOf(false)
    var transcript by mutableStateOf("")
    var conversationMode by mutableStateOf(false)
    private var _readAloud = mutableStateOf(ServerSettings.readAloud)
    var readAloud: Boolean
        get() = _readAloud.value
        set(v) { _readAloud.value = v; ServerSettings.readAloud = v }
    var error by mutableStateOf<String?>(null)

    private var listenGeneration = 0
    private var recognizer: SpeechRecognizer? = null
    private var onFinished: ((String) -> Unit)? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var onSpokenDone: (() -> Unit)? = null
    private var pendingSpeech: Pair<String, (() -> Unit)?>? = null

    suspend fun startListening(autoStopAfterPause: Boolean, partial: (String) -> Unit, finished: (String) -> Unit) {
        if (isListening) return
        val attempt = ++listenGeneration
        stopSpeaking()
        if (!PermissionBroker.request(Manifest.permission.RECORD_AUDIO)) {
            error = "Allow the microphone for Hermes in Android Settings."
            return
        }
        if (attempt != listenGeneration) return
        if (!SpeechRecognizer.isRecognitionAvailable(AppContext.app)) {
            error = "Speech recognition isn't available on this phone."
            return
        }
        val r = SpeechRecognizer.createSpeechRecognizer(AppContext.app)
        recognizer = r
        transcript = ""
        onFinished = finished
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(code: Int) {
                if (recognizer !== r) return
                cancelListening()
                error = "Speech recognition stopped. Check your draft before sending."
            }
            override fun onPartialResults(b: Bundle?) {
                if (recognizer !== r) return
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
                transcript = t
                partial(t)
            }
            override fun onResults(b: Bundle?) {
                if (recognizer !== r) return
                transcript = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (transcript.isNotBlank()) partial(transcript)
                finishListening()
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            if (!autoStopAfterPause) {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            }
        }
        isListening = true
        Haptics.soft()
        r.startListening(intent)
    }

    fun cancelListening() {
        ++listenGeneration
        conversationMode = false
        isListening = false
        onFinished = null
        val previous = recognizer
        recognizer = null
        previous?.cancel()
        previous?.destroy()
    }

    fun stopListening() {
        recognizer?.stopListening()
        finishListening()
    }

    private fun finishListening() {
        if (!isListening) return
        isListening = false
        val previous = recognizer
        recognizer = null
        previous?.destroy()
        val done = onFinished
        onFinished = null
        done?.invoke(transcript.trim())
    }

    fun speak(text: String, then: (() -> Unit)? = null) {
        val clean = plain(text)
        if (clean.isEmpty()) { then?.invoke(); return }
        stopSpeaking()
        val engine = tts
        if (engine == null || !ttsReady) {
            pendingSpeech = clean to then
            if (engine == null) {
                tts = TextToSpeech(AppContext.app) { status ->
                    AppScope.launch {
                        ttsReady = status == TextToSpeech.SUCCESS
                        if (ttsReady) {
                            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {}
                                override fun onDone(utteranceId: String?) { AppScope.launch { spoken() } }
                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) { AppScope.launch { spoken() } }
                            })
                            pendingSpeech?.let { (t, cb) -> pendingSpeech = null; speak(t, cb) }
                        } else {
                            error = "Text-to-speech isn't available on this phone."
                            pendingSpeech?.second?.invoke(); pendingSpeech = null
                        }
                    }
                }
            }
            return
        }
        onSpokenDone = then
        isSpeaking = true
        engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "hermes-reply")
    }

    private fun spoken() {
        isSpeaking = false
        val next = onSpokenDone
        onSpokenDone = null
        next?.invoke()
    }

    fun stopSpeaking() {
        pendingSpeech = null
        tts?.stop()
        isSpeaking = false
        onSpokenDone = null
    }

    /** Markdown → speakable text (drop code blocks, links' URLs, symbols). */
    fun plain(md: String): String {
        var s = md.replace(Regex("```[\\s\\S]*?```"), " (code omitted) ")
        s = s.replace(Regex("\\[([^\\]]+)\\]\\([^)]+\\)"), "$1")
        s = s.replace(Regex("[*_`#>|]"), "")
        return s.trim()
    }
}
