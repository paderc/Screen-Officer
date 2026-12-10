package com.example.screenofficer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

@Composable
internal fun UsageHistory(
    dayStart: Long,
    today: Long,
    earliestDay: Long,
    history: DailyUsage?,
    weekly: WeeklyUsage?,
    usageAllowed: Boolean,
    onDayChange: (Long) -> Unit,
    onEnableUsage: () -> Unit,
) {
    var showCalendar by rememberSaveable { mutableStateOf(false) }
    val date = remember(dayStart) { DateFormat.getDateInstance(DateFormat.FULL).format(Date(dayStart)) }
    val apps = history?.apps.orEmpty()
    val total = apps.sumOf { it.usedMs }
    val capturedThrough = history?.capturedThroughMs

    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Usage history",
            Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
        )
        FilledTonalButton(onClick = { showCalendar = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_calendar), contentDescription = null)
                Text("Calendar")
            }
        }
    }

    WeeklyHistory(dayStart, today, earliestDay, weekly, onDayChange)

    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    val relativeDate = when (dayStart) {
                        today -> "Today"
                        localDayStart(today, -1) -> "Yesterday"
                        else -> null
                    }
                    relativeDate?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
                    Text(date, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                IconButton(onClick = { onDayChange(localDayStart(dayStart, -1)) }, enabled = dayStart > earliestDay) {
                    Icon(painterResource(R.drawable.ic_prev), contentDescription = "Previous day")
                }
                IconButton(onClick = { onDayChange(localDayStart(dayStart, 1)) }, enabled = dayStart < today) {
                    Icon(painterResource(R.drawable.ic_next), contentDescription = "Next day")
                }
            }
            if (capturedThrough != null) {
                Text(formatUsage(total), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
                val caption = when {
                    history?.complete == true -> "Total recorded app use"
                    capturedThrough >= localDayStart(dayStart, 1) -> "Partial day"
                    else -> "Recorded through ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(capturedThrough))}"
                }
                Text(caption, style = MaterialTheme.typography.labelLarge)
            }
        }
    }

    when {
        history == null -> Text("Loading activity…", style = MaterialTheme.typography.bodyMedium)
        history.error != null -> Text(history.error, color = MaterialTheme.colorScheme.error)
        capturedThrough == null -> Text("No saved activity for this date.", style = MaterialTheme.typography.bodyMedium)
        apps.isEmpty() -> Text("No app use recorded.", style = MaterialTheme.typography.bodyMedium)
        else -> {
            Text("Apps", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                apps.forEach { app ->
                    key(app.packageName) {
                        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(app.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                    Text(formatUsage(app.usedMs), style = MaterialTheme.typography.labelLarge)
                                }
                                Box(
                                    Modifier.fillMaxWidth().height(4.dp).clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.outlineVariant),
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth((app.usedMs.toDouble() / total).toFloat()).height(4.dp)
                                            .clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (!usageAllowed) {
        OutlinedButton(onClick = onEnableUsage, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Enable Usage Access")
        }
    }

    if (showCalendar) {
        HistoryCalendar(
            dayStart = dayStart,
            today = today,
            earliestDay = earliestDay,
            onDismiss = { showCalendar = false },
            onSelect = {
                onDayChange(it)
                showCalendar = false
            },
        )
    }
}

@Composable
private fun WeeklyHistory(
    dayStart: Long,
    today: Long,
    earliestDay: Long,
    weekly: WeeklyUsage?,
    onDayChange: (Long) -> Unit,
) {
    val weekStart = localWeekStart(dayStart)
    val weekEnd = localDayStart(weekStart, 6)
    val previousWeek = localDayStart(weekStart, -7)
    val nextWeek = localDayStart(weekStart, 7)
    val weekLabel = remember(weekStart, weekEnd) {
        val shortDate = DateFormat.getDateInstance(DateFormat.SHORT)
        "${shortDate.format(Date(weekStart))} – ${shortDate.format(Date(weekEnd))}"
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Weekly app use", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    Text(weekLabel, style = MaterialTheme.typography.bodyMedium)
                }
                IconButton(
                    onClick = { onDayChange(previousWeek.coerceAtLeast(earliestDay)) },
                    enabled = weekStart > earliestDay,
                ) {
                    Icon(painterResource(R.drawable.ic_prev), contentDescription = "Previous week")
                }
                IconButton(onClick = { onDayChange(nextWeek) }, enabled = nextWeek <= today) {
                    Icon(painterResource(R.drawable.ic_next), contentDescription = "Next week")
                }
            }
            when {
                weekly == null || weekly.weekStartMs != weekStart -> Text("Loading weekly usage…")
                weekly.error != null -> Text(weekly.error, color = MaterialTheme.colorScheme.error)
                else -> {
                    if (weekly.recordedDays == 0) {
                        Text("No saved usage for this week.")
                    } else {
                        Text(formatUsage(weekly.totalMs), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                        val coverage = buildString {
                            append("${weekly.recordedDays} of 7 days recorded")
                            if (weekly.days.any { it.selected?.complete == false }) append(" · includes partial days")
                        }
                        Text(coverage)
                    }
                    if (weekly.days.any { it.selected != null || it.previous != null || it.usualMs != null }) {
                        WeeklyUsageChart(weekly.days, dayStart, earliestDay, today, onDayChange)
                        WeeklyComparison("Week before", weekly.previousComparison)
                        WeeklyComparison("Usual · up to $HISTORY_COMPARISON_WEEKS prior weeks", weekly.usualComparison)
                    }
                }
            }
        }
    }
}

@Composable
private fun WeeklyUsageChart(
    days: List<WeeklyUsageDay>,
    selectedDay: Long,
    earliestDay: Long,
    today: Long,
    onDayChange: (Long) -> Unit,
) {
    val maxDuration = days.maxOf { maxOf(it.selected?.usedMs ?: 0L, it.previous?.usedMs ?: 0L, it.usualMs ?: 0L) }
        .coerceAtLeast(1L)
    val selectedColor = MaterialTheme.colorScheme.primary
    val previousColor = MaterialTheme.colorScheme.secondary
    val usualColor = MaterialTheme.colorScheme.tertiary
    val shortDay = remember { SimpleDateFormat("EEE", Locale.getDefault()) }
    val fullDate = remember { DateFormat.getDateInstance(DateFormat.FULL) }
    Row(Modifier.fillMaxWidth().selectableGroup()) {
        for (day in days) {
            val date = Date(day.dayStartMs)
            val selected = day.dayStartMs == selectedDay
            val current = day.selected?.accessibilityDescription()
                ?: if (day.dayStartMs > today) "Upcoming" else "No saved usage"
            val previous = day.previous?.accessibilityDescription() ?: "Unavailable"
            val usual = day.usualMs?.let(::formatUsage) ?: "Unavailable"
            Column(
                modifier = Modifier.weight(1f)
                    .clip(MaterialTheme.shapes.small)
                    .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
                    .selectable(
                        selected = selected,
                        enabled = day.dayStartMs in earliestDay..today,
                        role = Role.Tab,
                        onClick = { onDayChange(day.dayStartMs) },
                    )
                    .semantics {
                        contentDescription = "${fullDate.format(date)}. Selected week $current. Week before $previous. Usual $usual."
                    }
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    Modifier.fillMaxWidth().height(104.dp).padding(horizontal = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    ChartBar(Modifier.weight(1f), day.selected?.usedMs, maxDuration, selectedColor)
                    ChartBar(Modifier.weight(1f), day.previous?.usedMs, maxDuration, previousColor)
                    ChartBar(Modifier.weight(1f), day.usualMs, maxDuration, usualColor)
                }
                Text(
                    shortDay.format(date),
                    Modifier.padding(top = 4.dp).clearAndSetSemantics { },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ChartLegend("Selected week", selectedColor, Modifier.weight(1f))
        ChartLegend("Week before", previousColor, Modifier.weight(1f))
        ChartLegend("Usual", usualColor, Modifier.weight(1f))
    }
}

private fun UsageDayTotal.accessibilityDescription(): String = buildString {
    append(formatUsage(usedMs))
    if (!complete) append(", partial day")
}

@Composable
private fun ChartBar(modifier: Modifier, duration: Long?, maxDuration: Long, color: Color) {
    val height = if (duration == null) 0.dp else (104.dp * (duration.toFloat() / maxDuration)).coerceAtLeast(2.dp)
    Box(modifier.height(height).clip(CircleShape).background(color))
}

@Composable
private fun ChartLegend(label: String, color: Color, modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun WeeklyComparison(label: String, comparison: UsageComparison?) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        val detail = if (comparison == null) {
            "No matching complete days yet"
        } else {
            val dayCount = if (comparison.matchingDays == 1) "1 matching day" else "${comparison.matchingDays} matching days"
            val difference = when {
                abs(comparison.differenceMs) < 1_000L -> "About the same"
                comparison.differenceMs > 0L -> "${formatUsage(comparison.differenceMs)} more"
                else -> "${formatUsage(-comparison.differenceMs)} less"
            }
            "$difference across $dayCount"
        }
        Text(detail, style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistoryCalendar(
    dayStart: Long,
    today: Long,
    earliestDay: Long,
    onDismiss: () -> Unit,
    onSelect: (Long) -> Unit,
) {
    val utc = remember { TimeZone.getTimeZone("UTC") }
    val firstDate = historyDateKey(earliestDay)
    val lastDate = historyDateKey(today)
    val first = historyDateStart(firstDate, utc)
    val last = historyDateStart(lastDate, utc)
    val selectable = remember(first, last) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis in first..last
        }
    }
    val picker = rememberDatePickerState(
        initialSelectedDateMillis = historyDateStart(historyDateKey(dayStart), utc).coerceIn(first, last),
        yearRange = (firstDate / 10_000)..(lastDate / 10_000),
        selectableDates = selectable,
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(
                onClick = { picker.selectedDateMillis?.let { onSelect(historyDateStart(historyDateKey(it, utc))) } },
                enabled = picker.selectedDateMillis?.let { it in first..last } == true,
            ) { Text("Show day") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    ) {
        DatePicker(state = picker, modifier = Modifier.verticalScroll(rememberScrollState()))
    }
}
