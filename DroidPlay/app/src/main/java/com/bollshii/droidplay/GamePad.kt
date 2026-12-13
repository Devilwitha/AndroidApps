package com.bollshii.droidplay

import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Where the on-screen controls send their input (the running core). */
interface PadInput {
    fun key(keyCode: Int, pressed: Boolean)

    /** Directional pad: x/y each -1, 0 or 1 (y down positive, like Android's hat axes). */
    fun dpad(x: Float, y: Float)

    /** Left analog stick (3DS circle pad): x/y in -1..1. */
    fun analog(x: Float, y: Float)
}

private class PadStyle(val opacity: Float, val scale: Float, val haptics: Boolean)

/**
 * The on-screen controls over the game. Areas without a control let touches through to the game below
 * (the DS/3DS touch screen). [portrait]: controls in the lower part, the picture is aligned to the top.
 */
@Composable
fun GamePadOverlay(
    pad: Pad,
    portrait: Boolean,
    opacity: Float,
    scale: Float,
    haptics: Boolean,
    showControls: Boolean,
    input: PadInput,
    onMenu: () -> Unit,
) {
    val style = PadStyle(opacity, scale, haptics)
    Box(Modifier.fillMaxSize()) {
        // Menu (pause) – always there, also with hidden controls.
        Box(
            Modifier.align(if (portrait) Alignment.BottomCenter else Alignment.TopCenter)
                .then(if (portrait) Modifier.navigationBarsPadding().padding(bottom = 6.dp) else Modifier.padding(top = 6.dp))
                .size(width = 56.dp, height = 30.dp)
                .background(Color.White.copy(alpha = opacity * 0.35f), RoundedCornerShape(15.dp))
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false).consume()
                        while (true) {
                            val e = awaitPointerEvent()
                            e.changes.forEach { it.consume() }
                            if (e.changes.none { it.pressed }) break
                        }
                        onMenu()
                    }
                },
            contentAlignment = Alignment.Center,
        ) { Text("❚❚", color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp) }

        if (!showControls) return@Box
        if (portrait) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                    .padding(start = 12.dp, end = 12.dp, bottom = 40.dp).height(300.dp * scale),
            ) { Controls(pad, style, input) }
        } else {
            Box(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp)) { Controls(pad, style, input) }
        }
    }
}

