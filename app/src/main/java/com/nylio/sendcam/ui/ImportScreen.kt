package com.nylio.sendcam.ui

import android.net.Uri
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.R
import com.nylio.sendcam.data.Kind
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.Session
import com.nylio.sendcam.data.VideoInfo
import com.nylio.sendcam.data.dateOf
import com.nylio.sendcam.data.importVideo
import com.nylio.sendcam.data.moveDays
import com.nylio.sendcam.data.readVideo
import com.nylio.sendcam.data.sessionFor
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** takenAt: when it was filmed, corrected by the user or not. session: null for a new session on that day. */
private data class Entry(val video: VideoInfo, val takenAt: Long, val session: Long?, val kind: Kind)

/** The videos that go into the same session. */
private data class Group(val session: Long?, val day: LocalDate)

@Composable
fun ImportScreen(uris: List<Uri>, sessions: List<Session>, library: Library, onDone: (Long?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val entries = remember { mutableStateListOf<Entry>() }
    var reading by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf<Int?>(null) } // the video that is copied
    var part by remember { mutableFloatStateOf(0f) } // how much of it, or of all dates
    var problem by remember { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf<Int?>(null) } // the video for which a session is chosen
    var dating by remember { mutableStateOf<List<Int>?>(null) } // the videos for which a day is chosen

    fun groupOf(e: Entry) = Group(e.session, sessions.find { it.id == e.session }?.date ?: dateOf(e.takenAt))

    /** Into the session of that day, or a new one if there is none. */
    fun setDay(videos: List<Int>, day: LocalDate) {
        val from = groupOf(entries[videos.first()]).day
        val session = sessions.find { it.date == day }?.id
        videos.forEach { entries[it] = entries[it].copy(takenAt = moveDays(entries[it].takenAt, from, day), session = session) }
    }
    LaunchedEffect(Unit) {
        val videos = uris.mapIndexedNotNull { i, uri -> readVideo(context, uri).also { part = (i + 1f) / uris.size } }.sortedBy { it.takenAt }
        entries += videos.map { Entry(it, it.takenAt, sessionFor(it.takenAt, sessions)?.id, Kind.ATTEMPT) }
        val unreadable = uris.size - videos.size
        if (unreadable > 0) problem = context.resources.getQuantityString(R.plurals.unreadable, unreadable, unreadable)
        reading = false
    }

    fun run() = scope.launch {
        val created = mutableMapOf<LocalDate, Long>() // videos of the same day share a new session
        var last: Long? = null
        val failed = mutableListOf<Entry>()
        entries.toList().forEachIndexed { i, e ->
            part = 0f
            working = i
            val id = e.session ?: created.getOrPut(dateOf(e.takenAt)) { library.newSession(e.takenAt) }
            try {
                importVideo(context, e.video.copy(takenAt = e.takenAt), id, e.kind) { part = it }
                last = id
            } catch (x: Exception) {
                Log.e("Import", "copy", x)
                failed += e.copy(session = id)
            }
        }
        working = null
        if (failed.isEmpty()) return@launch onDone(last)
        entries.clear() // only the failed ones stay, so trying again doesn't copy the others twice
        entries += failed
        problem = context.resources.getQuantityString(R.plurals.not_imported, failed.size, failed.size)
    }

    Column(Modifier.fillMaxSize().background(Wall).statusBarsPadding()) {
        IconButton({ onDone(null) }, Modifier.padding(4.dp)) { Icon(Icons.Filled.Close, stringResource(R.string.cancel_import)) }
        Text(pluralStringResource(R.plurals.import_n, uris.size, uris.size), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.headlineLarge)
        Text(stringResource(R.string.sorted_by_day), Modifier.padding(horizontal = 20.dp, vertical = 6.dp), color = Dust)
        problem?.let { Text(it, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), color = MaterialTheme.colorScheme.error) }
        if (reading || working != null) Box(Modifier.weight(1f).padding(horizontal = 20.dp), Alignment.Center) {
            // Most dates are read at once, and then nothing should flash up
            var late by remember { mutableStateOf(!reading) }
            LaunchedEffect(Unit) { delay(400); late = true }
            if (late) Climbing(working ?: 0) { i -> if (i < (working ?: 0)) 1f else part }
        } else LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val groups = entries.indices.groupBy { groupOf(entries[it]) }.toSortedMap(compareBy({ it.day }, { it.session ?: Long.MAX_VALUE }))
            groups.forEach { (group, videos) ->
                item(key = "$group") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(dayName(group.day), style = MaterialTheme.typography.headlineSmall)
                            Text(stringResource(if (group.session == null) R.string.new_session else R.string.added_to_session) + " · " + pluralStringResource(R.plurals.n_videos, videos.size, videos.size), color = Dust)
                        }
                        TextButton({ dating = videos }, enabled = working == null) { Text(stringResource(R.string.change_day)) }
                    }
                }
                items(videos, key = { "${entries[it].video.uri} $it" }) { i -> VideoRow(entries[i], working == null, { choosing = i }) { entries[i] = entries[i].copy(kind = it) } }
            }
        }
        MainButton(
            working?.let { stringResource(R.string.importing, it + 1, entries.size) } ?: if (reading) stringResource(R.string.reading_dates) else stringResource(R.string.import_button),
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
            enabled = !reading && working == null && entries.isNotEmpty(),
        ) { problem = null; run() }
    }
    choosing?.let { i ->
        val filmed = entries[i].video.takenAt
        SessionPicker(
            sessions, { choosing = null },
            listOf(
                stringResource(R.string.another_day) to { choosing = null; dating = listOf(i) },
                (stringResource(R.string.new_session) + " · " + dayName(dateOf(filmed))) to { entries[i] = entries[i].copy(takenAt = filmed, session = null); choosing = null },
            ),
        ) { id ->
            val from = groupOf(entries[i]).day
            entries[i] = entries[i].copy(takenAt = moveDays(entries[i].takenAt, from, sessions.first { it.id == id }.date), session = id)
            choosing = null
        }
    }
    dating?.let { videos ->
        DayPicker(groupOf(entries[videos.first()]).day, { dating = null }) { setDay(videos, it); dating = null }
    }
}

