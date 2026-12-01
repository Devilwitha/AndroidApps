package com.bollshii.droidisland.ui

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bollshii.droidisland.Alert
import com.bollshii.droidisland.ChargingAlert
import com.bollshii.droidisland.FoldAlert
import com.bollshii.droidisland.IslandBus
import com.bollshii.droidisland.IslandController
import com.bollshii.droidisland.IslandSettings
import com.bollshii.droidisland.MediaInfo
import com.bollshii.droidisland.NotificationAlert
import com.bollshii.droidisland.RingerAlert
import kotlinx.coroutines.delay

private enum class Mode { IDLE, MEDIA_COMPACT, MEDIA_EXPANDED, ALERT_COMPACT, ALERT_WIDE }

private val Green = Color(0xFF34C759)
private val Orange = Color(0xFFFF9F0A)
private val Red = Color(0xFFFF453A)
private val Gray = Color(0xFF9A9AA2)
private val Blue = Color(0xFF0A84FF)

@Composable
fun IslandRoot(c: IslandController, onWidth: (Int) -> Unit = {}) {
    val cfg by IslandSettings.config.collectAsState()
    val media by IslandBus.media.collectAsState()
    val alert = c.alert
    val screenW = LocalConfiguration.current.screenWidthDp.dp

    val hasMedia = cfg.media && media != null && (media?.playing == true || c.mediaExpanded)
    val mode = when {
        alert is NotificationAlert -> Mode.ALERT_WIDE
        alert != null -> Mode.ALERT_COMPACT
        hasMedia && c.mediaExpanded -> Mode.MEDIA_EXPANDED
        hasMedia -> Mode.MEDIA_COMPACT
        else -> Mode.IDLE
    }
    // On the wide inner screen of a Fold (or a tablet) a full-width island would look stretched.
    val wideW = minOf(screenW - 16.dp, cfg.wideMaxWidth.dp)
    val idleW = cfg.idleWidth.dp
    val idleH = cfg.idleHeight.dp
    val (targetW, targetH) = when (mode) {
        Mode.IDLE -> idleW to idleH
        Mode.MEDIA_COMPACT -> (idleW + 120.dp) to idleH
        Mode.ALERT_COMPACT -> (idleW + 170.dp) to (idleH + 4.dp)
        Mode.ALERT_WIDE -> wideW to cfg.notifHeight.dp
        Mode.MEDIA_EXPANDED -> wideW to cfg.mediaHeight.dp
    }
    // Springy, slightly overshooting size changes give the "liquid" feel.
    val sizeSpring = spring<Dp>(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow)
    val w by animateDpAsState(targetW, sizeSpring, label = "w")
    val h by animateDpAsState(targetH, sizeSpring, label = "h")
    val hidden = mode == Mode.IDLE && !cfg.showIdle
    val alpha by animateFloatAsState(if (hidden) 0f else 1f, tween(250), label = "alpha")

    // Fold opened/closed: the island bursts out of the camera with a bouncy scale and a glow ring.
    val pop = remember { Animatable(1f) }
    val glow = remember { Animatable(0f) }
    LaunchedEffect(alert) {
        if (alert is FoldAlert) {
            pop.snapTo(0.2f)
            glow.snapTo(1f)
            pop.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessLow))
        } else {
            pop.snapTo(1f) // never stay shrunk if the animation was interrupted
        }
    }
    LaunchedEffect(alert) {
        if (alert is FoldAlert) {
            delay(250)
            glow.animateTo(0f, tween(1400))
        } else {
            glow.snapTo(0f)
        }
    }
    val glowColor = if ((alert as? FoldAlert)?.opened == false) Color.White else Blue
    // Scale via the size itself: graphicsLayer scale does not redraw reliably in the overlay window.
    val drawW = w * pop.value
    val drawH = h * pop.value
    // The small pill stays fully round; the corner setting is for the large views.
    val isWide = mode == Mode.ALERT_WIDE || mode == Mode.MEDIA_EXPANDED
    val cornerMax by animateDpAsState(if (isWide) cfg.wideCorner.dp else 100.dp, tween(300), label = "corner")
    val drawCorner = minOf(drawH / 2, cornerMax)
    // Report the animated width (not the measured one) so the service can keep the island on screen.
    val density = LocalDensity.current
    SideEffect { onWidth(with(density) { drawW.roundToPx() }) }

    Box(
        Modifier
            // requiredSize: never let the (possibly narrower) window frame squeeze the island.
            .requiredSize(drawW, drawH)
            .graphicsLayer { this.alpha = alpha }
            .clip(RoundedCornerShape(drawCorner))
            .background(Color.Black)
            .border(2.dp, glowColor.copy(alpha = glow.value * 0.9f), RoundedCornerShape(drawCorner))
            .pointerInput(Unit) {
                detectTapGestures(onTap = { c.onTap() }, onLongPress = { c.onLongPress() })
            },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = Triple(mode, alert, media?.title),
            transitionSpec = {
                (fadeIn(tween(220, delayMillis = 120)) + scaleIn(tween(260, delayMillis = 100), initialScale = 0.92f)) togetherWith
                    fadeOut(tween(100))
            },
            label = "content",
        ) { (m, a, _) ->
            when (m) {
                Mode.IDLE -> Box(Modifier.fillMaxSize())
                Mode.MEDIA_COMPACT -> media?.let { MediaCompact(it) }
                Mode.MEDIA_EXPANDED -> media?.let { MediaExpanded(it, c) }
                Mode.ALERT_COMPACT, Mode.ALERT_WIDE -> a?.let { AlertContent(it) }
            }
        }
    }
}

