package com.nylio.sendcam.ui

import android.net.Uri
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import com.nylio.sendcam.R
import com.nylio.sendcam.data.Clip
import com.nylio.sendcam.data.CROP_HEIGHT
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.Session
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Composable
fun ClipScreen(clip: Clip, sessions: List<Session>, library: Library, onBack: () -> Unit) {
    val context = LocalContext.current
    var from by remember(clip.id) { mutableFloatStateOf(clip.trimStartMs.toFloat()) }
    var to by remember(clip.id) { mutableFloatStateOf(clip.trimEndMs.toFloat()) }
    var center by remember(clip.id) { mutableFloatStateOf(clip.cropCenter) }
    var playing by remember { mutableStateOf(true) }
    var aspect by remember { mutableFloatStateOf(9f / 16f) }
    var menu by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    val player = remember(clip.id) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(clip.file)))
            setSeekParameters(SeekParameters.EXACT)
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
                override fun onVideoSizeChanged(size: VideoSize) { if (size.height > 0) aspect = size.width.toFloat() / size.height }
            })
            prepare()
            seekTo(clip.trimStartMs)
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleResumeEffect(player) { onPauseOrDispose { player.pause() } }
    LaunchedEffect(player) {
        while (true) { // repeat the chosen part
            val end = if (player.duration != C.TIME_UNSET) minOf(to.toLong(), player.duration - 40) else to.toLong()
            if (player.playWhenReady && player.currentPosition >= end) player.seekTo(from.toLong())
            delay(30)
        }
    }
    fun keep() = library.setCut(clip.id, from.toLong(), to.toLong(), center)

    Column(Modifier.fillMaxSize().background(Wall).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(if (clip.isSend) "Send" else "Attempt", color = if (clip.isSend) Hold else Chalk, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            Box {
                IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Move to another session") }, { menu = false; moving = true })
                    DropdownMenuItem({ Text("Delete clip") }, { menu = false; deleting = true })
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), Alignment.Center) {
            Box(Modifier.aspectRatio(aspect)) {
                AndroidView(
                    { (LayoutInflater.from(it).inflate(R.layout.player, null) as PlayerView).apply { this.player = player } },
                    Modifier.fillMaxSize(), update = { it.player = player },
                )
                val cropped = aspect < 4f / 5f
                val part = if (cropped) aspect / (4f / 5f) else 1f
                Canvas(
                    Modifier.fillMaxSize()
                        .clickable(onClickLabel = if (playing) "Pause" else "Play") { if (player.isPlaying) player.pause() else player.play() }
                        .pointerInput(clip.id, cropped) {
                            if (cropped) detectVerticalDragGestures(onDragEnd = ::keep) { _, dy ->
                                center = (center + dy / size.height).coerceIn(part / 2, 1 - part / 2)
                            }
                        }
                        .semantics { contentDescription = "Video. Drag up or down to move the 4:5 crop." },
                ) {
                    if (cropped) {
                        val top = (center - part / 2) * size.height
                        val bottom = (center + part / 2) * size.height
                        drawRect(Wall.copy(.72f), size = Size(size.width, top))
                        drawRect(Wall.copy(.72f), Offset(0f, bottom), Size(size.width, size.height - bottom))
                    }
                }
                if (!playing) Icon(
                    Icons.Filled.PlayArrow, null,
                    Modifier.align(Alignment.Center).background(Color.Black.copy(.5f), MaterialTheme.shapes.extraLarge).padding(14.dp),
                )
            }
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text("Trim", style = MaterialTheme.typography.titleMedium)
                Text(seconds((to - from).toLong()), color = Dust, style = MaterialTheme.typography.titleMedium)
            }
            RangeSlider(
                from..to,
                {
                    val movedStart = it.start != from
                    if (it.endInclusive - it.start >= 500) {
                        from = it.start; to = it.endInclusive
                        player.pause()
                        player.seekTo((if (movedStart) from else to).toLong())
                    }
                },
                valueRange = 0f..clip.durationMs.toFloat().coerceAtLeast(1f),
                onValueChangeFinished = { keep(); player.seekTo(from.toLong()); player.play() },
                colors = SliderDefaults.colors(thumbColor = Chalk, activeTrackColor = Chalk, inactiveTrackColor = Seam),
            )
            if (clip.unsure) Text("You left the picture here, so check the end.", color = Dust)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(10.dp)) {
            QuietButton(if (clip.isSend) "Move to attempts" else "Move to sends", Modifier.weight(1f)) { library.setSend(listOf(clip.id), !clip.isSend) }
            MainButton("Save", Modifier) { player.pause(); saving = true }
        }
    }
    if (saving) SaveSheet(listOf(clip)) { saving = false }
    if (deleting) AlertDialog(
        { deleting = false }, title = { Text("Delete this clip?") },
        text = { Text("A copy already saved to your gallery stays there.") },
        confirmButton = { TextButton({ deleting = false; onBack(); library.deleteClips(listOf(clip)) }) { Text("Delete") } },
        dismissButton = { TextButton({ deleting = false }) { Text("Keep", color = Chalk) } },
    )
    if (moving) SessionPicker(sessions.filter { it.id != clip.sessionId }, { moving = false }) { library.move(listOf(clip.id), it); moving = false; onBack() }
}
