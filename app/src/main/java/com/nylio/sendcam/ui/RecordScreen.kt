package com.nylio.sendcam.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nylio.sendcam.R
import com.nylio.sendcam.camera.RecordController
import com.nylio.sendcam.camera.RecordState
import com.nylio.sendcam.data.CROP_HEIGHT
import com.nylio.sendcam.data.Kind
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.cropMiddle
import com.nylio.sendcam.detect.Person
import kotlinx.coroutines.delay

private fun allowed(context: android.content.Context, p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

@Composable
fun RecordScreen(sessionId: Long, onTrim: (Long) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var camera by remember { mutableStateOf(allowed(context, Manifest.permission.CAMERA)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        camera = allowed(context, Manifest.permission.CAMERA)
    }
    LaunchedEffect(Unit) { if (!camera) ask.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) }
    if (camera) return Camera(sessionId, onTrim, onBack)
    if (asked) Column(Modifier.fillMaxSize().background(Wall).padding(32.dp), Arrangement.Center) {
        Text(stringResource(R.string.needs_camera), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.allow_camera), Modifier.padding(vertical = 12.dp), color = Dust)
        MainButton(stringResource(R.string.open_settings)) {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        }
        TextButton(onBack) { Text(stringResource(R.string.back), color = Chalk) }
    }
}

@Composable
private fun Camera(sessionId: Long, onTrim: (Long) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val controller = remember { RecordController(context.applicationContext, sessionId) }
    val state by controller.state.collectAsStateWithLifecycle()
    var view by remember { mutableStateOf<SurfaceView?>(null) }
    var missed by remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    val library = Library.get(context)
    var zoom by remember { mutableFloatStateOf(library.zoom) }
    val dims by library.dims.collectAsStateWithLifecycle()
    val follows by library.follows.collectAsStateWithLifecycle()
    var seenAt by remember { mutableFloatStateOf(.5f) }
    LaunchedEffect(state.climber, state.ready, state.filming) {
        if (!state.ready && !state.filming) seenAt = .5f else state.climber?.let { seenAt = cropMiddle(it) }
    }
    // The clip itself follows more calmly, as the whole climb is known by then
    val middle by animateFloatAsState(if (follows) seenAt else .5f, spring(stiffness = 14f), label = "crop")

    // The camera runs only while the screen is in front and its surface exists.
    DisposableEffect(owner, view) {
        val v = view ?: return@DisposableEffect onDispose { }
        fun startIfReady() {
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && v.holder.surface.isValid) controller.start(v.holder.surface, zoom)
        }
        val surface = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = startIfReady()
            override fun surfaceDestroyed(holder: SurfaceHolder) = controller.pause()
        }
        val lifecycle = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) startIfReady()
            if (event == Lifecycle.Event.ON_PAUSE) controller.pause()
        }
        v.holder.addCallback(surface)
        owner.lifecycle.addObserver(lifecycle)
        onDispose {
            v.holder.removeCallback(surface)
            owner.lifecycle.removeObserver(lifecycle)
        }
    }
    DisposableEffect(Unit) {
        val window = (context as Activity).window
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window.setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
            controller.release()
        }
    }
    fun rest(on: Boolean) {
        (context as Activity).window.setBrightness(if (on) .01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        controller.showPicture(!on)
    }
    Resting(state, dims && !missed && !state.byHand && !state.rescuing && state.error == null, ::rest) { resting -> Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxWidth().aspectRatio(9f / 16f).align(Alignment.Center)) {
            AndroidView({ SurfaceView(it).apply { holder.setFixedSize(1920, 1080); view = this } }, Modifier.fillMaxSize())
            if (!resting) Canvas(Modifier.fillMaxSize()) {
                drawCrop(middle)
                state.people.forEach { drawBody(it) }
            }
        }
        if (!resting) Live(state, zoom, onBack, onZoom = { zoom = it; controller.setZoom(it); library.zoom = it }, onCorrect = controller::correct,
            onByHand = { if (state.byHand) controller.stopByHand() else controller.startByHand() },
            onMissed = { missed = true }, onTrim = onTrim, follows = follows, onFollows = library::setFollows,
        )
    } }
    if (missed) {
        DisposableEffect(Unit) {
            controller.holdRewind(true)
            onDispose { controller.holdRewind(false) }
        }
        MissedSheet(remember { controller.rewindMs() }, library.rewindMinutes.value, { missed = false }) { controller.rescue(it); missed = false }
    }
}

private fun Window.setBrightness(value: Float) { attributes = attributes.also { it.screenBrightness = value } }

/** What the app is doing, in two or three words. */
@Composable
internal fun title(state: RecordState): String {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.filming) { while (state.filming) { now = System.currentTimeMillis(); delay(250) } }
    return when {
        state.error != null -> stringResource(R.string.camera_problem)
        state.rescuing -> stringResource(R.string.saving_climb)
        state.filming -> stringResource(R.string.filming, seconds(maxOf(now - state.filmingSinceMs, 0)))
        state.saved != null -> stringResource(when (state.saved.kind) { Kind.SEND -> R.string.send_saved; Kind.GOOD -> R.string.good_try_saved; Kind.ATTEMPT -> R.string.attempt_saved })
        state.ready -> stringResource(R.string.ready)
        else -> stringResource(R.string.fit_route)
    }
}

