package com.thrall.band.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.thrall.band.data.pickerDate
import com.thrall.band.data.toPickerMillis
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val healthDateFormat = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA)

internal fun formatHealthDate(date: LocalDate): String = date.format(healthDateFormat)

@Composable
internal fun HealthDayControls(date: LocalDate, today: LocalDate, onShiftDay: (Long) -> Unit) {
    HealthDateControls(
        label = if (date == today) "今天 · ${formatHealthDate(date)}" else formatHealthDate(date),
        canGoNext = date < today,
        previousDescription = "前一天",
        nextDescription = "后一天",
        onPrevious = { onShiftDay(-1) },
        onNext = { onShiftDay(1) }
    )
}

@Composable
internal fun HealthDateControls(
    label: String, canGoNext: Boolean, previousDescription: String, nextDescription: String,
    onPrevious: () -> Unit, onNext: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onPrevious) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = previousDescription)
        }
        Text(label, style = MaterialTheme.typography.titleMedium)
        IconButton(onClick = onNext, enabled = canGoNext) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = nextDescription)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HealthDatePicker(
    selected: LocalDate,
    today: LocalDate,
    onSelect: (LocalDate) -> Unit,
    onDismiss: () -> Unit
) {
    val selectableDates = remember(today) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean = pickerDate(utcTimeMillis) <= today
            override fun isSelectableYear(year: Int): Boolean = year <= today.year
        }
    }
    val picker = rememberDatePickerState(
        initialSelectedDateMillis = selected.toPickerMillis(),
        selectableDates = selectableDates
    )
    val selectedDate = picker.selectedDateMillis?.let(::pickerDate)?.takeIf { it <= today }
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = selectedDate != null,
                onClick = { selectedDate?.let(onSelect) }
            ) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    ) {
        DatePicker(state = picker)
    }
}
