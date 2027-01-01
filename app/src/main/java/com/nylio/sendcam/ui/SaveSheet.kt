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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import kotlin.math.min

private const val INSTAGRAM = "com.instagram.android"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SaveSheet(clips: List<Clip>, onClose: () -> Unit) {
    val context = LocalContext.current
    val work = remember { clips }
    var results by remember { mutableStateOf(emptyList<Uri?>()) } // null: failed
    var part by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        for (clip in work) {
            part = 0f
            val uri = try {
                saveForInstagram(context, clip) { part = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SaveSheet", "save ${clip.id}", e)
                null
            }
            results = results + uri
        }
    }
    DisposableEffect(Unit) {
        val library = Library.get(context)
        library.saving = true
        onDispose { library.saving = false }
    }
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Panel) {
        Saving(work.size, results, { part }, albumName(Library.get(context).albums.value.instagram), onClose)
    }
}

/** part: how much of the clip after the results is done. */
@Composable
fun Saving(count: Int, results: List<Uri?>, part: () -> Float, album: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val saved = results.filterNotNull()
    val failed = results.size - saved.size
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp).navigationBarsPadding(), Arrangement.spacedBy(14.dp)) {
        // The climber tops out when a clip is saved, and falls if it can't be
        Climbing(min(results.size, count - 1)) { i -> if (i < results.size) { if (results[i] != null) 1f else 0f } else part() }
        if (results.size < count) {
            Text(stringResource(R.string.saving_n, results.size + 1, count), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.saving_text), color = Dust)
        } else {
            if (saved.isNotEmpty()) {
                Text(pluralStringResource(R.plurals.climbs_saved, saved.size, saved.size), style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(R.string.saved_text, album), color = Dust)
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

private fun share(context: Context, uris: List<Uri>) {
    val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type = "video/mp4"
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, null))
}
