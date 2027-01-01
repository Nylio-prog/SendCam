package com.nylio.sendcam.ui

import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.R
import com.nylio.sendcam.data.Clip
import com.nylio.sendcam.data.Kind
import com.nylio.sendcam.data.Session
import com.nylio.sendcam.data.loadThumb
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

@Composable
fun rememberVideoPicker(onPicked: (List<Uri>) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) {
        if (it.isNotEmpty()) onPicked(it)
    }
    return { launcher.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly)) }
}

@Composable
fun HomeScreen(
    sessions: List<Session>?, onOpen: (Long) -> Unit, onNew: () -> Unit, onContinue: (Long) -> Unit, onImport: (List<Uri>) -> Unit, onSettings: () -> Unit,
) {
    val pick = rememberVideoPicker(onImport)
    Column(Modifier.fillMaxSize().background(Wall).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sessions), Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
            TextButton(onClick = pick) { Text(stringResource(R.string.import_videos), color = Dust) }
            IconButton(onSettings) { Icon(Icons.Filled.Settings, stringResource(R.string.settings), tint = Dust) }
        }
        Box(Modifier.weight(1f)) {
            when {
                sessions == null -> Unit
                sessions.isEmpty() -> Column(Modifier.align(Alignment.Center).padding(32.dp)) {
                    Image(painterResource(R.drawable.ic_logo), null, Modifier.size(112.dp).clip(RoundedCornerShape(30.dp)).background(Tape).scale(1.5f)) // icons have a wide margin
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.no_sessions), style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.no_sessions_text),
                        color = Dust, style = MaterialTheme.typography.bodyLarge,
                    )
                }
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    sessions.groupBy { YearMonth.from(it.date) }.forEach { (month, list) ->
                        item(key = "$month") {
                            Text(
                                title(textLocale(), month.format(dateFormat(textLocale(), "yMMMM", "MMMM yyyy"))), Modifier.padding(start = 20.dp, top = 24.dp, bottom = 4.dp),
                                color = Dust, style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        items(list, key = { it.id }) { SessionRow(it) { onOpen(it.id) } }
                    }
                }
            }
        }
        val current = sessions?.firstOrNull()?.takeIf { it.date == LocalDate.now() }
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (current != null) {
                QuietButton(stringResource(R.string.new_session), onClick = onNew)
                MainButton(stringResource(R.string.continue_today), Modifier.weight(1f)) { onContinue(current.id) }
            } else {
                MainButton(stringResource(R.string.new_session), Modifier.weight(1f), onClick = onNew)
            }
        }
    }
}

@Composable
private fun SessionRow(session: Session, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.open_session), onClick = onClick).padding(start = 20.dp, top = 14.dp, bottom = 14.dp),
    ) {
        Column(Modifier.width(74.dp)) {
            Text("${session.date.dayOfMonth}", style = MaterialTheme.typography.displayLarge)
            Text(session.date.format(DateTimeFormatter.ofPattern("EEE", textLocale())), color = Dust, style = MaterialTheme.typography.titleMedium)
        }
        Column(Modifier.weight(1f)) {
            val strip = (session.sends + session.good + session.attempts).take(5)
            if (strip.isEmpty()) {
                Box(Modifier.height(116.dp), Alignment.CenterStart) { Text(if (session.isEmpty) stringResource(R.string.nothing_filmed) else stringResource(R.string.videos_deleted), color = Dust) }
            } else {
                Row(Modifier.height(116.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    strip.forEach { Thumb(it, Modifier.width(65.dp).height(116.dp), dim = it.kind == Kind.ATTEMPT) }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pluralStringResource(R.plurals.n_sends, session.sends.size, session.sends.size), color = if (session.sends.isEmpty()) Dust else Tape,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (session.tries > 0) {
                    Spacer(Modifier.width(16.dp))
                    val attempts = pluralStringResource(R.plurals.n_attempts, session.tries, session.tries)
                    ChalkTally(session.tries, Modifier.semantics { contentDescription = attempts }, max = 20)
                    Text("${session.tries}", color = Dust, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
fun Thumb(clip: Clip, modifier: Modifier = Modifier, dim: Boolean = false, corner: Int = 8) {
    val shown = remember(clip.id) { Animatable(0f) }
    val picture by produceState<android.graphics.Bitmap?>(null, clip.id) {
        val asked = SystemClock.uptimeMillis()
        value = loadThumb(clip)
        if (SystemClock.uptimeMillis() - asked > 50) shown.animateTo(1f, tween(220)) else shown.snapTo(1f) // fades in, unless it was there already
    }
    Box(modifier.clip(RoundedCornerShape(corner.dp)).background(Panel)) {
        picture?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = if (dim) .55f * shown.value else shown.value)
        }
    }
}
