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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.Session
import com.nylio.sendcam.data.VideoInfo
import com.nylio.sendcam.data.dateOf
import com.nylio.sendcam.data.importVideo
import com.nylio.sendcam.data.readVideo
import com.nylio.sendcam.data.sessionFor
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val dateTime = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH)

/** session: the chosen one, or null for a new session on the day of the video. */
private data class Entry(val video: VideoInfo, val session: Long?, val isSend: Boolean)

@Composable
fun ImportScreen(uris: List<Uri>, sessions: List<Session>, library: Library, onDone: (Long?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val entries = remember { mutableStateListOf<Entry>() }
    var reading by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        val videos = uris.mapNotNull { readVideo(context, it) }.sortedBy { it.takenAt }
        entries += videos.map { Entry(it, sessionFor(it.takenAt, sessions)?.id, false) }
        val unreadable = uris.size - videos.size
        if (unreadable > 0) problem = "${count(unreadable, "video")} could not be read."
        reading = false
    }

    fun run() = scope.launch {
        val created = mutableMapOf<java.time.LocalDate, Long>() // videos of the same day share a new session
        var last: Long? = null
        val failed = mutableListOf<Entry>()
        entries.toList().forEachIndexed { i, e ->
            working = "Importing ${i + 1} of ${entries.size}"
            try {
                val id = e.session ?: created.getOrPut(dateOf(e.video.takenAt)) { library.newSession(e.video.takenAt) }
                importVideo(context, e.video, id, e.isSend)
                last = id
            } catch (x: Exception) {
                Log.e("Import", "copy", x)
                failed += e
            }
        }
        working = null
        if (failed.isEmpty()) return@launch onDone(last)
        entries.clear() // only the failed ones stay, so trying again doesn't copy the others twice
        entries += failed
        problem = "${count(failed.size, "video")} could not be copied. Check that your phone has free space."
    }

    Column(Modifier.fillMaxSize().background(Wall).statusBarsPadding()) {
        IconButton({ onDone(null) }, Modifier.padding(4.dp)) { Icon(Icons.Filled.Close, "Cancel import") }
        Text("Import ${count(uris.size, "video")}", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.headlineLarge)
        Text("Sorted into sessions by the date they were filmed.", Modifier.padding(horizontal = 20.dp, vertical = 6.dp), color = Dust)
        problem?.let { Text(it, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            itemsIndexed(entries) { i, e ->
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.width(72.dp).height(128.dp).clip(RoundedCornerShape(8.dp)).background(Panel)) {
                        e.video.thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (e.video.dateKnown) Instant.ofEpochMilli(e.video.takenAt).atZone(ZoneId.systemDefault()).format(dateTime) else "No date in this video",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        val target = sessions.find { it.id == e.session }
                        Text(
                            if (target != null) "Into ${target.date.format(longDate)}" else "Into a new session, ${dateOf(e.video.takenAt).format(longDate)}",
                            color = Dust,
                        )
                        TextButton({ choosing = i }, contentPadding = PaddingValues(0.dp)) { Text("Change session", color = Chalk) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(e.isSend, { entries[i] = e.copy(isSend = true) }, { Text("Send") })
                            FilterChip(!e.isSend, { entries[i] = e.copy(isSend = false) }, { Text("Attempt") })
                        }
                    }
                }
            }
        }
        MainButton(
            working ?: if (reading) "Reading dates" else "Import",
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
            enabled = !reading && working == null && entries.isNotEmpty(),
        ) { problem = null; run() }
    }
    choosing?.let { i ->
        SessionPicker(sessions, { choosing = null }, "New session on the day it was filmed", { entries[i] = entries[i].copy(session = null); choosing = null }) {
            entries[i] = entries[i].copy(session = it); choosing = null
        }
    }
}

@Composable
fun SessionPicker(sessions: List<Session>, onClose: () -> Unit, newLabel: String? = null, onNew: () -> Unit = {}, onPick: (Long) -> Unit) = AlertDialog(
    onClose, title = { Text("Choose a session") },
    text = {
        LazyColumn {
            if (newLabel != null) item { Text(newLabel, Modifier.fillMaxWidth().clickable(onClick = onNew).padding(vertical = 14.dp), color = Chalk) }
            if (sessions.isEmpty() && newLabel == null) item { Text("There is no other session yet.") }
            items(sessions) {
                Text(
                    "${it.date.format(longDate)}, ${count(it.clips.size, "clip")}",
                    Modifier.fillMaxWidth().clickable { onPick(it.id) }.padding(vertical = 14.dp), color = Chalk,
                )
            }
        }
    },
    confirmButton = { TextButton(onClose) { Text("Cancel") } },
)
