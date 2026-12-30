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
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val thisYear = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
private val otherYear = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH)

/** "Wednesday 30 December", with the year when it isn't this one. */
fun dayName(day: LocalDate): String = day.format(if (day.year == LocalDate.now().year) thisYear else otherYear)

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
            TextButton({ state.selectedDateMillis?.let { onPick(fromPicker(it)) } }, enabled = state.selectedDateMillis != null) { Text("Set day") }
        },
        dismissButton = { TextButton(onClose) { Text("Cancel", color = Chalk) } },
    ) { DatePicker(state, title = { Text("Day of the session", Modifier.padding(start = 24.dp, top = 20.dp)) }, showModeToggle = false, colors = colors) }
}
