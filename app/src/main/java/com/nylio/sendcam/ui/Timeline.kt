package com.nylio.sendcam.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.R
import kotlin.math.abs
import kotlin.math.roundToInt

const val SHORTEST_CLIP = 500f

val SPEEDS = listOf(1f, 0.5f, 0.25f, 2f)

/** With tenths, as in 0:07.4 */
fun precise(ms: Long) = "%d:%02d.%d".format(java.util.Locale.ENGLISH, ms / 60_000, ms / 1000 % 60, ms / 100 % 10)

@Composable
fun PlayerButtons(
    playing: Boolean, onPlay: () -> Unit, position: () -> Float, durationMs: Long,
    speed: Float, onSpeed: () -> Unit, muted: Boolean, onMute: () -> Unit, follows: Boolean? = null, onFollows: (Boolean) -> Unit = {},
) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    IconButton(onPlay) {
        if (playing) Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause)) else Icon(Icons.Filled.PlayArrow, stringResource(R.string.play))
    }
    Time(position, durationMs, Modifier.weight(1f))
    val speedName = stringResource(R.string.speed)
    TextButton(onSpeed, Modifier.semantics { stateDescription = speedName }, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Text(if (speed % 1f == 0f) "${speed.toInt()}×" else "$speed×", color = Chalk)
    }
    // Null: the app did not see the climber's movements, as in imported videos
    if (follows != null) IconToggleButton(
        follows, onFollows,
        colors = IconButtonDefaults.iconToggleButtonColors(contentColor = Chalk, checkedContainerColor = Chalk, checkedContentColor = Wall),
    ) { Icon(painterResource(R.drawable.ic_follow), stringResource(R.string.follow_climber)) }
    IconButton(onMute) {
        Icon(painterResource(if (muted) R.drawable.ic_sound_off else R.drawable.ic_sound_on), stringResource(if (muted) R.string.sound_on else R.string.sound_off))
    }
}

/** Always one line, in a size that depends only on the length of the video, so nothing moves while it plays. */
@Composable
private fun Time(position: () -> Float, durationMs: Long, modifier: Modifier) = BoxWithConstraints(modifier) {
    val normal = MaterialTheme.typography.titleMedium.steady()
    val measurer = rememberTextMeasurer()
    val total = precise(durationMs)
    val style = remember(normal, total, constraints.maxWidth, LocalDensity.current) {
        val widest = measurer.measure("$total / $total", normal, softWrap = false, maxLines = 1).size.width + 1
        if (widest <= constraints.maxWidth) normal else normal.copy(fontSize = normal.fontSize * (constraints.maxWidth.toFloat() / widest))
    }
    TimeText(position, total, style)
}

/** On its own, so that only this text is redrawn while playing. */
@Composable
private fun TimeText(position: () -> Float, total: String, style: TextStyle) =
    Text("${precise(position().toLong())} / $total", style = style, softWrap = false, maxLines = 1)

private enum class Part { Start, End, Time }

/**
 * The whole video as a strip of pictures. Drag a handle to trim, drag anywhere else to move the time.
 * All times are in milliseconds from the start of the file. onTrim and onTrimEnd get true for the start handle.
 */
