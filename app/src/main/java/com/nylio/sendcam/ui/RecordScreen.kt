package com.nylio.sendcam.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nylio.sendcam.camera.RecordController
import com.nylio.sendcam.camera.RecordState
import com.nylio.sendcam.data.CROP_HEIGHT
import com.nylio.sendcam.data.cropCenterFor
import com.nylio.sendcam.data.fitsCrop
import com.nylio.sendcam.detect.Person
import com.nylio.sendcam.detect.Pt
import com.nylio.sendcam.detect.Result
import com.nylio.sendcam.detect.Route
import kotlinx.coroutines.delay
import kotlin.math.abs

private fun allowed(context: android.content.Context, p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

@Composable
fun RecordScreen(sessionId: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    var camera by remember { mutableStateOf(allowed(context, Manifest.permission.CAMERA)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        camera = allowed(context, Manifest.permission.CAMERA)
    }
    LaunchedEffect(Unit) { if (!camera) ask.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) }
    if (camera) return Camera(sessionId, onBack)
    if (asked) Column(Modifier.fillMaxSize().background(Wall).padding(32.dp), Arrangement.Center) {
        Text("SendCam needs your camera", style = MaterialTheme.typography.headlineSmall)
        Text("Allow it in the settings to film your climbs.", Modifier.padding(vertical = 12.dp), color = Dust)
        MainButton("Open settings") {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        }
        TextButton(onBack) { Text("Back", color = Chalk) }
    }
}

@Composable
private fun Camera(sessionId: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val controller = remember { RecordController(context.applicationContext, sessionId) }
    val state by controller.state.collectAsStateWithLifecycle()
    var view by remember { mutableStateOf<SurfaceView?>(null) }
    var frozen by remember { mutableStateOf<Bitmap?>(null) } // the picture on which the holds are being marked
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    val owner = LocalLifecycleOwner.current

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
            controller.release()
        }
    }
    BackHandler { if (frozen != null) frozen = null else onBack() }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxWidth().aspectRatio(9f / 16f).align(Alignment.Center)) {
            AndroidView({ SurfaceView(it).apply { holder.setFixedSize(1920, 1080); view = this } }, Modifier.fillMaxSize())
            if (frozen == null) Canvas(Modifier.fillMaxSize()) {
                val route = state.route
                drawCrop(route?.let { r -> cropCenterFor(r.finish.minOf { it.y }, r.matY) } ?: 0.5f)
                state.people.forEach { drawBody(it) }
                if (route != null && !state.filming) drawRoute(route.start.first(), route.finish.first(), route.matY)
            }
        }
        val still = frozen
        if (still != null) {
            MarkHolds(still, onCancel = { frozen = null }) { route -> controller.setRoute(route, still); frozen = null }
        } else {
            Live(state, zoom, onBack, onZoom = { zoom = it; controller.setZoom(it) },
                onMark = {
                    view?.let { v ->
                        val copy = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
                        PixelCopy.request(v, copy, { if (it == PixelCopy.SUCCESS) frozen = copy }, Handler(Looper.getMainLooper()))
                    }
                },
                onByHand = { if (state.byHand) controller.stopByHand() else controller.startByHand() },
            )
        }
    }
}

@Composable
private fun Live(
    state: RecordState, zoom: Float, onBack: () -> Unit, onZoom: (Float) -> Unit, onMark: () -> Unit, onByHand: () -> Unit,
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var note by remember { mutableStateOf<Result?>(null) }
    LaunchedEffect(state.filming) { while (state.filming) { now = System.currentTimeMillis(); delay(250) } }
    LaunchedEffect(state.savedCount) {
        if (state.savedCount > 0) { note = state.lastSaved; delay(5000); note = null }
    }
    val (title, detail) = when {
        state.error != null -> "Camera problem" to state.error
        state.filming -> "Filming ${seconds(now - state.filmingSinceMs)}" to null
        note == Result.SEND -> "Send saved" to "Ready for the next climb."
        note != null -> "Attempt saved" to "Ready for the next try."
        state.route == null -> "Fit the whole route" to "Prop the phone up so the route is in the bright area. That's what a 4:5 post shows."
        !state.wallFound -> "Can't find the route" to "Point the phone at the same wall, or mark the holds again."
        else -> "Ready" to "Hold the start and climb. If you move the phone, the marks follow the wall."
    }
    // Text on top and buttons at the bottom, both outside the 4:5 area, so the start hold and the mat stay visible.
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).background(Wall.copy(.8f), RoundedCornerShape(24.dp))) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onBack) { Icon(Icons.Filled.Close, "Stop and go back") }
                if (state.filming) Box(Modifier.padding(end = 10.dp).size(14.dp).background(Rec, CircleShape))
                Text(
                    title, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, maxLines = 1,
                    color = if (state.filming) Rec else if (note == Result.SEND) Tape else Chalk, style = MaterialTheme.typography.headlineSmall,
                )
                if (!state.filming && state.widest < 0.95f) TextButton({ onZoom(if (zoom < 1f) 1f else state.widest) }) {
                    Text(if (zoom < 1f) "Wide" else "1×", color = Chalk)
                }
            }
            if (detail != null) Text(detail, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), color = Dust, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.weight(1f))
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp)) {
            if (state.byHand) MainButton("Stop filming", Modifier.weight(1f), onClick = onByHand)
            else if (!state.filming) {
                if (state.route == null) MainButton("Mark holds", Modifier.weight(1f), onClick = onMark) else QuietButton("New route", Modifier.weight(1f), onClick = onMark)
                QuietButton("Film by hand", Modifier.weight(1f), onClick = onByHand)
            }
        }
    }
}

