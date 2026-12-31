package com.nylio.sendcam.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

/** More than this is no use for filming a whole boulder. */
const val CLOSEST_ZOOM = 3f

private const val HOLD_MS = 250L
private const val SLOW_TAP_MS = 500L // chalky fingers press longer
private val TRAVEL = 220.dp // finger movement for the whole range

/** The same movement always zooms by the same factor. [part] goes from 0 to 1. It rests at 1×. */
fun zoomAt(part: Float, widest: Float, closest: Float): Float {
    val zoom = widest * (closest / widest).pow(part.coerceIn(0f, 1f))
    return if (abs(ln(zoom)) < .035f) 1f else zoom
}

fun zoomPart(zoom: Float, widest: Float, closest: Float) = (ln(zoom / widest) / ln(closest / widest)).coerceIn(0f, 1f)

@Composable
private fun zoomName(zoom: Float, widest: Float) =
    if (zoom < .95f && zoom < widest * 1.02f) stringResource(R.string.wide) else "%.1f×".format(Locale.ENGLISH, zoom).replace(".0×", "×")

/** Tap for wide or 1×. Hold and slide sideways for anything in between and closer. [beside] is hidden while sliding. */
@Composable
fun ZoomButton(zoom: Float, widest: Float, closest: Float, onZoom: (Float) -> Unit, modifier: Modifier = Modifier, beside: @Composable () -> Unit = {}) {
    var sliding by remember { mutableStateOf(false) }
    val now by rememberUpdatedState(Triple(zoom, widest, closest))
    val set by rememberUpdatedState(onZoom)
    val buzz = LocalHapticFeedback.current
    fun toggle() = now.let { (z, wide) -> set(if (abs(z - 1f) < .02f) wide else 1f) }

    val name = zoomName(zoom, widest)
    val label = stringResource(R.string.zoom)
    val switch = stringResource(R.string.zoom_switch)
    Box(modifier.fillMaxWidth().height(68.dp), Alignment.Center) {
        if (!sliding) Box(Modifier.align(Alignment.CenterEnd).padding(end = 12.dp)) { beside() }
        if (sliding) {
            Scale(zoom, widest, closest)
            Text(
                name, // above the finger
                Modifier.offset(y = (-64).dp).background(Wall.copy(.8f), CircleShape).padding(horizontal = 18.dp, vertical = 6.dp).widthIn(min = 64.dp), // 2× as wide as 1.9×
                color = Chalk, textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall.steady(),
            )
        }
        Box(
            Modifier.size(104.dp, 64.dp).alpha(if (sliding) 0f else 1f).background(Wall.copy(.8f), CircleShape)
                .clearAndSetSemantics {
                    contentDescription = label
                    stateDescription = name
                    role = Role.Button
                    onClick(switch) { toggle(); true }
                    progressBarRangeInfo = ProgressBarRangeInfo(zoomPart(zoom, widest, closest), 0f..1f)
                    setProgress { onZoom(zoomAt(it, widest, closest)); true }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val slop = 16.dp.toPx()
                        // True: lifted. False: moved. Null: held.
                        val lifted = withTimeoutOrNull(HOLD_MS) {
                            var result: Boolean? = null
                            while (result == null) {
                                val c = awaitPointerEvent().changes.find { it.id == down.id }
                                if (c == null || !c.pressed) result = true
                                else if (abs(c.position.x - down.position.x) > slop) result = false
                            }
                            result
                        }
                        if (lifted == true) return@awaitEachGesture toggle()

                        val (from, wide, close) = now
                        val part = zoomPart(from, wide, close)
                        var last = from
                        var moved = false
                        sliding = true
                        buzz.performHapticFeedback(HapticFeedbackType.LongPress)
                        try {
                            while (true) {
                                val c = awaitPointerEvent().changes.find { it.id == down.id } ?: break
                                val by = c.position.x - down.position.x
                                if (!c.pressed) {
                                    if (!moved && c.uptimeMillis - down.uptimeMillis < SLOW_TAP_MS) toggle()
                                    break
                                }
                                c.consume()
                                if (!moved && abs(by) < 4.dp.toPx()) continue // a resting finger trembles
                                moved = true
                                val next = zoomAt(part + by / TRAVEL.toPx(), wide, close)
                                if (next != last) {
                                    if (next == 1f || next == wide || next == close) buzz.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    last = next
                                    set(next)
                                }
                            }
                        } finally {
                            sliding = false
                        }
                    }
                },
            Alignment.Center,
        ) { Text(name, color = Chalk, style = MaterialTheme.typography.headlineSmall) }
    }
}

@Composable
private fun Scale(zoom: Float, widest: Float, closest: Float) =
    Canvas(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(64.dp).background(Wall.copy(.8f), CircleShape).padding(horizontal = 32.dp)) {
        fun x(z: Float) = zoomPart(z, widest, closest) * size.width
        fun tick(z: Float, tall: Float, wide: Float, strong: Boolean) = drawLine(
            if (strong) Chalk else Dust.copy(.6f), Offset(x(z), center.y - tall.dp.toPx() / 2), Offset(x(z), center.y + tall.dp.toPx() / 2), wide.dp.toPx(), StrokeCap.Round,
        )
        for (tenth in (widest * 10).toInt() + 1..(closest * 10).toInt()) {
            val whole = tenth % 10 == 0
            tick(tenth / 10f, if (whole) 22f else 10f, if (whole) 2.5f else 1.5f, whole)
        }
        tick(zoom, 44f, 5f, true)
    }
