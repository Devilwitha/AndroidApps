package com.bollshii.droidisland

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.graphics.drawable.toBitmap

/** Feeds notifications and the currently playing media session into the island. */
class IslandNotificationListener : NotificationListenerService() {

    private var sessionManager: MediaSessionManager? = null
    private var controller: MediaController? = null
    private val main = Handler(Looper.getMainLooper())
    private val lastShown = HashMap<String, Long>()

    private val component get() = ComponentName(this, IslandNotificationListener::class.java)

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list -> pick(list) }

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            if (state?.state == PlaybackState.STATE_PLAYING && controller?.playbackState?.state != PlaybackState.STATE_PLAYING) {
                pick(sessionManager?.getActiveSessions(component))
            } else {
                publish()
            }
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onSessionDestroyed() = pick(safeSessions())
    }

    override fun onListenerConnected() {
        IslandSettings.init(this)
        val msm = getSystemService(MediaSessionManager::class.java)
        sessionManager = msm
        try {
            msm.addOnActiveSessionsChangedListener(sessionsListener, component, main)
            pick(msm.getActiveSessions(component))
        } catch (_: SecurityException) {
        }
    }

    override fun onListenerDisconnected() {
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) {
        }
        controller?.unregisterCallback(callback)
        controller = null
        IslandBus.media.value = null
        IslandBus.controls = null
    }

    private fun safeSessions(): List<MediaController>? = try {
        sessionManager?.getActiveSessions(component)
    } catch (_: SecurityException) {
        null
    }

    private fun pick(list: List<MediaController>?) {
        val next = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
        if (next?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(callback)
            controller = next
            next?.registerCallback(callback, main)
        }
        publish()
    }

    private fun publish() {
        val c = controller
        val md = c?.metadata
        if (c == null || md == null) {
            IslandBus.media.value = null
            IslandBus.controls = null
            return
        }
        val st = c.playbackState
        IslandBus.media.value = MediaInfo(
            title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: "",
            artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "",
            art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON),
            playing = st?.state == PlaybackState.STATE_PLAYING,
            packageName = c.packageName,
            durationMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION),
            positionMs = st?.position ?: 0L,
            positionUpdateTime = st?.lastPositionUpdateTime ?: SystemClock.elapsedRealtime(),
            speed = st?.playbackSpeed ?: 1f,
        )
        IslandBus.controls = object : MediaControls {
            override fun playPause() {
                if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play()
            }
            override fun next() = c.transportControls.skipToNext()
            override fun previous() = c.transportControls.skipToPrevious()
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val cfg = IslandSettings.config.value
        if (!cfg.notifications) return
        val n = sbn.notification
        if (sbn.packageName == packageName || sbn.isOngoing) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.category in setOf(
                Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_SERVICE,
                Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SYSTEM,
            )
        ) return
        val ranking = Ranking()
        if (currentRanking?.getRanking(sbn.key, ranking) == true && ranking.importance < NotificationManager.IMPORTANCE_DEFAULT) return

        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_TEXT) ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
            ?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        // Apps often re-post the same notification; animate it only once in a while.
        val now = SystemClock.elapsedRealtime()
        if (now - (lastShown[sbn.key] ?: 0L) < 3000) return
        lastShown[sbn.key] = now
        if (lastShown.size > 200) lastShown.clear()

        val pm = packageManager
        val appName = try {
            pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) {
            sbn.packageName
        }
        val icon = try {
            (n.getLargeIcon()?.loadDrawable(this) ?: pm.getApplicationIcon(sbn.packageName)).toBitmap(128, 128)
        } catch (_: Exception) {
            null
        }
        IslandBus.alerts.tryEmit(
            NotificationAlert(appName, title.ifBlank { appName }, text, icon, n.contentIntent, cfg.alertSeconds * 1000L)
        )
    }
}
