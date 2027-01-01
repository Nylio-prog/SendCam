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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import com.nylio.sendcam.R
import com.nylio.sendcam.data.Clip
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.sharedCopy
import com.nylio.sendcam.data.videoToShare
import kotlinx.coroutines.CancellationException
import kotlin.math.min

/** Opens the phone's list of apps with the trimmed clips, whole picture. The sheet only shows up if some have to be prepared first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSheet(clips: List<Clip>, prepare: suspend (Context, Clip, (Float) -> Unit) -> Uri = ::videoToShare, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val work = remember { clips }
    var results by remember { mutableStateOf(emptyList<Uri?>()) } // null: failed
    var part by remember { mutableFloatStateOf(0f) }
    var waiting by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val library = Library.get(context)
        library.saving = true
        onDispose { library.saving = false }
    }
    LaunchedEffect(Unit) {
        val ready = work.map { sharedCopy(context, it) }
        waiting = null in ready
        for ((clip, copy) in work.zip(ready)) {
            part = 0f
            results = results + (copy ?: try {
                prepare(context, clip) { part = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("ShareSheet", "share ${clip.id}", e)
                null
            })
        }
        if (null !in results) {
            lifecycle.withResumed { shareVideos(context, results.filterNotNull()) } // Android opens nothing for an app that was left
            onClose()
        }
    }
    if (waiting) ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Panel) {
        Preparing(work.size, results, { part }) { shareVideos(context, it); onClose() }
    }
}

/** part: how much of the clip after the results is done. */
@Composable
fun Preparing(count: Int, results: List<Uri?>, part: () -> Float, onShare: (List<Uri>) -> Unit) {
    val ready = results.filterNotNull()
    val failed = results.size - ready.size
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp).navigationBarsPadding(), Arrangement.spacedBy(14.dp)) {
        Climbing(min(results.size, count - 1)) { i -> if (i < results.size) { if (results[i] != null) 1f else 0f } else part() }
        if (results.size < count || failed == 0) {
            Text(stringResource(R.string.preparing_n, min(results.size + 1, count), count), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.preparing_text), color = Dust)
        } else {
            Text(pluralStringResource(R.plurals.not_saved, failed, failed))
            if (ready.isNotEmpty()) MainButton(stringResource(R.string.share_other), Modifier.fillMaxWidth()) { onShare(ready) }
        }
    }
}

fun shareVideos(context: Context, uris: List<Uri>) {
    val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type = "video/mp4"
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, null))
}
