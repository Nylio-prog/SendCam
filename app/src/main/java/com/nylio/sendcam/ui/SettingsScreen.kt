package com.nylio.sendcam.ui

import android.content.Context
import android.app.Activity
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.R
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
    val activity = context as? Activity
    val language = remember { chosenLanguage(context) }
    var choosingLanguage by rememberSaveable { mutableStateOf(false) }
    val waiting = sessions.orEmpty().sumOf { s -> s.clips.count { it.copyPending != NO_COPY } }
    var confirm by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(Wall).statusBarsPadding().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        IconButton(onBack, Modifier.padding(4.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
        Text(stringResource(R.string.settings), Modifier.padding(start = 20.dp, bottom = 12.dp), style = MaterialTheme.typography.headlineLarge)
        SwitchRow(
            stringResource(R.string.delete_after_24), stringResource(if (albums.attempts == null) R.string.only_inside else R.string.copies_not_deleted), deletes,
        ) { on -> if (on && old > 0) confirm = true else library.setDeletesAttempts(on) }
        Column(
            Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.choose)) { choosingQuality = true }.padding(horizontal = 20.dp, vertical = 14.dp),
            Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.video_quality), style = MaterialTheme.typography.titleMedium)
            Text(quality.title, color = Dust)
        }
        Column(
            Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.choose)) { choosingMinutes = true }.padding(horizontal = 20.dp, vertical = 14.dp),
            Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.missed_climbs), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.missed_climbs_text, minutes, minutes * quality.mbPerMinute), color = Dust)
        }
        val sounds by library.sounds.collectAsState()
        SwitchRow(stringResource(R.string.sounds), stringResource(R.string.sounds_text), sounds, library::setSounds)
        val phoneMic by library.phoneMic.collectAsState()
        SwitchRow(stringResource(R.string.phone_mic), stringResource(R.string.phone_mic_text), phoneMic, library::setPhoneMic)
        val dims by library.dims.collectAsState()
        SwitchRow(stringResource(R.string.dim_screen), stringResource(R.string.dim_screen_text), dims, library::setDims)
        Text(stringResource(R.string.gallery_albums), Modifier.padding(start = 20.dp, top = 36.dp, bottom = 4.dp), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.gallery_text),
            Modifier.padding(horizontal = 20.dp), color = Dust,
        )
        Copies.entries.forEach { kind ->
            Column(
                Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.choose_album)) { choosing = kind }.padding(horizontal = 20.dp, vertical = 14.dp),
                Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(kind.title), style = MaterialTheme.typography.titleMedium)
                Text(kind.album(albums)?.let(::albumName) ?: stringResource(R.string.not_copied), color = Dust)
            }
        }
        if (waiting > 0 && (albums.sends != null || albums.good != null || albums.attempts != null)) Text(
            pluralStringResource(R.plurals.clips_waiting, waiting, waiting), Modifier.padding(horizontal = 20.dp), color = Dust,
        )
        Column(
            Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 24.dp).clickable(onClickLabel = stringResource(R.string.choose)) { choosingLanguage = true }
                .padding(horizontal = 20.dp, vertical = 14.dp),
            Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.language), style = MaterialTheme.typography.titleMedium)
            Text(LANGUAGES.find { it.first == language }?.second ?: stringResource(R.string.phone_language), color = Dust)
        }
    }
    if (choosingLanguage) AlertDialog(
        { choosingLanguage = false },
        title = { Text(stringResource(R.string.language)) },
        text = {
            LazyColumn {
                item { Choice(stringResource(R.string.phone_language), language == null) { choosingLanguage = false; activity?.let { chooseLanguage(it, null) } } }
                items(LANGUAGES) { (tag, name) -> Choice(name, tag == language) { choosingLanguage = false; activity?.let { chooseLanguage(it, tag) } } }
            }
        },
        confirmButton = { TextButton({ choosingLanguage = false }) { Text(stringResource(R.string.cancel), color = Chalk) } },
    )
    if (choosingQuality) AlertDialog(
        { choosingQuality = false },
        title = { Text(stringResource(R.string.video_quality)) },
        text = {
            Column {
                Quality.entries.filter { it == Quality.FullHd || has4k == true || it == quality }.forEach {
                    Choice(stringResource(R.string.quality_line, it.title, it.bitRate / 1_000_000 * 60 / 8 / 10 * 10), it == quality) { library.setQuality(it); choosingQuality = false }
                }
                Text(
                    stringResource(if (has4k == false) R.string.no_4k else R.string.about_4k),
                    Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton({ choosingQuality = false }) { Text(stringResource(R.string.cancel), color = Chalk) } },
    )
    if (choosingMinutes) AlertDialog(
        { choosingMinutes = false },
        title = { Text(stringResource(R.string.missed_climbs)) },
        text = {
            Column {
                Text(stringResource(R.string.missed_climbs_choose), Modifier.padding(bottom = 8.dp))
                Rewind.MINUTES.forEach { n ->
                    Choice(stringResource(R.string.minutes_line, n, n * quality.mbPerMinute), n == minutes) { library.setRewindMinutes(n); choosingMinutes = false }
                }
            }
        },
        confirmButton = { TextButton({ choosingMinutes = false }) { Text(stringResource(R.string.cancel), color = Chalk) } },
    )
    choosing?.let { kind -> AlbumDialog(kind, kind.album(albums), { choosing = null }) { library.setAlbums(kind.with(albums, it)); choosing = null } }
    if (confirm) AlertDialog(
        { confirm = false },
        title = { Text(pluralStringResource(R.plurals.delete_attempts_title, old, old)) },
        text = { Text(stringResource(R.string.delete_attempts_text)) },
        confirmButton = { TextButton({ confirm = false; library.setDeletesAttempts(true) }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.keep), color = Chalk) } },
    )
}

@Composable
private fun SwitchRow(title: String, text: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 20.dp, vertical = 14.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text, color = Dust)
    }
    Switch(
        on, null,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Wall, checkedTrackColor = Chalk,
            uncheckedThumbColor = Dust, uncheckedTrackColor = Panel, uncheckedBorderColor = Seam,
        ),
    )
}
