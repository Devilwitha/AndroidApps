package com.bollshii.droidagent.voice

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.bollshii.droidagent.AppSettings
import com.bollshii.droidagent.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Coordinates the microphone: while something else listens or speaks (assistant panel, chat mic,
 * speech output), the wake word listener pauses.
 */
object Hotword {
    private val holders = mutableSetOf<Any>()
    val held = MutableStateFlow(false)

    fun hold(owner: Any) = synchronized(holders) {
        holders += owner
        held.value = true
    }

    fun release(owner: Any) = synchronized(holders) {
        holders -= owner
        held.value = holders.isNotEmpty()
    }
}

/** Detects "Hey Bollshii" in recognized text, tolerant to the ways a recognizer may spell it. */
object WakeWord {
    const val PHRASE = "Hey Bollshii"
    private const val NAME = "bolshi"
    private val GREETINGS = setOf("hey", "hei", "hay", "he", "hej", "ey", "eh", "ei", "hi", "hallo", "okay", "ok", "yo")

    /** null = no wake word, otherwise the command spoken after it ("" if none). */
    fun match(text: String): String? {
        val tokens = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val words = tokens.map { it.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "") }
        for (i in words.indices) {
            for (n in 1..2) {
                if (i + n > words.size) break
                val name = normalize(words.subList(i, i + n).joinToString(""))
                if (name.length < 4 || name[0] !in "bpw") continue
                val d = distance(name, NAME)
                val greeted = i > 0 && words[i - 1] in GREETINGS
                if ((greeted && d <= 2) || (i == 0 && d <= 1)) {
                    return tokens.drop(i + n).joinToString(" ").trim(' ', ',', '.', '!', '?')
                }
            }
        }
        return null
    }

    /** Folds spelling variants: Bolschi, Boll-Shi, Bolshie, Bollshy, Polschi … → bolshi. */
    fun normalize(w: String): String = w.lowercase(Locale.ROOT)
        .replace("sch", "sh").replace("sj", "sh").replace("ch", "sh")
        .replace(Regex("(.)\\1+"), "$1")
        .replace("ie", "i").replace("ee", "i").replace('y', 'i').replace('z', 's')

    private fun distance(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }
}

/**
 * Listens for "Hey Bollshii" in the background (foreground service with a permanent notification) and
 * opens the assistant panel. Uses the on-device speech recognizer when available (offline, no data).
 * Real "Hey Google" runs on a low-power chip that only system apps may use, so this costs more battery.
 */
class HotwordService : Service() {
    companion object {
        private const val CHANNEL = "hotword"
        private const val NOTIFICATION_ID = 7
        private const val ACTION_STOP = "com.bollshii.droidagent.HOTWORD_STOP"

        var running by mutableStateOf(false)
            private set
        var lastHeard by mutableStateOf("")
            private set

        fun start(ctx: Context) {
            if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, HotwordService::class.java))
            } catch (e: Exception) {
                // Android refuses microphone services started from the background; the app retries when opened.
                lastHeard = "Konnte nicht starten: ${e.message}"
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, HotwordService::class.java))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var settings: AppSettings
    private var recognizer: SpeechRecognizer? = null
    private var useOnDevice = true
    private var failures = 0
    private var screenOn = true
    private val restart = Runnable { listen() }
    private var holdJob: kotlinx.coroutines.Job? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenOn = intent.action != Intent.ACTION_SCREEN_OFF
            if (screenOn) scheduleListen(300) else if (!settings.hotwordScreenOff) stopRecognizer()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "„${WakeWord.PHRASE}“", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(),
            if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
        )
        running = true
        screenOn = getSystemService(PowerManager::class.java).isInteractive
        ContextCompat.registerReceiver(
            this, screenReceiver,
            IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        holdJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            Hotword.held.collect { held -> if (held) stopRecognizer() else scheduleListen(700) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            settings.hotwordEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        scheduleListen(0)
        return START_STICKY
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, HotwordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Sag „${WakeWord.PHRASE}“")
            .setContentText("DroidAgent hört auf das Aktivierungswort.")
            .setContentIntent(open)
            .addAction(0, "Ausschalten", stop)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun scheduleListen(delayMs: Long) {
        main.removeCallbacks(restart)
        main.postDelayed(restart, delayMs)
    }

    private fun canListen() = !Hotword.held.value && (screenOn || settings.hotwordScreenOff)

    private fun listen() {
        stopRecognizer()
        if (!canListen()) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            lastHeard = "Keine Spracherkennung verfügbar."
            return
        }
        val onDevice = useOnDevice && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
        val r = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(this) else SpeechRecognizer.createSpeechRecognizer(this)
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {}

            override fun onResults(results: Bundle?) {
                failures = 0
                val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                candidates.firstOrNull()?.let { lastHeard = it }
                val command = candidates.firstNotNullOfOrNull { WakeWord.match(it) }
                if (command != null) wake(command) else scheduleListen(100)
            }

            override fun onError(error: Int) {
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> scheduleListen(100)
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        lastHeard = "Mikrofon-Berechtigung fehlt."
                        stopSelf()
                    }
                    12, 13 -> { // language not supported / unavailable on device → use the normal recognizer
                        useOnDevice = false
                        scheduleListen(500)
                    }
                    else -> {
                        failures++
                        scheduleListen(minOf(30_000L, 1000L shl minOf(failures, 5)))
                    }
                }
            }
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        )
        recognizer = r
    }

    private fun stopRecognizer() {
        main.removeCallbacks(restart)
        recognizer?.destroy()
        recognizer = null
    }

    /** Wake word heard: open the assistant panel, passing a command spoken in the same breath. */
    private fun wake(command: String) {
        stopRecognizer()
        val intent = Intent(this, AssistActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(AssistActivity.EXTRA_WAKE, true)
            .putExtra(AssistActivity.EXTRA_QUERY, command)
        if (Settings.canDrawOverlays(this)) {
            startActivity(intent)
        } else {
            // Without "display over other apps" Android blocks opening screens from the background.
            val pi = PendingIntent.getActivity(this, 2, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            getSystemService(NotificationManager::class.java).notify(
                NOTIFICATION_ID + 1,
                NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_launcher_monochrome)
                    .setContentTitle("${WakeWord.PHRASE} – tippen zum Öffnen")
                    .setContentText("Erlaube „Über anderen Apps einblenden“, damit sich der Assistent direkt öffnet.")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build(),
            )
        }
        scheduleListen(4000)
    }

    override fun onDestroy() {
        running = false
        stopRecognizer()
        holdJob?.cancel()
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}

/**
 * Invisible screen that starts the wake word service after a reboot: Android only allows a service that
 * uses the microphone to be started while the app is in the foreground.
 */
class StartHotwordActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HotwordService.start(this)
        finish()
        overridePendingTransition(0, 0)
    }
}