@Composable
fun Timeline(
    duration: Float, from: Float, to: Float, position: () -> Float, pictures: List<Bitmap>,
    onSeek: (Float) -> Unit, onSeekEnd: () -> Unit, onTrim: (Float, Float, Boolean) -> Unit, onTrimEnd: (Boolean) -> Unit, modifier: Modifier = Modifier,
) {
    val whole = duration.coerceAtLeast(1f)
    val now by rememberUpdatedState(Triple(from, to, whole))
    val seek by rememberUpdatedState(onSeek)
    val seekEnd by rememberUpdatedState(onSeekEnd)
    val trim by rememberUpdatedState(onTrim)
    val trimEnd by rememberUpdatedState(onTrimEnd)
    val images = remember(pictures) { pictures.map { it.asImageBitmap() } }
    val shortest = minOf(SHORTEST_CLIP, whole)
    val name = stringResource(R.string.timeline)
    val startHere = stringResource(R.string.start_here)
    val endHere = stringResource(R.string.end_here)

    Canvas(
        modifier.fillMaxWidth().height(64.dp).systemGestureExclusion() // else a handle at the edge would go back
            .semantics {
                contentDescription = name
                progressBarRangeInfo = ProgressBarRangeInfo(position().coerceIn(0f, whole), 0f..whole)
                setProgress { onSeek(it.coerceIn(0f, whole)); onSeekEnd(); true }
                customActions = listOf(
                    CustomAccessibilityAction(startHere) { onTrim(position().coerceIn(0f, to - shortest), to, true); onTrimEnd(true); true },
                    CustomAccessibilityAction(endHere) { onTrim(from, position().coerceIn(from + shortest, whole), false); onTrimEnd(false); true },
                )
            }
            .pointerInput(Unit) {
                val handle = HANDLE.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val (start, end, all) = now
                    val width = size.width - 2 * handle
                    val x = down.position.x
                    val startX = handle + start / all * width
                    val endX = handle + end / all * width
                    val reach = 22.dp.toPx() // outwards from the handle; inwards less, to leave room for the time
                    val inner = minOf(10.dp.toPx(), (endX - startX) / 3)
                    val onStart = x in startX - handle - reach..startX + inner
                    val onEnd = x in endX - inner..endX + handle + reach
                    val part = when {
                        onStart && onEnd -> if (abs(x - startX) < abs(x - endX)) Part.Start else Part.End
                        onStart -> Part.Start
                        onEnd -> Part.End
                        else -> Part.Time
                    }
                    var moved = false
                    fun move(toX: Float) {
                        val by = (toX - x) / width * all
                        when (part) {
                            Part.Start -> trim((start + by).coerceIn(0f, end - minOf(SHORTEST_CLIP, end)), end, true)
                            Part.End -> trim(start, (end + by).coerceIn(minOf(start + SHORTEST_CLIP, all), all), false)
                            Part.Time -> seek(((toX - handle) / width * all).coerceIn(0f, all))
                        }
                        moved = true
                    }
                    if (part == Part.Time) move(x)
                    horizontalDrag(down.id) { it.consume(); move(it.position.x) }
                    if (moved) if (part == Part.Time) seekEnd() else trimEnd(part == Part.Start)
                }
            },
    ) {
        val handle = HANDLE.toPx()
        val width = size.width - 2 * handle
        val top = 4.dp.toPx()
        val tall = size.height - 2 * top
        fun x(ms: Float) = handle + ms / whole * width
        val strip = Path().apply { addRoundRect(RoundRect(handle, top, handle + width, top + tall, CornerRadius(6.dp.toPx()))) }
        clipPath(strip) {
            drawRect(Panel)
            val cell = width / SLOTS
            images.forEachIndexed { i, image ->
                // Fills its cell, cut above and below
                val part = (image.width * tall / cell).coerceAtMost(image.height.toFloat())
                drawImage(
                    image, IntOffset(0, ((image.height - part) / 2).roundToInt()), IntSize(image.width, part.roundToInt()),
                    IntOffset((handle + i * cell).roundToInt(), top.roundToInt()), IntSize(cell.roundToInt() + 1, tall.roundToInt()),
                )
            }
            drawRect(Wall.copy(.72f), Offset(handle, top), Size(x(from) - handle, tall))
            drawRect(Wall.copy(.72f), Offset(x(to), top), Size(handle + width - x(to), tall))
        }
        // The frame around the chosen part, thick at both ends to hold on to
        val line = 3.dp.toPx()
        val frame = Path().apply {
            fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
            addRoundRect(RoundRect(x(from) - handle, top - line, x(to) + handle, top + tall + line, CornerRadius(8.dp.toPx())))
            addRect(androidx.compose.ui.geometry.Rect(x(from), top, x(to), top + tall))
        }
        drawPath(frame, Chalk)
        for (middle in listOf(x(from) - handle / 2, x(to) + handle / 2)) {
            drawLine(Wall, Offset(middle, size.height * .36f), Offset(middle, size.height * .64f), 2.5.dp.toPx(), StrokeCap.Round)
        }
        val here = x(position().coerceIn(0f, whole))
        drawLine(Wall, Offset(here, 0f), Offset(here, size.height), 7.dp.toPx(), StrokeCap.Round)
        drawLine(Chalk, Offset(here, 1.dp.toPx()), Offset(here, size.height - 1.dp.toPx()), 3.5.dp.toPx(), StrokeCap.Round)
    }
}

/** How many pictures the strip has room for. */
const val SLOTS = 9
private val HANDLE = 16.dp