/** On a still picture: tap the start, tap the finish, put the line on the edge of the mat. */
@Composable
private fun MarkHolds(picture: Bitmap, onCancel: () -> Unit, onDone: (Route) -> Unit) {
    var start by remember { mutableStateOf<Pt?>(null) }
    var finish by remember { mutableStateOf<Pt?>(null) }
    var mat by remember { mutableFloatStateOf(0.8f) }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(9f / 16f).align(Alignment.Center)
                .pointerInput(Unit) {
                    detectTapGestures {
                        val p = Pt(it.x / size.width, it.y / size.height)
                        if (start == null) { start = p; mat = (p.y + 0.2f).coerceIn(0.6f, 0.95f) } else if (finish == null) finish = p
                    }
                }
                .pointerInput(Unit) {
                    var grabbed = 0 // 1 start, 2 finish, 3 mat line
                    detectDragGestures(onDragStart = { at ->
                        fun near(p: Pt?) = p != null && abs(p.x * size.width - at.x) < 40.dp.toPx() && abs(p.y * size.height - at.y) < 40.dp.toPx()
                        grabbed = if (near(finish)) 2 else if (near(start)) 1 else if (finish != null) 3 else 0
                    }) { _, d ->
                        fun Pt.by() = Pt((x + d.x / size.width).coerceIn(0f, 1f), (y + d.y / size.height).coerceIn(0f, 1f))
                        when (grabbed) {
                            1 -> start = start?.by()
                            2 -> finish = finish?.by()
                            3 -> mat = (mat + d.y / size.height).coerceIn(0.3f, 0.99f)
                        }
                    }
                },
        ) {
            Image(picture.asImageBitmap(), "The wall. Tap the holds.", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            Canvas(Modifier.fillMaxSize()) {
                drawCrop(finish?.let { cropCenterFor(it.y, mat) } ?: 0.5f)
                drawRoute(start, finish, if (finish != null) mat else null)
            }
        }
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Column(Modifier.fillMaxWidth().padding(12.dp).background(Wall.copy(.88f), RoundedCornerShape(24.dp)).padding(16.dp)) {
                val fits = finish?.let { fitsCrop(it.y, mat) } ?: true
                Text(
                    when { start == null -> "Tap the start hold"; finish == null -> "Tap the finish hold"; else -> "Drag the line to the edge of the mat" },
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    when {
                        start == null -> "The one you hold with both hands before you leave the mat."
                        finish == null -> "The climb counts as a send when both hands stay on it."
                        !fits -> "The route is too tall for a 4:5 post. Move the phone back or use the wide lens."
                        else -> "Put it where the wall meets the mat, below the start."
                    },
                    color = if (fits) Dust else MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth().padding(12.dp).heightIn(min = 56.dp), Arrangement.spacedBy(10.dp)) {
                QuietButton(if (start == null) "Cancel" else "Start over", Modifier.weight(1f)) { if (start == null) onCancel() else { start = null; finish = null } }
                val s = start
                val f = finish
                if (s != null && f != null) MainButton("Done", Modifier.weight(1f)) { onDone(Route(listOf(s), listOf(f), mat)) }
            }
        }
    }
}

private fun DrawScope.drawCrop(center: Float) {
    val top = (center - CROP_HEIGHT / 2) * size.height
    val bottom = (center + CROP_HEIGHT / 2) * size.height
    drawRect(Color.Black.copy(.45f), size = Size(size.width, top))
    drawRect(Color.Black.copy(.45f), Offset(0f, bottom), Size(size.width, size.height - bottom))
}

private fun DrawScope.drawRoute(start: Pt?, finish: Pt?, mat: Float?) {
    fun ring(p: Pt, color: Color) {
        val c = Offset(p.x * size.width, p.y * size.height)
        drawCircle(Color.Black.copy(.5f), 26.dp.toPx(), c, style = Stroke(7.dp.toPx()))
        drawCircle(color, 26.dp.toPx(), c, style = Stroke(4.dp.toPx()))
    }
    start?.let { ring(it, Chalk) }
    finish?.let { ring(it, Tape) }
    mat?.let {
        val y = it * size.height
        val dash = PathEffect.dashPathEffect(floatArrayOf(14.dp.toPx(), 9.dp.toPx()))
        drawLine(Color.Black.copy(.5f), Offset(0f, y + 1.dp.toPx()), Offset(size.width, y + 1.dp.toPx()), 5.dp.toPx(), pathEffect = dash)
        drawLine(Chalk, Offset(0f, y), Offset(size.width, y), 3.dp.toPx(), pathEffect = dash)
    }
}

private val bones = listOf(11 to 12, 11 to 13, 13 to 15, 12 to 14, 14 to 16, 11 to 23, 12 to 24, 23 to 24, 23 to 25, 25 to 27, 24 to 26, 26 to 28)

private fun DrawScope.drawBody(p: Person) = bones.forEach { (a, b) ->
    fun at(i: Int) = Offset(p.points[i].x * size.width, p.points[i].y * size.height)
    drawLine(Chalk.copy(.55f), at(a), at(b), 2.5.dp.toPx(), StrokeCap.Round)
}
