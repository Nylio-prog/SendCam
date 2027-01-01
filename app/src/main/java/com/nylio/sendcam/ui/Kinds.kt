package com.nylio.sendcam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.R
import com.nylio.sendcam.data.Kind

val Kind.one get() = when (this) { Kind.SEND -> R.string.send; Kind.GOOD -> R.string.good_try; Kind.ATTEMPT -> R.string.attempt }
val Kind.many get() = when (this) { Kind.SEND -> R.string.sends; Kind.GOOD -> R.string.good_tries; Kind.ATTEMPT -> R.string.attempts }
val Kind.moveTo get() = when (this) { Kind.SEND -> R.string.move_to_sends; Kind.GOOD -> R.string.move_to_good; Kind.ATTEMPT -> R.string.move_to_attempts }

/** What a clip is, and one tap to change it. */
@Composable
fun KindSwitch(kind: Kind, modifier: Modifier = Modifier, onChange: (Kind) -> Unit) = Row(
    modifier.height(48.dp).clip(RoundedCornerShape(16.dp)).background(Panel).padding(4.dp).selectableGroup(), Arrangement.spacedBy(2.dp),
) {
    Kind.entries.forEach { k ->
        val on = k == kind
        Box(
            Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(12.dp)).background(if (!on) Panel else if (k == Kind.SEND) Tape else Chalk)
                .selectable(on, role = Role.RadioButton) { if (!on) onChange(k) },
            Alignment.Center,
        ) {
            Text(
                stringResource(k.one), Modifier.padding(horizontal = 2.dp), color = if (!on) Chalk else if (k == Kind.SEND) OnTape else Wall,
                textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}
