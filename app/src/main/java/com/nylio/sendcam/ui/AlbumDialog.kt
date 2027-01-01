package com.nylio.sendcam.ui

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.R
import com.nylio.sendcam.data.ATTEMPTS_ALBUM
import com.nylio.sendcam.data.Albums
import com.nylio.sendcam.data.GOOD_ALBUM
import com.nylio.sendcam.data.INSTAGRAM_ALBUM
import com.nylio.sendcam.data.SENDS_ALBUM

/** usual: where they go unless the user chooses another album. */
enum class Copies(@StringRes val title: Int, val usual: String, val album: (Albums) -> String?, val with: (Albums, String?) -> Albums) {
    Sends(R.string.sends, SENDS_ALBUM, { it.sends }, { all, album -> all.copy(sends = album) }),
    Good(R.string.good_tries, GOOD_ALBUM, { it.good }, { all, album -> all.copy(good = album) }),
    Attempts(R.string.attempts, ATTEMPTS_ALBUM, { it.attempts }, { all, album -> all.copy(attempts = album) }),
    Instagram(R.string.saved_for_instagram, INSTAGRAM_ALBUM, { it.instagram }, { all, album -> all.copy(instagram = album ?: INSTAGRAM_ALBUM) }),
}

private const val STORAGE = "com.android.externalstorage.documents"

/** The gallery names an album after its folder. */
fun albumName(folder: String) = folder.substringAfterLast('/')

/** "primary:DCIM/Climbing" as "DCIM/Climbing". Null where Android lets no app add videos. */
fun videoFolder(documentId: String): String? = documentId.removePrefix("primary:").trimEnd('/')
    .takeIf { documentId.startsWith("primary:") && it.substringBefore('/') in listOf("DCIM", "Movies", "Pictures") }

/** One line of a dialog where one thing is chosen. */
@Composable
fun Choice(text: String, chosen: Boolean, onChoose: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(chosen, role = Role.RadioButton, onClick = onChoose),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    RadioButton(chosen, null, colors = RadioButtonDefaults.colors(selectedColor = Chalk, unselectedColor = Dust))
    Text(text, color = Chalk)
}

@Composable
fun AlbumDialog(kind: Copies, current: String?, onClose: () -> Unit, onChoose: (String?) -> Unit) {
    var refused by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val folder = if (uri.authority == STORAGE) videoFolder(DocumentsContract.getTreeDocumentId(uri)) else null
        if (folder != null) onChoose(folder) else refused = true
    }
    val options = buildList {
        add(kind.usual)
        if (current != null && current != kind.usual) add(current)
        if (kind != Copies.Instagram) add(null)
    }
    AlertDialog(
        onClose,
        title = { Text(stringResource(kind.title)) },
        text = {
            Column {
                options.forEach { folder ->
                    Choice(folder?.let(::albumName) ?: stringResource(R.string.dont_copy), folder == current) { onChoose(folder) }
                }
                if (refused) Text(stringResource(R.string.wrong_folder), Modifier.padding(top = 8.dp), color = Chalk)
            }
        },
        confirmButton = {
            TextButton({ pick.launch(DocumentsContract.buildDocumentUri(STORAGE, "primary:Movies")) }) { Text(stringResource(R.string.another_album)) }
        },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel), color = Chalk) } },
    )
}
