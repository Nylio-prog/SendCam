package com.nylio.sendcam.ui

import android.graphics.Bitmap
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import com.nylio.sendcam.data.CROP_HEIGHT
import com.nylio.sendcam.data.Clip
import com.nylio.sendcam.data.CropPath
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.Session
import com.nylio.sendcam.data.frames
import com.nylio.sendcam.detect.Pt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext



@OptIn(UnstableApi::class)
@Composable
fun ClipScreen(clip: Clip, sessions: List<Session>, library: Library, onBack: () -> Unit) {
    val context = LocalContext.current
    var from by remember(clip.file) { mutableFloatStateOf(clip.trimStartMs.toFloat()) }
    var to by remember(clip.file) { mutableFloatStateOf(clip.trimEndMs.toFloat()) }
    var center by remember(clip.file) { mutableFloatStateOf(clip.cropCenter) }
    val path by produceState<CropPath?>(null, clip.file) { value = withContext(Dispatchers.IO) { CropPath.read(clip.path) } }
    var follows by remember(clip.file) { mutableStateOf(clip.follows) }
    var playing by remember { mutableStateOf(true) }
    var aspect by remember { mutableFloatStateOf(9f / 16f) }
    var position by remember(clip.file) { mutableFloatStateOf(clip.trimStartMs.toFloat()) }
    var target by remember(clip.file) { mutableStateOf<Float?>(null) } // where the finger wants to be
    var resume by remember(clip.file) { mutableStateOf(false) } // it was playing before the finger came down
    var speed by remember(clip.file) { mutableFloatStateOf(1f) }
    val pictures by produceState(emptyList<Bitmap>(), clip.file) { value = emptyList(); runCatching { frames(clip, SLOTS).collect { value = value + it } } }
    var menu by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var cutting by remember { mutableStateOf(false) }
    var cutFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val player = remember(clip.file) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(clip.file)))
            setSeekParameters(SeekParameters.EXACT)
            addListener(object : Player.Listener {
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { playing = playWhenReady }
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
        var asked = -1f
        while (true) {
            val wanted = target
            if (wanted == null) {
                asked = -1f
                val end = if (player.duration != C.TIME_UNSET) minOf(to.toLong(), player.duration - 40) else to.toLong()
                if (player.playWhenReady && player.currentPosition >= end) player.seekTo(from.toLong()) // repeat the chosen part
                position = player.currentPosition.toFloat()
            } else if (wanted != asked && player.playbackState != Player.STATE_BUFFERING) {
                // One picture at a time: asking for more than the phone can show would freeze the picture
                asked = wanted
                player.seekTo(wanted.toLong())
            }
            delay(16)
        }
    }
    LaunchedEffect(player, clip.muted) { player.volume = if (clip.muted) 0f else 1f }
    LaunchedEffect(player, speed) { player.setPlaybackSpeed(speed) }

    /** The finger moves the time, or one end of the trim. */
    fun drag(ms: Float) {
        if (target == null) { resume = player.playWhenReady; player.pause() }
        target = ms; position = ms
    }
    fun drop(ms: Float) {
        player.seekTo(ms.toLong())
        target = null; position = ms
        if (resume) player.play()
    }
    fun keep() = library.setCut(clip.id, from.toLong(), to.toLong(), center)

    Column(Modifier.fillMaxSize().background(Wall).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            KindSwitch(clip.kind, Modifier.weight(1f)) { library.setKind(listOf(clip.id), it) }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more)) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.move_to_session)) }, { menu = false; moving = true })
                    DropdownMenuItem({ Text(stringResource(R.string.delete_clip)) }, { menu = false; deleting = true })
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), Alignment.Center) {
            Box(Modifier.aspectRatio(aspect)) {
                AndroidView(
                    { (LayoutInflater.from(it).inflate(R.layout.player, null) as PlayerView).apply { this.player = player } },
                    Modifier.fillMaxSize(), update = { it.player = player },
                )
                val hint = stringResource(R.string.video_hint)
                val cropped = aspect < 4f / 5f
                val part = if (cropped) aspect / (4f / 5f) else 1f
                Canvas(
                    Modifier.fillMaxSize()
                        .clickable(onClickLabel = if (playing) stringResource(R.string.pause) else stringResource(R.string.play)) { if (playing) player.pause() else player.play() }
                        .pointerInput(clip.id, cropped) {
                            if (cropped) detectVerticalDragGestures(
                                onDragStart = {
                                    // Moved by hand: from now on it stays where it is put
                                    path?.takeIf { follows }?.let { follows = false; center = it.at(position.toLong()).y; library.setFollows(clip.id, false) }
                                },
                                onDragEnd = ::keep,
                            ) { _, dy ->
                                center = (center + dy / size.height).coerceIn(part / 2, 1 - part / 2)
                            }
                        }
                        .semantics { contentDescription = hint },
                ) {
                    if (cropped) {
                        val moving = path?.takeIf { follows }
                        val middle = moving?.at(position.toLong()) ?: Pt(.5f, center)
                        val halfWidth = (moving?.width ?: 1f) / 2
                        val halfHeight = (moving?.height ?: part) / 2
                        val top = (middle.y - halfHeight) * size.height
                        val bottom = (middle.y + halfHeight) * size.height
                        val left = (middle.x - halfWidth) * size.width
                        val right = (middle.x + halfWidth) * size.width
                        val dark = Wall.copy(.72f)
                        drawRect(dark, size = Size(size.width, top))
                        drawRect(dark, Offset(0f, bottom), Size(size.width, size.height - bottom))
                        drawRect(dark, Offset(0f, top), Size(left, bottom - top))
                        drawRect(dark, Offset(right, top), Size(size.width - right, bottom - top))
                    }
                }
                if (!playing) Icon(
                    Icons.Filled.PlayArrow, null,
                    Modifier.align(Alignment.Center).background(Color.Black.copy(.5f), MaterialTheme.shapes.extraLarge).padding(14.dp),
                )
            }
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            PlayerButtons(
                playing, { if (playing) player.pause() else player.play() }, { position }, clip.durationMs,
                speed, { speed = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size] }, clip.muted, { library.setMuted(clip.id, !clip.muted) },
                if (path != null) follows else null, { follows = it; library.setFollows(clip.id, it) },
            )
            Timeline(
                clip.durationMs.toFloat(), from, to, { position }, pictures,
                onSeek = ::drag, onSeekEnd = { drop(position) },
                onTrim = { start, end, isStart -> from = start; to = end; drag(if (isStart) start else end) },
                onTrimEnd = { start ->
                    keep()
                    // Shows the new start, or the last moments before the new end
                    drop(if (start) from else if (resume) maxOf(from, to - 1500) else to)
                },
                modifier = Modifier.padding(vertical = 6.dp),
            )
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (clip.muted) R.string.clip_length_muted else R.string.clip_length, precise((to - from).toLong())), Modifier.weight(1f), color = Dust, style = LocalTextStyle.current.steady())
                // The shown part begins at a key picture, so a moment before it can be left over
                if (cutting) Text(stringResource(R.string.deleting_rest), color = Dust)
                else if (clip.durationMs - (to - from) > 800) TextButton(
                    {
                        player.pause()
                        cutting = true
                        scope.launch {
                            library.setCut(clip.id, from.toLong(), to.toLong(), center).join()
                            cutFailed = !library.cut(clip.copy(trimStartMs = from.toLong(), trimEndMs = to.toLong()))
                            cutting = false
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(containerColor = Panel, contentColor = Chalk),
                ) { Text(stringResource(R.string.delete_rest)) }
            }
            if (cutFailed) Text(stringResource(R.string.rest_not_deleted))
            if (clip.unsure) Text(stringResource(R.string.check_ends), color = Dust)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            IconButton({ player.pause(); sharing = true }, Modifier.size(56.dp).background(Panel, RoundedCornerShape(18.dp))) { Icon(Icons.Filled.Share, stringResource(R.string.share_other)) }
            MainButton(stringResource(R.string.save_for_instagram), Modifier.weight(1f)) { player.pause(); saving = true }
        }
    }
    if (saving) SaveSheet(listOf(clip)) { saving = false }
    if (sharing) ShareSheet(listOf(clip), library) { sharing = false }
    if (deleting) AlertDialog(
        { deleting = false }, title = { Text(stringResource(R.string.delete_clip_title)) },
        text = { Text(stringResource(R.string.copies_stay)) },
        confirmButton = { TextButton({ deleting = false; onBack(); library.deleteClips(listOf(clip)) }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.keep), color = Chalk) } },
    )
    if (moving) SessionPicker(sessions.filter { it.id != clip.sessionId }, { moving = false }) { library.move(listOf(clip.id), it); moving = false; onBack() }
}