@Composable
internal fun Live(
    state: RecordState, zoom: Float, onBack: () -> Unit, onZoom: (Float) -> Unit, onCorrect: (Kind) -> Unit, onByHand: () -> Unit,
    onMissed: () -> Unit, onTrim: (Long) -> Unit, follows: Boolean = false, onFollows: (Boolean) -> Unit = {},
) {
    val saved = state.saved
    val detail = when {
        state.error != null -> stringResource(state.error)
        state.rescuing || state.filming || saved != null -> null
        state.ready -> stringResource(R.string.ready_text)
        else -> stringResource(R.string.fit_route_text)
    }
    // Text on top and buttons at the bottom, both outside the 4:5 area, so the whole route stays visible.
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).background(Wall.copy(.8f), RoundedCornerShape(24.dp))) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onBack) { Icon(Icons.Filled.Close, stringResource(R.string.stop_and_back)) }
                if (state.filming) Box(Modifier.padding(end = 10.dp).size(14.dp).background(Rec, CircleShape))
                Text(
                    title(state), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, maxLines = 1,
                    color = if (state.filming) Rec else if (saved?.kind == Kind.SEND) Tape else Chalk, style = MaterialTheme.typography.headlineSmall.steady(),
                )
            }
            if (detail != null) Text(detail, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), color = Dust, style = MaterialTheme.typography.bodyMedium)
            if (saved != null && !state.filming && !state.rescuing && state.error == null) {
                val button = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                if (saved.rescued) QuietButton(stringResource(R.string.trim_it), button) { onTrim(saved.clipId) }
                else KindSwitch(saved.kind, button, onCorrect)
            }
        }
        Spacer(Modifier.weight(1f))
        // Not while a climb is filmed by itself: the ground must stay where it is in the picture
        if ((!state.filming || state.byHand) && state.closest > state.widest) {
            ZoomButton(zoom, state.widest, minOf(state.closest, CLOSEST_ZOOM), onZoom) { if (!state.filming) FollowSwitch(follows, onFollows) }
        }
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp)) {
            if (state.byHand) MainButton(stringResource(R.string.stop_filming), Modifier.weight(1f), onClick = onByHand)
            else {
                QuietButton(stringResource(R.string.missed_climb), Modifier.weight(1f), enabled = !state.rescuing, onClick = onMissed)
                if (!state.filming) QuietButton(stringResource(R.string.film_manually), Modifier.weight(1f), onClick = onByHand)
            }
        }
    }
}

/** Lets the 4:5 crop move with the climber. Big enough for chalky fingers. */
@Composable
private fun FollowSwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    val description = stringResource(R.string.follow_climber)
    val color = if (on) Wall else Chalk
    Column(
        Modifier.size(92.dp, 64.dp).clip(RoundedCornerShape(32.dp)).background(if (on) Chalk else Wall.copy(.8f))
            .toggleable(on, role = Role.Switch, onValueChange = onChange).semantics { contentDescription = description },
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(R.drawable.ic_follow), null, Modifier.size(22.dp), tint = color)
        Text(stringResource(R.string.follow), Modifier.clearAndSetSemantics { }, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

/** Full minutes, or seconds while there is less. */
@Composable
private fun saveLast(ms: Long): String {
    val minutes = ((ms + 5_000) / 60_000).toInt()
    return if (minutes > 0 && ms - minutes * 60_000L < 5_000) stringResource(R.string.save_last_minutes, minutes) else stringResource(R.string.save_last_time, seconds(ms))
}

/** For a climb that was not filmed, or not from the start. rewindMs is null if the phone is too full to keep the last minutes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MissedSheet(rewindMs: Long?, minutes: Int, onClose: () -> Unit, onSave: (Kind) -> Unit) = ModalBottomSheet(onClose, containerColor = Panel) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp).navigationBarsPadding(), Arrangement.spacedBy(14.dp)) {
        if (rewindMs != null && rewindMs >= 2000) {
            Text(saveLast(rewindMs), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.missed_text), color = Dust)
            MainButton(stringResource(R.string.save_as_send), Modifier.fillMaxWidth()) { onSave(Kind.SEND) }
            for ((kind, text) in listOf(Kind.GOOD to R.string.save_as_good, Kind.ATTEMPT to R.string.save_as_attempt)) Button(
                { onSave(kind) }, Modifier.fillMaxWidth().heightIn(min = 56.dp), shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Seam, contentColor = Chalk),
            ) { Text(stringResource(text)) }
        } else {
            Text(stringResource(R.string.nothing_to_save), style = MaterialTheme.typography.headlineSmall)
            Text(
                stringResource(if (rewindMs == null) R.string.too_full else R.string.just_started, minutes),
                color = Dust,
            )
        }
    }
}

/** Darkens what a 4:5 post cuts off. */
private fun DrawScope.drawCrop(middle: Float) {
    val top = (middle - CROP_HEIGHT / 2) * size.height
    val bottom = (middle + CROP_HEIGHT / 2) * size.height
    drawRect(Color.Black.copy(.45f), size = Size(size.width, top))
    drawRect(Color.Black.copy(.45f), Offset(0f, bottom), Size(size.width, size.height - bottom))
}

private val bones = listOf(11 to 12, 11 to 13, 13 to 15, 12 to 14, 14 to 16, 11 to 23, 12 to 24, 23 to 24, 23 to 25, 25 to 27, 24 to 26, 26 to 28)

private fun DrawScope.drawBody(p: Person) = bones.forEach { (a, b) ->
    fun at(i: Int) = Offset(p.points[i].x * size.width, p.points[i].y * size.height)
    drawLine(Chalk.copy(.55f), at(a), at(b), 2.5.dp.toPx(), StrokeCap.Round)
}
