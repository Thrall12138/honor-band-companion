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
import androidx.compose.material3.FilterChip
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
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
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

internal enum class HealthPeriod(val title: String) {
    DAY("日"), WEEK("周"), MONTH("月"), YEAR("年");

    fun window(date: LocalDate): HealthPeriodWindow = when (this) {
        DAY -> HealthPeriodWindow(date, date.plusDays(1))
        WEEK -> {
            val start = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            HealthPeriodWindow(start, start.plusWeeks(1))
        }
        MONTH -> {
            val start = date.withDayOfMonth(1)
            HealthPeriodWindow(start, start.plusMonths(1))
        }
        YEAR -> {
            val start = date.withDayOfYear(1)
            HealthPeriodWindow(start, start.plusYears(1))
        }
    }
}

internal data class HealthPeriodWindow(val start: LocalDate, val endExclusive: LocalDate)

private val periodShortDate = DateTimeFormatter.ofPattern("M月d日")

@Composable
internal fun HealthPeriodControls(
    period: HealthPeriod,
    date: LocalDate,
    today: LocalDate,
    includesYear: Boolean,
    onPeriodChange: (HealthPeriod) -> Unit,
    onSelectDate: (LocalDate) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (option in HealthPeriod.entries.filter { includesYear || it != HealthPeriod.YEAR }) {
            FilterChip(
                selected = period == option,
                onClick = { onPeriodChange(option) },
                label = { Text(option.title) },
                modifier = Modifier.weight(1f)
            )
        }
    }
    if (period == HealthPeriod.DAY) {
        HealthDayControls(date, today) { onSelectDate(date.plusDays(it)) }
        return
    }
    val window = period.window(date)
    val label = when (period) {
        HealthPeriod.WEEK -> "${window.start.format(periodShortDate)} – ${window.endExclusive.minusDays(1).format(periodShortDate)}"
        HealthPeriod.MONTH -> "${date.year}年${date.monthValue}月"
        HealthPeriod.YEAR -> "${date.year}年"
        HealthPeriod.DAY -> formatHealthDate(date)
    }
    HealthDateControls(
        label, window.endExclusive <= today, "上一个周期", "下一个周期",
        onPrevious = { onSelectDate(period.window(window.start.minusDays(1)).start) },
        onNext = { onSelectDate(window.endExclusive) }
    )
}
