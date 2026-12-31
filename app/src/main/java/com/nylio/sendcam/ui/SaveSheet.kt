package com.nylio.sendcam.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.R
import com.nylio.sendcam.data.Clip
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.saveForInstagram
import kotlinx.coroutines.CancellationException

private const val INSTAGRAM = "com.instagram.android"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SaveSheet(clips: List<Clip>, onClose: () -> Unit) {
    val context = LocalContext.current
    val work = remember { clips }
    var done by remember { mutableIntStateOf(0) }
    var failed by remember { mutableIntStateOf(0) }
    var saved by remember { mutableStateOf(emptyList<Uri>()) }
    LaunchedEffect(Unit) {
        for (clip in work) {
            try {
                saved = saved + saveForInstagram(context, clip)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SaveSheet", "save ${clip.id}", e)
                failed++
            }
            done++
        }
    }
    DisposableEffect(Unit) {
        val library = Library.get(context)
        library.saving = true
        onDispose { library.saving = false }
    }
    ModalBottomSheet(onClose, containerColor = Panel) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp).navigationBarsPadding(), Arrangement.spacedBy(14.dp)) {
            if (done < work.size) {
                Text(stringResource(R.string.saving_n, done + 1, work.size), style = MaterialTheme.typography.headlineSmall)
                LinearProgressIndicator({ done.toFloat() / work.size }, Modifier.fillMaxWidth(), color = Tape, trackColor = Seam)
                Text(stringResource(R.string.saving_text), color = Dust)
            } else {
                if (saved.isNotEmpty()) {
                    Text(pluralStringResource(R.plurals.climbs_saved, saved.size, saved.size), style = MaterialTheme.typography.headlineSmall)
                    Text(stringResource(R.string.saved_text, albumName(Library.get(context).albums.value.instagram)), color = Dust)
                }
                if (failed > 0) Text(pluralStringResource(R.plurals.not_saved, failed, failed))
                if (saved.isNotEmpty()) {
                    context.packageManager.getLaunchIntentForPackage(INSTAGRAM)?.let { open ->
                        MainButton(stringResource(R.string.open_instagram), Modifier.fillMaxWidth()) { context.startActivity(open); onClose() }
                    }
                    QuietButton(stringResource(R.string.share_other), Modifier.fillMaxWidth()) { share(context, saved) }
                }
            }
        }
    }
}

private fun share(context: Context, uris: List<Uri>) {
    val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type = "video/mp4"
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, null))
}
