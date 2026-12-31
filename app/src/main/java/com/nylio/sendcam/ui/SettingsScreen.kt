package com.nylio.sendcam.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.camera.Quality
import com.nylio.sendcam.camera.Rewind
import com.nylio.sendcam.camera.canFilm
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.NO_COPY
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(library: Library, uhd: suspend (Context) -> Boolean = { withContext(Dispatchers.IO) { canFilm(it, Quality.Uhd) } }, onBack: () -> Unit) {
    val context = LocalContext.current
    val has4k by produceState<Boolean?>(null) { value = uhd(context) }
    val quality by library.quality.collectAsState()
    var choosingQuality by rememberSaveable { mutableStateOf(false) }
    val deletes by library.deletesAttempts.collectAsState()
    val sessions by library.sessions.collectAsState()
    val old = sessions.orEmpty().sumOf { s -> s.attempts.count { it.timeLeft() <= 0 } }
    val albums by library.albums.collectAsState()
    var choosing by rememberSaveable { mutableStateOf<Copies?>(null) }
    val minutes by library.rewindMinutes.collectAsState()
    var choosingMinutes by rememberSaveable { mutableStateOf(false) }
    val waiting = sessions.orEmpty().sumOf { s -> s.clips.count { it.copyPending != NO_COPY } }
    var confirm by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(Wall).statusBarsPadding().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        IconButton(onBack, Modifier.padding(4.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Text("Settings", Modifier.padding(start = 20.dp, bottom = 12.dp), style = MaterialTheme.typography.headlineLarge)
        Row(
            Modifier.fillMaxWidth()
                .toggleable(deletes, role = Role.Switch) { on -> if (on && old > 0) confirm = true else library.setDeletesAttempts(on) }
                .padding(horizontal = 20.dp, vertical = 14.dp),
            Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Text("Delete attempts after 24 hours", style = MaterialTheme.typography.titleMedium)
                Text("Saves space. Each session still shows how many attempts you made, and sends are never deleted.", color = Dust)
            }
            Switch(
                deletes, null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Wall, checkedTrackColor = Chalk,
                    uncheckedThumbColor = Dust, uncheckedTrackColor = Panel, uncheckedBorderColor = Seam,
                ),
            )
        }
        Text(
            if (albums.attempts == null) "Attempts are only stored inside SendCam, so a deleted one can't be recovered."
            else "Copies of attempts in your gallery are not deleted, so they still take up space.",
            Modifier.padding(horizontal = 20.dp), color = Dust,
        )
        Column(
            Modifier.fillMaxWidth().padding(top = 14.dp).clickable(onClickLabel = "Choose") { choosingQuality = true }.padding(horizontal = 20.dp, vertical = 14.dp),
            Arrangement.spacedBy(4.dp),
        ) {
            Text("Video quality", style = MaterialTheme.typography.titleMedium)
            Text(quality.title, color = Dust)
        }
        Column(
            Modifier.fillMaxWidth().clickable(onClickLabel = "Choose") { choosingMinutes = true }.padding(horizontal = 20.dp, vertical = 14.dp),
            Arrangement.spacedBy(4.dp),
        ) {
            Text("Missed climbs", style = MaterialTheme.typography.titleMedium)
            Text("The camera keeps the ${lastMinutes(minutes)}, in case it misses a climb. Uses ${minutes * quality.mbPerMinute} MB while it is on.", color = Dust)
        }
        Text("Gallery albums", Modifier.padding(start = 20.dp, top = 36.dp, bottom = 4.dp), style = MaterialTheme.typography.headlineSmall)
        Text(
            "New climbs are also copied to your gallery, where Google Photos or Drive can back them up. Choose an album for each kind, or turn copying off.",
            Modifier.padding(horizontal = 20.dp), color = Dust,
        )
        Copies.entries.forEach { kind ->
            Column(
                Modifier.fillMaxWidth().clickable(onClickLabel = "Choose album") { choosing = kind }.padding(horizontal = 20.dp, vertical = 14.dp),
                Arrangement.spacedBy(4.dp),
            ) {
                Text(kind.title, style = MaterialTheme.typography.titleMedium)
                Text(kind.album(albums)?.let(::albumName) ?: "Not copied", color = Dust)
            }
        }
        if (albums.sends != null || albums.attempts != null) Text(
            "Copies are made when you stop filming, trimmed and in full 9:16. Each copy takes up extra space." +
                if (waiting > 0) " ${count(waiting, "clip")} waiting." else "",
            Modifier.padding(horizontal = 20.dp), color = Dust,
        )
    }
    if (choosingQuality) AlertDialog(
        { choosingQuality = false },
        title = { Text("Video quality") },
        text = {
            Column {
                Quality.entries.filter { it == Quality.FullHd || has4k == true || it == quality }.forEach {
                    Choice("${it.title}, about ${it.bitRate / 1_000_000 * 60 / 8 / 10 * 10} MB a minute", it == quality) { library.setQuality(it); choosingQuality = false }
                }
                Text(
                    if (has4k == false) "This phone can't film in 4K with SendCam."
                    else "4K takes three times the space and more battery. Instagram shows posts in Full HD either way.",
                    Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton({ choosingQuality = false }) { Text("Cancel", color = Chalk) } },
    )
    if (choosingMinutes) AlertDialog(
        { choosingMinutes = false },
        title = { Text("Missed climbs") },
        text = {
            Column {
                Text("How much can be saved with \"Missed a climb?\"", Modifier.padding(bottom = 8.dp))
                Rewind.MINUTES.forEach { n ->
                    Choice("${count(n, "minute")}, ${n * quality.mbPerMinute} MB", n == minutes) { library.setRewindMinutes(n); choosingMinutes = false }
                }
            }
        },
        confirmButton = { TextButton({ choosingMinutes = false }) { Text("Cancel", color = Chalk) } },
    )
    choosing?.let { kind -> AlbumDialog(kind, kind.album(albums), { choosing = null }) { library.setAlbums(kind.with(albums, it)); choosing = null } }
    if (confirm) AlertDialog(
        { confirm = false },
        title = { Text("Delete ${count(old, "attempt")} now?") },
        text = { Text("${if (old == 1) "It is" else "They are"} older than 24 hours. If one was a send, move it to your sends first.") },
        confirmButton = { TextButton({ confirm = false; library.setDeletesAttempts(true) }) { Text("Delete") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Keep", color = Chalk) } },
    )
}
