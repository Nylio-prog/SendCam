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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nylio.sendcam.R
import com.nylio.sendcam.data.Clip
import com.nylio.sendcam.data.Kind
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.Session
import kotlinx.coroutines.launch

fun seconds(ms: Long) = "%d:%02d".format((ms + 500) / 60_000, (ms + 500) / 1000 % 60)

@Composable
fun hoursLeft(ms: Long) = if (ms < HOUR) stringResource(R.string.under_an_hour) else stringResource(R.string.hours_left, (ms / HOUR).toInt())

private const val HOUR = 3_600_000L

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SessionScreen(
    session: Session, library: Library, onBack: () -> Unit, onRecord: () -> Unit, onClip: (Long) -> Unit, onImport: (List<Uri>) -> Unit,
) {
    val deletes by library.deletesAttempts.collectAsState()
    val pager = rememberPagerState(Kind.entries.firstOrNull { session.count(it) > 0 }?.ordinal ?: 0) { Kind.entries.size }
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf(emptySet<Long>()) }
    var menu by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf<String?>(null) }
    var changingDay by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf<List<Clip>?>(null) }
    var sharing by remember { mutableStateOf<List<Clip>?>(null) }
    val pick = rememberVideoPicker(onImport)
    val pickedClips = session.clips.filter { it.id in picked }
    val shown = Kind.entries[pager.currentPage]
    BackHandler(picked.isNotEmpty()) { picked = emptySet() }

    Column(Modifier.fillMaxSize().background(Wall).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (picked.isEmpty()) {
                IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                Spacer(Modifier.weight(1f))
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more)) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.import_videos)) }, { menu = false; pick() })
                        DropdownMenuItem({ Text(stringResource(R.string.delete_session)) }, { menu = false; confirm = "session" })
                    }
                }
            } else {
                IconButton({ picked = emptySet() }) { Icon(Icons.Filled.Close, stringResource(R.string.clear_selection)) }
                Text(stringResource(R.string.n_selected, picked.size), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Box {
                    TextButton({ moving = true }) { Text(stringResource(R.string.move)) }
                    DropdownMenu(moving, { moving = false }) {
                        (Kind.entries - shown).forEach { kind ->
                            DropdownMenuItem({ Text(stringResource(kind.moveTo)) }, { moving = false; library.setKind(picked, kind); picked = emptySet() })
                        }
                    }
                }
                TextButton({ confirm = "clips" }) { Text(stringResource(R.string.delete), color = Dust) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(dayName(session.date), Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
            IconButton({ changingDay = true }) { Icon(Icons.Filled.Edit, stringResource(R.string.change_day), tint = Dust) }
        }
        Spacer(Modifier.height(12.dp))
        TabRow(
            pager.currentPage, containerColor = Wall, contentColor = Chalk,
            indicator = { TabRowDefaults.SecondaryIndicator(Modifier.tabIndicatorOffset(it[pager.currentPage]), 3.dp, if (shown == Kind.SEND) Tape else Chalk) },
        ) {
            Kind.entries.forEachIndexed { i, kind ->
                Tab(pager.currentPage == i, { picked = emptySet(); scope.launch { pager.animateScrollToPage(i) } }, unselectedContentColor = Dust) {
                    Text("${stringResource(kind.many)}  ${session.count(kind)}", Modifier.padding(vertical = 14.dp), maxLines = 1, style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp))
                }
            }
        }
        HorizontalPager(pager, Modifier.weight(1f), userScrollEnabled = picked.isEmpty(), verticalAlignment = Alignment.Top) { page ->
            val kind = Kind.entries[page]
            val clips = session.of(kind)
            if (clips.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
                    Text(
                        if (kind == Kind.SEND) stringResource(R.string.no_sends)
                        else if (kind == Kind.GOOD) stringResource(R.string.no_good)
                        else if (session.deletedAttempts > 0) pluralStringResource(R.plurals.all_deleted, session.deletedAttempts, session.deletedAttempts)
                        else stringResource(R.string.no_attempts),
                        color = Dust, style = MaterialTheme.typography.bodyLarge,
                    )
                }
            } else LazyVerticalGrid(
                GridCells.Fixed(3), contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (kind == Kind.ATTEMPT && (deletes || session.deletedAttempts > 0)) item(span = { GridItemSpan(maxLineSpan) }) {
                    val gone = if (session.deletedAttempts > 0) pluralStringResource(R.plurals.older_deleted, session.deletedAttempts, session.deletedAttempts) + " " else ""
                    Text(
                        gone + if (deletes) stringResource(R.string.attempts_note) else "",
                        Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp), color = Dust, style = MaterialTheme.typography.bodyMedium,
                    )
                }
                items(clips, key = { it.id }) { clip ->
                    val on = clip.id in picked
                    val description = stringResource(R.string.clip_description, stringResource(kind.one), (clip.lengthMs / 1000).toInt())
                    Box(
                        Modifier.aspectRatio(9f / 16f)
                            .combinedClickable(
                                onClick = { if (picked.isEmpty()) onClip(clip.id) else picked = if (on) picked - clip.id else picked + clip.id },
                                onLongClick = { picked = picked + clip.id }, onLongClickLabel = stringResource(R.string.select),
                            )
                            .semantics {
                                selected = on
                                contentDescription = description
                            },
                    ) {
                        Thumb(clip, Modifier.fillMaxSize().then(if (on) Modifier.border(3.dp, Chalk, RoundedCornerShape(10.dp)) else Modifier), corner = 10)
                        Label(seconds(clip.lengthMs), Modifier.align(Alignment.BottomEnd))
                        Column(Modifier.align(Alignment.TopStart)) {
                            if (deletes && kind == Kind.ATTEMPT) Label(hoursLeft(clip.timeLeft()), Modifier)
                            if (clip.unsure) Label(stringResource(R.string.check_trim), Modifier)
                        }
                        if (clip.savedUri != null) Icon(
                            painterResource(R.drawable.ic_instagram), stringResource(R.string.saved_to_gallery),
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
            if (pickedClips.isNotEmpty()) {
                QuietButton(stringResource(R.string.share_other), Modifier.weight(1f)) { sharing = pickedClips }
                MainButton(stringResource(R.string.save_n, pickedClips.size), Modifier.weight(1f)) { saving = pickedClips }
            } else {
                val toSave = if (shown != Kind.ATTEMPT) session.of(shown) else emptyList()
                if (toSave.isNotEmpty()) QuietButton(stringResource(R.string.save_for_instagram), Modifier.weight(1f)) { saving = toSave }
                MainButton(stringResource(R.string.film), if (toSave.isEmpty()) Modifier.weight(1f) else Modifier, onClick = onRecord)
            }
        }
    }

    if (changingDay) DayPicker(session.date, { changingDay = false }) { library.setDay(session, it); changingDay = false }
    saving?.let { SaveSheet(it) { saving = null; picked = emptySet() } }
    sharing?.let { ShareSheet(it, library) { sharing = null; picked = emptySet() } }
    confirm?.let { what ->
        val all = what == "session"
        AlertDialog(
            { confirm = null },
            title = { Text(if (all) stringResource(R.string.delete_session_title) else pluralStringResource(R.plurals.delete_clips_title, picked.size, picked.size)) },
            text = { Text((if (all) stringResource(R.string.delete_session_text) + " " else "") + stringResource(R.string.copies_stay)) },
            confirmButton = {
                TextButton({
                    confirm = null
                    if (all) { library.deleteSession(session); onBack() } else { library.deleteClips(pickedClips); picked = emptySet() }
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton({ confirm = null }) { Text(stringResource(R.string.keep), color = Chalk) } },
        )
    }
}

@Composable
private fun Label(text: String, modifier: Modifier) = Text(
    text, modifier.padding(6.dp).background(Color.Black.copy(.6f), RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 2.dp),
    style = MaterialTheme.typography.labelSmall,
)