@Composable
private fun BoxScope.Controls(pad: Pad, s: PadStyle, input: PadInput) {
    val k = s.scale
    // Shoulder buttons
    if (pad != Pad.GB) {
        Row(Modifier.align(Alignment.TopStart), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PadKey("L", KeyEvent.KEYCODE_BUTTON_L1, s, input, Modifier.size(78.dp * k, 40.dp * k), RoundedCornerShape(12.dp))
            if (pad == Pad.N3DS) PadKey("ZL", KeyEvent.KEYCODE_BUTTON_L2, s, input, Modifier.size(54.dp * k, 40.dp * k), RoundedCornerShape(12.dp))
        }
        Row(Modifier.align(Alignment.TopEnd), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (pad == Pad.N3DS) PadKey("ZR", KeyEvent.KEYCODE_BUTTON_R2, s, input, Modifier.size(54.dp * k, 40.dp * k), RoundedCornerShape(12.dp))
            PadKey("R", KeyEvent.KEYCODE_BUTTON_R1, s, input, Modifier.size(78.dp * k, 40.dp * k), RoundedCornerShape(12.dp))
        }
    }
    // Left side: D-pad (3DS: circle pad above a smaller D-pad)
    if (pad == Pad.N3DS) {
        Column(Modifier.align(Alignment.CenterStart).offset(y = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Stick(118.dp * k, s, input)
            DPad(104.dp * k, s, input)
        }
    } else {
        DPad(150.dp * k, s, input, Modifier.align(Alignment.CenterStart).offset(y = 14.dp))
    }
    // Right side: face buttons
    val face = 60.dp * k
    if (pad == Pad.GB || pad == Pad.GBA) {
        Box(Modifier.align(Alignment.CenterEnd).offset(y = 14.dp).size(150.dp * k, 130.dp * k)) {
            PadKey("B", KeyEvent.KEYCODE_BUTTON_B, s, input, Modifier.align(Alignment.BottomStart).size(face), CircleShape)
            PadKey("A", KeyEvent.KEYCODE_BUTTON_A, s, input, Modifier.align(Alignment.TopEnd).size(face), CircleShape)
        }
    } else {
        Box(Modifier.align(Alignment.CenterEnd).offset(y = 14.dp).size(face * 2.75f)) {
            PadKey("X", KeyEvent.KEYCODE_BUTTON_X, s, input, Modifier.align(Alignment.TopCenter).size(face), CircleShape)
            PadKey("Y", KeyEvent.KEYCODE_BUTTON_Y, s, input, Modifier.align(Alignment.CenterStart).size(face), CircleShape)
            PadKey("A", KeyEvent.KEYCODE_BUTTON_A, s, input, Modifier.align(Alignment.CenterEnd).size(face), CircleShape)
            PadKey("B", KeyEvent.KEYCODE_BUTTON_B, s, input, Modifier.align(Alignment.BottomCenter).size(face), CircleShape)
        }
    }
    // Select / Start
    Row(Modifier.align(Alignment.BottomCenter), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        PadKey("SELECT", KeyEvent.KEYCODE_BUTTON_SELECT, s, input, Modifier.size(70.dp * k, 30.dp * k), RoundedCornerShape(15.dp), 10)
        PadKey("START", KeyEvent.KEYCODE_BUTTON_START, s, input, Modifier.size(70.dp * k, 30.dp * k), RoundedCornerShape(15.dp), 10)
    }
}

/** Waits until all pointers of the current gesture are up, consuming the events. */
private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.trackUntilUp(onMove: (PointerInputChange) -> Unit = {}) {
    while (true) {
        val e = awaitPointerEvent()
        e.changes.forEach { onMove(it); it.consume() }
        if (e.changes.none { it.pressed }) break
    }
}

@Composable
private fun PadKey(label: String, keyCode: Int, s: PadStyle, input: PadInput, modifier: Modifier, shape: Shape, textSize: Int = 16) {
    var pressed by remember { mutableStateOf(false) }
    val view = LocalView.current
    Box(
        modifier
            .background(Color.White.copy(alpha = s.opacity * if (pressed) 0.55f else 0.22f), shape)
            .border(1.5.dp, Color.White.copy(alpha = s.opacity * 0.7f), shape)
            .pointerInput(keyCode) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false).consume()
                    pressed = true
                    input.key(keyCode, true)
                    if (s.haptics) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    try {
                        trackUntilUp()
                    } finally {
                        pressed = false
                        input.key(keyCode, false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White.copy(alpha = (s.opacity + 0.25f).coerceAtMost(1f)), fontSize = textSize.sp, fontWeight = FontWeight.Bold)
    }
}

/** 8-way directional pad. */
@Composable
private fun DPad(size: Dp, s: PadStyle, input: PadInput, modifier: Modifier = Modifier) {
    var dir by remember { mutableStateOf(0 to 0) }
    val view = LocalView.current
    Box(
        modifier.size(size).pointerInput(Unit) {
            fun update(p: Offset) {
                val cx = this.size.width / 2f
                val cy = this.size.height / 2f
                val dx = (p.x - cx) / cx
                val dy = (p.y - cy) / cy
                val next = if (hypot(dx, dy) < 0.22f) 0 to 0 else {
                    val sector = ((atan2(dy, dx) / (PI / 4)).roundToInt() + 8) % 8
                    listOf(1 to 0, 1 to 1, 0 to 1, -1 to 1, -1 to 0, -1 to -1, 0 to -1, 1 to -1)[sector]
                }
                if (next != dir) {
                    if (s.haptics && next != (0 to 0)) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    dir = next
                    input.dpad(next.first.toFloat(), next.second.toFloat())
                }
            }
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                update(down.position)
                try {
                    trackUntilUp { if (it.id == down.id && it.pressed) update(it.position) }
                } finally {
                    dir = 0 to 0
                    input.dpad(0f, 0f)
                }
            }
        },
    ) {
        val base = Color.White.copy(alpha = s.opacity * 0.22f)
        val lit = Color.White.copy(alpha = s.opacity * 0.6f)
        val edge = Color.White.copy(alpha = s.opacity * 0.7f)
        Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width
            val arm = w / 3f
            fun arm(x: Float, y: Float, on: Boolean) {
                drawRoundRect(if (on) lit else base, Offset(x, y), Size(arm, arm), androidx.compose.ui.geometry.CornerRadius(arm * 0.18f))
                drawRoundRect(edge, Offset(x, y), Size(arm, arm), androidx.compose.ui.geometry.CornerRadius(arm * 0.18f), style = androidx.compose.ui.graphics.drawscope.Stroke(3f))
            }
            arm(arm, 0f, dir.second < 0)
            arm(arm, 2 * arm, dir.second > 0)
            arm(0f, arm, dir.first < 0)
            arm(2 * arm, arm, dir.first > 0)
            drawRect(base, Offset(arm, arm), Size(arm, arm))
        }
    }
}

/** Analog stick (3DS circle pad). */
@Composable
private fun Stick(size: Dp, s: PadStyle, input: PadInput) {
    var knob by remember { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.size(size)
            .background(Color.White.copy(alpha = s.opacity * 0.16f), CircleShape)
            .border(1.5.dp, Color.White.copy(alpha = s.opacity * 0.6f), CircleShape)
            .pointerInput(Unit) {
                fun update(p: Offset) {
                    val r = this.size.width / 2f
                    var dx = (p.x - r) / r
                    var dy = (p.y - r) / r
                    val len = hypot(dx, dy)
                    if (len > 1f) { dx /= len; dy /= len }
                    knob = Offset(dx, dy)
                    input.analog(dx, dy)
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    update(down.position)
                    try {
                        trackUntilUp { if (it.id == down.id && it.pressed) update(it.position) }
                    } finally {
                        knob = Offset.Zero
                        input.analog(0f, 0f)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val travel = size / 3
        Box(
            Modifier.offset { IntOffset((knob.x * travel.toPx()).roundToInt(), (knob.y * travel.toPx()).roundToInt()) }
                .size(size / 2.2f)
                .background(Color.White.copy(alpha = s.opacity * 0.5f), CircleShape),
        )
    }
}