@Composable
private fun Art(bitmap: Bitmap?, size: Dp, radius: Dp) {
    if (bitmap != null) {
        Image(
            bitmap.asImageBitmap(), null,
            Modifier.size(size).clip(RoundedCornerShape(radius)),
            contentScale = ContentScale.Crop,
        )
    } else {
        Box(Modifier.size(size).clip(RoundedCornerShape(radius)).background(Color(0xFF2C2C2E)), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.MusicNote, null, tint = Color.White, modifier = Modifier.size(size * 0.6f))
        }
    }
}

@Composable
private fun Equalizer(playing: Boolean, color: Color = Green) {
    val t = rememberInfiniteTransition(label = "eq")
    Row(Modifier.height(16.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(420, 300, 520, 360).forEachIndexed { i, ms ->
            val f by t.animateFloat(
                initialValue = 0.25f, targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(ms, delayMillis = i * 60, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                label = "bar$i",
            )
            Box(
                Modifier.width(3.dp).fillMaxHeight(if (playing) f else 0.25f)
                    .clip(RoundedCornerShape(2.dp)).background(color)
            )
        }
    }
}

@Composable
private fun MediaCompact(m: MediaInfo) {
    Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Art(m.art, 22.dp, 6.dp)
        Spacer(Modifier.weight(1f))
        Equalizer(m.playing)
        Spacer(Modifier.width(6.dp))
    }
}

@Composable
private fun MediaExpanded(m: MediaInfo, c: IslandController) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(m) {
        while (true) {
            now = SystemClock.elapsedRealtime(); delay(500)
        }
    }
    val pos = if (m.playing) m.positionMs + ((now - m.positionUpdateTime) * m.speed).toLong() else m.positionMs
    val progress = if (m.durationMs > 0) (pos.toFloat() / m.durationMs).coerceIn(0f, 1f) else 0f

    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Art(m.art, 56.dp, 12.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(m.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(m.artist, color = Gray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Equalizer(m.playing)
        }
        Spacer(Modifier.height(14.dp))
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color(0xFF3A3A3C))) {
            Box(Modifier.fillMaxWidth(progress).fillMaxHeight().clip(CircleShape).background(Color.White))
        }
        Row(Modifier.fillMaxWidth()) {
            Text(fmt(pos), color = Gray, fontSize = 11.sp)
            Spacer(Modifier.weight(1f))
            Text("-" + fmt((m.durationMs - pos).coerceAtLeast(0)), color = Gray, fontSize = 11.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { IslandBus.controls?.previous(); c.touchMedia() }) {
                Icon(Icons.Default.SkipPrevious, "Zurück", tint = Color.White, modifier = Modifier.size(30.dp))
            }
            IconButton(onClick = { IslandBus.controls?.playPause(); c.touchMedia() }) {
                Icon(if (m.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Wiedergabe", tint = Color.White, modifier = Modifier.size(38.dp))
            }
            IconButton(onClick = { IslandBus.controls?.next(); c.touchMedia() }) {
                Icon(Icons.Default.SkipNext, "Weiter", tint = Color.White, modifier = Modifier.size(30.dp))
            }
        }
    }
}

private fun fmt(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun AlertContent(a: Alert) {
    when (a) {
        is NotificationAlert -> Row(
            Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (a.icon != null) {
                Image(a.icon.asImageBitmap(), null, Modifier.size(46.dp).clip(CircleShape), contentScale = ContentScale.Crop)
            } else {
                Box(Modifier.size(46.dp).clip(CircleShape).background(Color(0xFF2C2C2E)))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(a.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(a.appName, color = Gray, fontSize = 11.sp, maxLines = 1)
                }
                if (a.text.isNotBlank()) {
                    Text(a.text, color = Color(0xFFD1D1D6), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        is ChargingAlert -> Row(
            Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (a.charging) "Lädt" else "Getrennt", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.weight(1f))
            val color = when {
                !a.charging -> Gray
                a.level <= 20 -> Red
                else -> Green
            }
            Text("${a.level} %", color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(6.dp))
            BatteryGlyph(a.level, color, a.charging)
        }

        is FoldAlert -> Row(
            Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val color = if (a.opened) Blue else Color.White
            FoldGlyph(a.opened, color)
            Spacer(Modifier.width(10.dp))
            Text(if (a.opened) "Aufgeklappt" else "Zugeklappt", color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text("${a.level} %", color = if (a.level <= 20) Red else Gray, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }

        is RingerAlert -> Row(
            Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val (icon, color, label) = when {
                a.vibrate -> Triple(Icons.Default.Vibration, Orange, "Vibration")
                a.silent -> Triple(Icons.Default.NotificationsOff, Red, "Lautlos")
                else -> Triple(Icons.Default.NotificationsActive, Color.White, "Klingeln")
            }
            Box(Modifier.size(26.dp).clip(CircleShape).background(color.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = color, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.weight(1f))
            Text(label, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Two display halves on a hinge: the right one swings open (or shut) like the phone itself. */
@Composable
private fun FoldGlyph(opened: Boolean, color: Color) {
    val angle = remember { Animatable(if (opened) -180f else 0f) }
    LaunchedEffect(opened) {
        angle.snapTo(if (opened) -180f else 0f)
        delay(180) // start once the island has grown
        angle.animateTo(if (opened) 0f else -180f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessLow))
    }
    val density = LocalDensity.current.density
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(11.dp, 20.dp).clip(RoundedCornerShape(3.dp)).background(color.copy(alpha = 0.45f)))
        Box(Modifier.size(1.5.dp, 20.dp).background(Color(0xFF3A3A3C)))
        Box(
            Modifier.size(11.dp, 20.dp)
                .graphicsLayer {
                    rotationY = angle.value
                    transformOrigin = TransformOrigin(0f, 0.5f) // the hinge
                    cameraDistance = 10f * density
                }
                .clip(RoundedCornerShape(3.dp))
                .background(color)
        )
    }
}

@Composable
private fun BatteryGlyph(level: Int, color: Color, charging: Boolean) {
    // Fill animates up from empty when the alert appears.
    val fill by animateFloatAsState(level / 100f, tween(700, delayMillis = 150), label = "battery")
    var started by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { started = 1L }
    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.width(30.dp).height(15.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF3A3A3C))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(if (started == 0L) 0f else fill).background(color))
        }
        if (charging) Icon(Icons.Default.Bolt, null, tint = Color.White, modifier = Modifier.size(13.dp))
    }
}