@Composable
private fun VideoRow(e: Entry, enabled: Boolean, onMove: () -> Unit, onKind: (Kind) -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    Box(Modifier.width(72.dp).height(128.dp).clip(RoundedCornerShape(8.dp)).background(Panel)) {
        e.video.thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
    Column(Modifier.weight(1f)) {
        Text(
            if (e.video.dateKnown) stringResource(
                R.string.filmed_on, Instant.ofEpochMilli(e.video.takenAt).atZone(ZoneId.systemDefault()).format(dateFormat(textLocale(), "yMMMdHm", "d MMM yyyy, HH:mm")),
            ) else stringResource(R.string.no_date),
            color = Dust, style = MaterialTheme.typography.bodyMedium,
        )
        KindSwitch(e.kind, Modifier.fillMaxWidth().padding(vertical = 4.dp)) { if (enabled) onKind(it) }
        TextButton(onMove, enabled = enabled, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.move_to_session), color = Chalk) }
    }
}

@Composable
fun SessionPicker(sessions: List<Session>, onClose: () -> Unit, others: List<Pair<String, () -> Unit>> = emptyList(), onPick: (Long) -> Unit) = AlertDialog(
    onClose, title = { Text(stringResource(R.string.choose_session)) },
    text = {
        LazyColumn {
            items(others) { (label, action) -> Text(label, Modifier.fillMaxWidth().clickable(onClick = action).padding(vertical = 14.dp), color = Chalk) }
            if (sessions.isEmpty() && others.isEmpty()) item { Text(stringResource(R.string.no_other_session)) }
            items(sessions) {
                Text(
                    dayName(it.date) + " · " + pluralStringResource(R.plurals.n_clips, it.clips.size, it.clips.size),
                    Modifier.fillMaxWidth().clickable { onPick(it.id) }.padding(vertical = 14.dp), color = Chalk,
                )
            }
        }
    },
    confirmButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
)
