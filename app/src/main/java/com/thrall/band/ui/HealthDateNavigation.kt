package com.thrall.band.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.thrall.band.data.pickerDate
import com.thrall.band.data.toPickerMillis
import kotlinx.coroutines.flow.Flow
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
    observeDates: (HealthPeriodWindow) -> Flow<Set<LocalDate>>,
    onSelect: (LocalDate) -> Unit,
    onDismiss: () -> Unit
) {
    var monthEpoch by rememberSaveable(selected) { mutableLongStateOf(selected.withDayOfMonth(1).toEpochDay()) }
    var chosenEpoch by rememberSaveable(selected) { mutableLongStateOf(selected.toEpochDay()) }
    var dateInput by rememberSaveable { mutableStateOf(false) }
    val month = LocalDate.ofEpochDay(monthEpoch)
    val chosen = LocalDate.ofEpochDay(chosenEpoch)
    if (dateInput) {
        val selectable = remember(today) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = pickerDate(utcTimeMillis) <= today
                override fun isSelectableYear(year: Int) = year <= today.year
            }
        }
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = chosen.toPickerMillis(), initialDisplayMode = DisplayMode.Input,
            selectableDates = selectable
        )
        val date = picker.selectedDateMillis?.let(::pickerDate)?.takeIf { it <= today }
        DatePickerDialog(
            onDismissRequest = { dateInput = false },
            confirmButton = { TextButton(enabled = date != null, onClick = { date?.let(onSelect) }) { Text("确定") } },
            dismissButton = { TextButton(onClick = { dateInput = false }) { Text("返回日历") } }
        ) { DatePicker(state = picker, showModeToggle = false) }
        return
    }
    val window = remember(month) { HealthPeriodWindow(month, month.plusMonths(1)) }
    val dates by remember(window, observeDates) { observeDates(window) }.collectAsState(emptySet())
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(formatHealthDate(chosen)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HealthDateControls(
                    "${month.year}年${month.monthValue}月", window.endExclusive <= today,
                    "上个月", "下个月",
                    onPrevious = { monthEpoch = month.minusMonths(1).toEpochDay() },
                    onNext = { monthEpoch = window.endExclusive.toEpochDay() }
                )
                Row(Modifier.fillMaxWidth()) {
                    for (label in listOf("一", "二", "三", "四", "五", "六", "日")) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Text(label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                val firstColumn = month.dayOfWeek.ordinal
                val weeks = (firstColumn + month.lengthOfMonth() + 6) / 7
                for (week in 0 until weeks) {
                    Row(Modifier.fillMaxWidth()) {
                        for (column in 0..6) {
                            val number = week * 7 + column - firstColumn + 1
                            if (number !in 1..month.lengthOfMonth()) {
                                Box(Modifier.weight(1f))
                                continue
                            }
                            val date = month.withDayOfMonth(number)
                            val available = date <= today && date in dates
                            val active = date == chosen && available
                            Surface(
                                modifier = Modifier.weight(1f).height(40.dp),
                                shape = CircleShape,
                                color = when {
                                    active -> colors.primary
                                    available -> colors.secondaryContainer
                                    else -> Color.Transparent
                                }
                            ) {
                                Box(
                                    Modifier.selectable(selected = date == chosen, enabled = date <= today,
                                        onClick = { chosenEpoch = date.toEpochDay() })
                                        .semantics { contentDescription = "${formatHealthDate(date)}，${if (available) "有记录" else "无记录"}" },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(number.toString(), color = when {
                                        active -> colors.onPrimary
                                        available -> colors.onSecondaryContainer
                                        else -> colors.onSurfaceVariant.copy(alpha = 0.65f)
                                    })
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = chosen <= today, onClick = { onSelect(chosen) }) { Text("确定") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { dateInput = true }) { Text("输入日期") }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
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
