package com.nylio.sendcam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.data.Library

@Composable
fun SettingsScreen(library: Library, onBack: () -> Unit) {
    val deletes by library.deletesAttempts.collectAsState()
    val sessions by library.sessions.collectAsState()
    val old = sessions.orEmpty().sumOf { s -> s.attempts.count { it.timeLeft() <= 0 } }
    var confirm by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(Wall).statusBarsPadding()) {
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
            "Videos filmed here stay inside SendCam, so Google Photos and Drive don't back them up. A deleted attempt can't be recovered.",
            Modifier.padding(horizontal = 20.dp), color = Dust,
        )
    }
    if (confirm) AlertDialog(
        { confirm = false },
        title = { Text("Delete ${count(old, "attempt")} now?") },
        text = { Text("${if (old == 1) "It is" else "They are"} older than 24 hours. If one was a send, move it to your sends first.") },
        confirmButton = { TextButton({ confirm = false; library.setDeletesAttempts(true) }) { Text("Delete") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Keep", color = Chalk) } },
    )
}
