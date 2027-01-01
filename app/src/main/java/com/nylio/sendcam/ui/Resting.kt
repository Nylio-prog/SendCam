package com.nylio.sendcam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.nylio.sendcam.R
import com.nylio.sendcam.camera.RecordState
import com.nylio.sendcam.data.Kind
import kotlinx.coroutines.delay

private const val AFTER_TOUCH = 30_000L
private const val AFTER_NEWS = 15_000L

/**
 * The filming screen goes dark when it is not touched, as it uses a lot of the battery during a session. A touch brings
 * it back, and so does a clip that was just saved. Filming goes on in any case.
 */
@Composable
internal fun Resting(state: RecordState, allowed: Boolean, onRest: (Boolean) -> Unit, content: @Composable (resting: Boolean) -> Unit) {
    var resting by remember { mutableStateOf(false) }
    var wakes by remember { mutableIntStateOf(0) }
    var patience by remember { mutableLongStateOf(AFTER_TOUCH) }
    val tell by rememberUpdatedState(onRest)
    fun set(on: Boolean) { if (on != resting) { resting = on; tell(on) } }
    fun wake(ms: Long) { patience = ms; wakes++ }

    LifecycleResumeEffect(Unit) { wake(AFTER_TOUCH); onPauseOrDispose { } }
    LaunchedEffect(allowed, wakes) {
        set(false)
        if (allowed) { delay(patience); set(true) }
    }
    LaunchedEffect(state.saved?.clipId) { if (state.saved != null && resting) wake(AFTER_NEWS) }
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); if (!resting) wake(AFTER_TOUCH) } }
        },
    ) {
        content(resting)
        if (resting) Column(
            Modifier.fillMaxSize().background(Color.Black).clickable { wake(AFTER_TOUCH) }.padding(32.dp),
            Arrangement.spacedBy(8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
        ) {
            Text(
                title(state), color = if (state.filming) Rec else if (state.saved?.kind == Kind.SEND) Tape else Chalk,
                textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall.steady(),
            )
            Text(stringResource(R.string.tap_to_see), color = Dust, textAlign = TextAlign.Center)
        }
    }
}
