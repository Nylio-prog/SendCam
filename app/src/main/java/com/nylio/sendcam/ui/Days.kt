package com.nylio.sendcam.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** "Wednesday 30 December", with the year when it isn't this one. */
@Composable
fun dayName(day: LocalDate): String = title(textLocale(), day.format(
    if (day.year == LocalDate.now().year) dateFormat(textLocale(), "EEEEdMMMM", "EEEE d MMMM") else dateFormat(textLocale(), "EEEEdMMMMy", "EEEE d MMMM yyyy"),
))

// The picker counts in UTC days, whatever the time zone of the phone.
private fun LocalDate.toPicker() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
private fun fromPicker(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()

@OptIn(ExperimentalMaterial3Api::class)
private object UntilToday : SelectableDates {
    override fun isSelectableDate(utcTimeMillis: Long) = fromPicker(utcTimeMillis) <= LocalDate.now()
    override fun isSelectableYear(year: Int) = year <= LocalDate.now().year
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DayPicker(day: LocalDate, onClose: () -> Unit, onPick: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(day.toPicker(), selectableDates = UntilToday)
    val colors = DatePickerDefaults.colors(containerColor = Panel)
    DatePickerDialog(
        onClose, colors = colors,
        confirmButton = {
            TextButton({ state.selectedDateMillis?.let { onPick(fromPicker(it)) } }, enabled = state.selectedDateMillis != null) { Text(stringResource(R.string.set_day)) }
        },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel), color = Chalk) } },
    ) { DatePicker(state, title = { Text(stringResource(R.string.day_of_session), Modifier.padding(start = 24.dp, top = 20.dp)) }, showModeToggle = false, colors = colors) }
}
