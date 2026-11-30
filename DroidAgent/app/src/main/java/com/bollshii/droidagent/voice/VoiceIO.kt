package com.bollshii.droidagent.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/** Speech-to-text with the device's recognizer (e.g. Google). Must be used on the main thread. */
class SpeechInput(
    private val ctx: Context,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onListening: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
) {
    private var recognizer: SpeechRecognizer? = null

    fun start() {
        stop()
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            onError("Keine Spracherkennung verfügbar. Bitte die Google-App bzw. „Spracherkennung von Google“ installieren.")
            return
        }
        // The wake word listener must release the microphone while we listen here.
        Hotword.hold(this)
        val r = SpeechRecognizer.createSpeechRecognizer(ctx)
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = onListening(true)
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
            }

            override fun onResults(results: Bundle?) {
                onListening(false)
                Hotword.release(this@SpeechInput)
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank()) onError("Nichts verstanden.") else onFinal(text)
            }

            override fun onError(error: Int) {
                onListening(false)
                Hotword.release(this@SpeechInput)
                onError(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Nichts verstanden – tippe aufs Mikrofon und sprich noch einmal."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mikrofon-Berechtigung fehlt."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Spracherkennung: Netzwerkfehler."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Spracherkennung ist beschäftigt."
                        else -> "Spracherkennung fehlgeschlagen (Code $error)."
                    }
                )
            }
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        )
        recognizer = r
    }

    fun stop() {
        if (recognizer != null) onListening(false) // destroy() sends no callback, so reset the UI here
        recognizer?.destroy()
        recognizer = null
        Hotword.release(this)
    }
}

/**
 * Speaks answers with the system text-to-speech engine, like Gemini: sentences are queued as soon as
 * they are complete, other audio (music) is ducked while speaking. Used on the main thread.
 */
class Speaker(ctx: Context) : TextToSpeech.OnInitListener {
    private val app = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val tts = TextToSpeech(app, this)
    private var ready = false
    private var unavailable = false
    private val pending = ArrayList<String>()
    private var queued = 0
    private var generation = 0
    private var seq = 0
    private var focus: AudioFocusRequest? = null

    /** Why speech output does not work properly, or null. */
    var problem by mutableStateOf<String?>(null)
        private set
    var speaking by mutableStateOf(false)
        private set
    var rate = 1.0f

    /** Called on the main thread when everything queued has been spoken (not after [stop]). */
    var onIdle: (() -> Unit)? = null

    override fun onInit(status: Int) {
        main.post { init(status) }
    }

    private fun init(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            unavailable = true
            problem = "Keine Sprachausgabe verfügbar. Bitte „Sprachausgabe von Google“ installieren bzw. als Standard wählen."
            pending.clear()
            speaking = false
            return
        }
        val lang = tts.setLanguage(Locale.getDefault())
        if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
            problem = "Für ${Locale.getDefault().displayLanguage} fehlen Sprachdaten – in den Sprachausgabe-Einstellungen herunterladen."
        }
        tts.setAudioAttributes(attrs)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                main.post { finished(utteranceId) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                main.post { finished(utteranceId) }
            }
        })
        ready = true
        val waiting = pending.toList()
        pending.clear()
        waiting.forEach(::enqueue)
    }

    /** Queues text (markdown is stripped). */
    fun say(text: String) {
        val clean = plain(text).take(TextToSpeech.getMaxSpeechInputLength() - 1)
        if (clean.isBlank() || unavailable) return
        if (!ready) {
            pending += clean
            speaking = true
            return
        }
        enqueue(clean)
    }

    private fun enqueue(text: String) {
        if (queued == 0) gainFocus()
        queued++
        speaking = true
        tts.setSpeechRate(rate)
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, "g$generation-${seq++}")
    }

    private fun finished(id: String?) {
        if (id == null || !id.startsWith("g$generation-")) return
        if (queued > 0) queued--
        if (queued == 0 && pending.isEmpty()) {
            speaking = false
            releaseFocus()
            onIdle?.invoke()
        }
    }

    fun stop() {
        generation++
        pending.clear()
        queued = 0
        if (ready) tts.stop()
        speaking = false
        releaseFocus()
    }

    private fun gainFocus() {
        if (focus != null) return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
        audio.requestAudioFocus(req)
        focus = req
        Hotword.hold(this)
    }

    private fun releaseFocus() {
        focus?.let { audio.abandonAudioFocusRequest(it) }
        focus = null
        Hotword.release(this)
    }

    companion object {
        /** Strips markdown so the voice doesn't read symbols. */
        fun plain(md: String): String = md
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("`([^`]*)`"), "$1")
            .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
            .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
            .replace(Regex("(?m)^#+\\s*"), "")
            .replace(Regex("(?m)^\\s*[-*+>]\\s+"), "")
            .replace(Regex("(?m)^\\s*\\|?[-:| ]{3,}\\|?\\s*$"), "")
            .replace("|", ", ")
            .replace(Regex("[*~]"), "")
            .replace(Regex("[⏺⎿✻✓✗→←•]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}

/**
 * Cuts streamed markdown into speakable pieces as soon as a sentence (or line) is complete, so speech
 * starts while the answer is still being written. Code blocks are not read aloud.
 */
class SentenceSplitter(private val emit: (String) -> Unit) {
    private val buf = StringBuilder()
    private var inCode = false
    private var codeAnnounced = false

    fun add(text: String) {
        buf.append(text)
        drain(false)
    }

    /** Speaks whatever is left (end of a text block). */
    fun flush() {
        drain(true)
        buf.clear()
        inCode = false
    }

    fun reset() {
        buf.clear()
        inCode = false
        codeAnnounced = false
    }

    private fun drain(final: Boolean) {
        while (buf.isNotEmpty()) {
            if (inCode) {
                val end = buf.indexOf("```")
                if (end < 0) {
                    // Keep a possibly half-received closing fence.
                    if (final) buf.clear() else if (buf.length > 2) buf.delete(0, buf.length - 2)
                    return
                }
                buf.delete(0, end + 3)
                inCode = false
                continue
            }
            val fence = buf.indexOf("```")
            val cut = sentenceEnd(if (fence >= 0) fence else buf.length)
            if (cut > 0) {
                say(buf.substring(0, cut))
                buf.delete(0, cut)
                continue
            }
            if (fence >= 0) {
                say(buf.substring(0, fence))
                buf.delete(0, fence + 3)
                inCode = true
                if (!codeAnnounced) {
                    emit("Den Code siehst du auf dem Bildschirm.")
                    codeAnnounced = true
                }
                continue
            }
            if (final) {
                say(buf.toString())
                buf.clear()
            }
            return
        }
    }

    /** End index (exclusive) of the first complete sentence before [limit], or -1. */
    private fun sentenceEnd(limit: Int): Int {
        for (i in 0 until limit) {
            val c = buf[i]
            if (c == '\n') {
                if (buf.substring(0, i).isNotBlank()) return i + 1
                continue
            }
            if (c != '.' && c != '!' && c != '?') continue
            if (i + 1 >= buf.length || !buf[i + 1].isWhitespace()) continue
            if (i + 1 < 12) continue // too short ("1.", "z.B.") – wait for more
            if (c == '.') {
                // "3. Schritt" – a list number, not a sentence end.
                var j = i - 1
                while (j >= 0 && buf[j].isDigit()) j--
                if (j < i - 1 && (j < 0 || buf[j].isWhitespace())) continue
            }
            return i + 1
        }
        return -1
    }

    private fun say(s: String) {
        val p = Speaker.plain(s)
        if (p.isNotBlank()) emit(p)
    }
}
