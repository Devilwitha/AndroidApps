package com.bollshii.droidagent.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.bollshii.droidagent.AppSettings
import com.bollshii.droidagent.MainActivity
import com.bollshii.droidagent.R
import com.bollshii.droidagent.chatSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Remote Control: Claude Code on the phone, controlled from claude.ai/code or the Claude app (official feature of
 * Claude Code, runs on the user's Claude plan). Claude Code runs in a visible Termux session (remote.sh); this
 * foreground service keeps DroidAgent's tools (MCP bridge) available for its sessions while it runs.
 */
class RemoteControlService : Service(), BridgeBackend {
    companion object {
        private const val CHANNEL = "remote"
        private const val NOTIFICATION_ID = 8
        private const val ACTION_START = "com.bollshii.droidagent.REMOTE_START"
        private const val ACTION_STOP = "com.bollshii.droidagent.REMOTE_STOP"
        private const val CHECK_INTERVAL_MS = 2 * 60_000L

        var running by mutableStateOf(false)
            private set
        var status by mutableStateOf("")
            private set

        /** Starts DroidAgent's tools for the remote sessions and opens Termux with Remote Control. */
        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, RemoteControlService::class.java).setAction(ACTION_START))
        }

        /** Only the tools again, e.g. after DroidAgent was restarted while Remote Control kept running in Termux. */
        fun resume(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, RemoteControlService::class.java))
            } catch (e: Exception) {
                status = "Konnte nicht fortsetzen: ${e.message}"
            }
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, RemoteControlService::class.java).setAction(ACTION_STOP))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var settings: AppSettings
    private lateinit var tools: AgentTools
    private var bridge: McpBridge? = null
    private var watch: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        tools = chatSession.tools
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Remote Control", NotificationManager.IMPORTANCE_LOW))
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification("Startet …"),
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
            )
        } catch (e: Exception) {
            // Android refuses foreground services started from the background (e.g. a restart by the system);
            // the app resumes Remote Control's tools when it is opened.
            status = "Wartet, bis DroidAgent geöffnet wird."
            stopSelf()
            return
        }
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running) return START_NOT_STICKY
        if (intent?.action == ACTION_STOP) {
            update("Wird beendet …")
            scope.launch {
                try {
                    ClaudeCode.stopRemote(this@RemoteControlService)
                } catch (_: Exception) {
                }
                finish("Beendet.")
            }
            return START_NOT_STICKY
        }
        val b = try {
            ensureBridge()
        } catch (e: Exception) {
            finish("DroidAgent-Werkzeuge konnten nicht gestartet werden: ${e.message}")
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_START) {
            try {
                Termux.openSession(this, ClaudeCode.remoteArgs(this, settings, b.mcpUrl), "DroidAgent Remote Control")
                settings.remoteActive = true
                update("Läuft in Termux – dort stehen Link und QR-Code. In claude.ai/code oder der Claude-App „${ClaudeCode.remoteName}“ wählen.")
            } catch (e: Exception) {
                finish(e.message ?: "Termux konnte nicht geöffnet werden.")
                return START_NOT_STICKY
            }
        } else {
            update("Läuft – DroidAgent-Werkzeuge wieder verfügbar.")
        }
        watchProcess()
        return START_STICKY
    }

    private fun ensureBridge(): McpBridge = bridge ?: run {
        val token = settings.remoteToken.ifEmpty { McpBridge.newToken().also { settings.remoteToken = it } }
        McpBridge(this, settings.remotePort, token).also {
            bridge = it
            settings.remotePort = it.port
        }
    }

    /** Ends the service when Remote Control was closed in Termux (Ctrl+C, window closed). */
    private fun watchProcess() {
        watch?.cancel()
        watch = scope.launch {
            while (isActive) {
                delay(CHECK_INTERVAL_MS)
                val alive = try {
                    ClaudeCode.remoteRunning(this@RemoteControlService)
                } catch (_: Exception) {
                    true // Termux not reachable right now: check again later
                }
                if (!alive) finish("Remote Control wurde in Termux beendet.")
            }
        }
    }

    private fun finish(text: String) {
        settings.remoteActive = false
        watch?.cancel()
        bridge?.close()
        bridge = null
        status = text
        running = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        bridge?.close()
        bridge = null
        running = false
        super.onDestroy()
    }

    private fun update(text: String) {
        status = text
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, RemoteControlService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Remote Control aktiv")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .addAction(0, "Beenden", stop)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    // ---------- BridgeBackend: DroidAgent's tools for the remote sessions ----------

    override fun toolList(): JSONArray = ClaudeCode.toolSchemas(tools)

    override suspend fun callTool(name: String, args: JSONObject): ToolOutcome {
        scope.launch { update("Läuft – zuletzt: ${tools.summarize(name, args).ifBlank { name }.take(80)}") }
        return tools.execute(name, args)
    }

    /** Not used: in Remote Control, Claude Code asks on the connected device (claude.ai/code, Claude app). */
    override suspend fun permission(toolName: String, input: JSONObject): String? = null
}
