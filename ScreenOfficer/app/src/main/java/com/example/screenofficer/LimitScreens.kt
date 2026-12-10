package com.example.screenofficer

import android.os.Build
import android.view.ContextThemeWrapper
import android.widget.NumberPicker
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

@Composable
internal fun WeekdaySchedulePicker(
    selected: Weekday,
    enabled: Boolean,
    onDayChange: (Weekday) -> Unit,
) {
    val labelStyle = MaterialTheme.typography.labelMedium
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val measurer = rememberTextMeasurer()
    val widestLabel = Weekday.entries.maxOf { day ->
        measurer.measure(day.title.take(3), style = labelStyle, maxLines = 1).size.width
    }
    val dayWidth = with(LocalDensity.current) { (widestLabel.toDp() + 2.dp).coerceAtLeast(48.dp) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val rowWidth = maxWidth.coerceAtLeast(dayWidth * Weekday.entries.size)
        Row(Modifier.horizontalScroll(rememberScrollState()).width(rowWidth).selectableGroup()) {
            Weekday.entries.forEach { day ->
                val isSelected = selected == day
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp).clip(shape)
                        .selectable(isSelected, enabled = enabled, role = Role.RadioButton, onClick = { onDayChange(day) })
                        .semantics { contentDescription = day.title },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 1.dp, vertical = 4.dp)
                            .alpha(if (enabled) 1f else 0.6f),
                        shape = shape,
                        color = if (isSelected) colors.primaryContainer else colors.surface,
                        contentColor = if (isSelected) colors.onPrimaryContainer else colors.onSurface,
                        border = BorderStroke(1.dp, if (isSelected) colors.primary else colors.outlineVariant),
                    ) {
                        Box(Modifier.heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
                            Text(
                                day.title.take(3),
                                Modifier.clearAndSetSemantics {},
                                style = labelStyle,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ScheduledDaysEditor(
    days: Set<Weekday>,
    invalid: Boolean,
    onDaysChange: (Set<Weekday>) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Days", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Weekday.entries.forEach { day ->
                val selected = day in days
                FilterChip(
                    selected = selected,
                    onClick = { onDaysChange(if (selected) days - day else days + day) },
                    label = { Text(day.title.take(3), Modifier.clearAndSetSemantics {}) },
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = day.title },
                )
            }
        }
        if (invalid) {
            Text("Select at least one day.", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
internal fun WeekdayLimitRow(
    rule: AppRule,
    day: Weekday,
    enabled: Boolean,
    onEditSchedule: () -> Unit,
    onClick: () -> Unit,
) {
    Card(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(rule.label, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (day in rule.weekdayLimits) "${rule.limitFor(day)} min · ${day.title}" else "${rule.limitFor(day)} min",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text("Set time", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            IconButton(onClick = onEditSchedule, enabled = enabled) {
                OfficerIcon(R.drawable.ic_edit, "Edit schedule for ${rule.label}", size = 20.dp)
            }
        }
    }
}

@Composable
internal fun LimitDurationDialog(
    title: String,
    initialMinutes: Int,
    onDismiss: () -> Unit,
    onSave: (Int) -> Unit,
    detail: String? = null,
    onUseDefault: (() -> Unit)? = null,
) {
    var hours by rememberSaveable { mutableIntStateOf(initialMinutes / 60) }
    var minutes by rememberSaveable { mutableIntStateOf(initialMinutes % 60) }
    val total = hours * 60 + minutes
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                detail?.let { Text(it) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    DurationWheel("Hours", hours, 24) {
                        hours = it
                        if (hours == 24) minutes = 0
                    }
                    DurationWheel("Minutes", minutes, 59, enabled = hours < 24) { minutes = it }
                }
                if (onUseDefault != null) {
                    TextButton(onClick = onUseDefault, modifier = Modifier.heightIn(min = 48.dp)) { Text("Use default time") }
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(total) }, enabled = total > 0) { Text("Apply time") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun DurationWheel(label: String, value: Int, max: Int, enabled: Boolean = true, onChange: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val nativeTheme = if (colors.surface.luminance() > 0.5f) android.R.style.Theme_Material_Light else android.R.style.Theme_Material
    val onValueChange by rememberUpdatedState(onChange)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        AndroidView(
            factory = { context ->
                NumberPicker(ContextThemeWrapper(context, nativeTheme)).apply {
                    minValue = 0
                    maxValue = max
                    wrapSelectorWheel = false
                    descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
                    contentDescription = label
                    setOnValueChangedListener { _, _, next -> onValueChange(next) }
                }
            },
            modifier = Modifier.widthIn(min = 64.dp).height(132.dp),
            update = { picker ->
                if (picker.value != value) picker.value = value
                picker.isEnabled = enabled
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    picker.textColor = (if (enabled) colors.onSurface else colors.onSurfaceVariant).toArgb()
                }
            },
        )
    }
}
