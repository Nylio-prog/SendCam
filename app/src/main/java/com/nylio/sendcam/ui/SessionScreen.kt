package com.nylio.sendcam.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.data.Clip
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.Session
import kotlinx.coroutines.launch

fun seconds(ms: Long) = "%d:%02d".format((ms + 500) / 60_000, (ms + 500) / 1000 % 60)

fun hoursLeft(ms: Long) = if (ms < HOUR) "Under 1 h left" else "${ms / HOUR} h left"

private const val HOUR = 3_600_000L

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SessionScreen(
    session: Session, library: Library, onBack: () -> Unit, onRecord: () -> Unit, onClip: (Long) -> Unit, onImport: (List<Uri>) -> Unit,
) {
    val deletes by library.deletesAttempts.collectAsState()
    val pager = rememberPagerState(if (session.sends.isEmpty() && session.attemptCount > 0) 1 else 0) { 2 }
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf(emptySet<Long>()) }
    var menu by remember { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf<String?>(null) }
    var changingDay by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf<List<Clip>?>(null) }
    val pick = rememberVideoPicker(onImport)
    val pickedClips = session.clips.filter { it.id in picked }
    val onSends = pager.currentPage == 0
    BackHandler(picked.isNotEmpty()) { picked = emptySet() }

    Column(Modifier.fillMaxSize().background(Wall).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (picked.isEmpty()) {
                IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Spacer(Modifier.weight(1f))
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Import videos") }, { menu = false; pick() })
                        DropdownMenuItem({ Text("Delete session") }, { menu = false; confirm = "session" })
                    }
                }
            } else {
                IconButton({ picked = emptySet() }) { Icon(Icons.Filled.Close, "Clear selection") }
                Text("${picked.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton({ library.setSend(picked, !onSends); picked = emptySet() }) {
                    Text(if (onSends) "Move to attempts" else "Move to sends")
                }
                TextButton({ confirm = "clips" }) { Text("Delete", color = Dust) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(dayName(session.date), Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
            IconButton({ changingDay = true }) { Icon(Icons.Filled.Edit, "Change day", tint = Dust) }
        }
        Spacer(Modifier.height(12.dp))
        TabRow(
            pager.currentPage, containerColor = Wall, contentColor = Chalk,
            indicator = { TabRowDefaults.SecondaryIndicator(Modifier.tabIndicatorOffset(it[pager.currentPage]), 3.dp, if (onSends) Tape else Chalk) },
        ) {
            listOf("Sends" to session.sends.size, "Attempts" to session.attemptCount).forEachIndexed { i, (name, n) ->
                Tab(pager.currentPage == i, { picked = emptySet(); scope.launch { pager.animateScrollToPage(i) } }, unselectedContentColor = Dust) {
                    Text("$name  $n", Modifier.padding(vertical = 14.dp), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        HorizontalPager(pager, Modifier.weight(1f), userScrollEnabled = picked.isEmpty(), verticalAlignment = Alignment.Top) { page ->
            val clips = if (page == 0) session.sends else session.attempts
            if (clips.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
                    Text(
                        if (page == 0) "No sends yet. Climbs where both hands reach the top of the picture land here."
                        else if (session.deletedAttempts > 0) "${count(session.deletedAttempts, "attempt")}. The videos were deleted after 24 hours."
                        else "No attempts yet. Falls and climbs the app wasn't sure about land here. Hold one down to move it to your sends.",
                        color = Dust, style = MaterialTheme.typography.bodyLarge,
                    )
                }
            } else LazyVerticalGrid(
                GridCells.Fixed(3), contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (page == 1 && (deletes || session.deletedAttempts > 0)) item(span = { GridItemSpan(maxLineSpan) }) {
                    val gone = if (session.deletedAttempts > 0) "${count(session.deletedAttempts, "older video")} deleted. " else ""
                    Text(
                        gone + if (deletes) "Attempts are deleted after 24 hours. If one was a send, hold it down and move it to your sends." else "",
                        Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp), color = Dust, style = MaterialTheme.typography.bodyMedium,
                    )
                }
                items(clips, key = { it.id }) { clip ->
                    val on = clip.id in picked
                    Box(
                        Modifier.aspectRatio(9f / 16f)
                            .combinedClickable(
                                onClick = { if (picked.isEmpty()) onClip(clip.id) else picked = if (on) picked - clip.id else picked + clip.id },
                                onLongClick = { picked = picked + clip.id }, onLongClickLabel = "Select",
                            )
                            .semantics {
                                selected = on
                                contentDescription = (if (clip.isSend) "Send" else "Attempt") + ", ${clip.lengthMs / 1000} seconds"
                            },
                    ) {
                        Thumb(clip, Modifier.fillMaxSize().then(if (on) Modifier.border(3.dp, Chalk, RoundedCornerShape(10.dp)) else Modifier), corner = 10)
                        Label(seconds(clip.lengthMs), Modifier.align(Alignment.BottomEnd))
                        Column(Modifier.align(Alignment.TopStart)) {
                            if (deletes && !clip.isSend) Label(hoursLeft(clip.timeLeft()), Modifier)
                            if (clip.unsure) Label("Check end", Modifier)
                        }
                        if (clip.savedUri != null) Icon(
                            Icons.Filled.Check, "Saved to gallery",
                            Modifier.align(Alignment.BottomStart).padding(6.dp).background(Color.Black.copy(.6f), RoundedCornerShape(5.dp)).padding(2.dp),
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val toSave = pickedClips.ifEmpty { if (onSends) session.sends else emptyList() }
            if (toSave.isNotEmpty()) {
                QuietButton(if (picked.isEmpty()) "Save for Instagram" else "Save ${toSave.size}", Modifier.weight(1f)) { saving = toSave }
            }
            MainButton("Film", if (toSave.isEmpty()) Modifier.weight(1f) else Modifier, onClick = onRecord)
        }
    }

    if (changingDay) DayPicker(session.date, { changingDay = false }) { library.setDay(session, it); changingDay = false }
    saving?.let { SaveSheet(it) { saving = null; picked = emptySet() } }
    confirm?.let { what ->
        val all = what == "session"
        AlertDialog(
            { confirm = null },
            title = { Text(if (all) "Delete this session?" else "Delete ${count(picked.size, "clip")}?") },
            text = { Text((if (all) "Its ${count(session.clips.size, "clip")} will be gone from the app. " else "") + "Copies already saved to your gallery stay there.") },
            confirmButton = {
                TextButton({
                    confirm = null
                    if (all) { library.deleteSession(session); onBack() } else { library.deleteClips(pickedClips); picked = emptySet() }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ confirm = null }) { Text("Keep", color = Chalk) } },
        )
    }
}

@Composable
private fun Label(text: String, modifier: Modifier) = Text(
    text, modifier.padding(6.dp).background(Color.Black.copy(.6f), RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 2.dp),
    style = MaterialTheme.typography.labelSmall,
)
