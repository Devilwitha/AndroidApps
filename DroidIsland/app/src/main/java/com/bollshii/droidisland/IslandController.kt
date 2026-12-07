package com.bollshii.droidisland

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Island UI state: shows alerts one after another and handles taps. */
class IslandController(
    private val scope: CoroutineScope,
    private val openNotification: (NotificationAlert) -> Unit,
) {
    var alert by mutableStateOf<Alert?>(null)
        private set
    var mediaExpanded by mutableStateOf(false)
        private set

    private val queue = Channel<Alert>(Channel.UNLIMITED)
    private val dismiss = Channel<Unit>(Channel.CONFLATED)
    private var collapseJob: Job? = null

    init {
        scope.launch { IslandBus.alerts.collect { queue.send(it) } }
        scope.launch { IslandBus.expandMediaRequests.collect { expandMedia() } }
        scope.launch {
            for (a in queue) {
                dismiss.tryReceive() // drop a stale dismiss
                alert = a
                withTimeoutOrNull(a.durationMs) { dismiss.receive() }
                alert = null
                delay(420) // let the island shrink before the next one
            }
        }
    }

    fun onTap() {
        val a = alert
        when {
            a is NotificationAlert -> {
                openNotification(a)
                dismiss.trySend(Unit)
            }
            a != null -> dismiss.trySend(Unit)
            mediaExpanded -> collapse()
            IslandBus.media.value != null -> expandMedia()
        }
    }

    fun onLongPress() {
        if (alert != null) dismiss.trySend(Unit) else if (IslandBus.media.value != null) expandMedia()
    }

    fun expandMedia() {
        mediaExpanded = true
        collapseJob?.cancel()
        collapseJob = scope.launch {
            delay(IslandSettings.config.value.mediaExpandSeconds * 1000L)
            mediaExpanded = false
        }
    }

    /** Keeps the expanded media view open while the user interacts with it. */
    fun touchMedia() {
        if (mediaExpanded) expandMedia()
    }

    fun collapse() {
        collapseJob?.cancel()
        mediaExpanded = false
    }
}
