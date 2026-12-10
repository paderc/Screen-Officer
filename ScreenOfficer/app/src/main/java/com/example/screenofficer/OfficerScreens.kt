package com.example.screenofficer

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale

internal val Weekday.title: String
    get() = name.lowercase(Locale.ROOT).replaceFirstChar(Char::uppercaseChar)

internal val SoftExtension.summary: String
    get() = if (minutes == 0) "Reminder with no extra time." else "$minutes extra min per extension."

@Composable
internal fun OfficerIcon(@DrawableRes icon: Int, description: String? = null, size: Dp = 24.dp) {
    Icon(painterResource(icon), description, Modifier.size(size))
}

@Composable
internal fun IconTile(@DrawableRes icon: Int) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer) {
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { OfficerIcon(icon) }
    }
}

@Composable
internal fun AddLimitButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        OfficerIcon(R.drawable.ic_add)
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

@Composable
internal fun LimitsEmptyState() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            IconTile(R.drawable.ic_apps)
            Text("No limits yet", style = MaterialTheme.typography.titleLarge)
            Text("Choose an app, group or category.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun OfficerSettingsScreen(
    settings: OfficerSettings,
    onThemeChange: (ThemeMode) -> Unit,
    onSoftExtensionChange: (SoftExtension) -> Unit,
    onHardProtectionChange: (HardProtection) -> Unit,
    usage: Boolean,
    blocking: Boolean,
    onUsage: () -> Unit,
    onBlocking: () -> Unit,
    onOpenTalkBack: () -> Unit,
    onCreateBackup: () -> Unit,
    onRestoreBackup: () -> Unit,
    hasRules: Boolean,
    enabled: Boolean,
    onClearLimits: () -> Unit,
    onClearData: () -> Unit,
) {
    Heading("Settings")
    SettingsPanel("Appearance", R.drawable.ic_settings) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeMode.entries.filter { !it.hidden || settings.extraThemesUnlocked || it == settings.theme }.forEach { theme ->
                ChoiceChip(theme.label, theme == settings.theme, enabled) { onThemeChange(theme) }
            }
        }
    }
    SettingsPanel("TalkBack", R.drawable.ic_settings) {
        Text("TalkBack reads controls and updates aloud.", style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = onOpenTalkBack, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Open Android accessibility settings")
        }
    }
    SettingsPanel("Soft block", R.drawable.ic_clock) {
        Text("Extra time offered at the limit", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftExtension.entries.forEach { extension ->
                val label = if (extension.minutes == 0) "None" else "${extension.minutes} min"
                ChoiceChip(label, extension == settings.softExtension, enabled) { onSoftExtensionChange(extension) }
            }
        }
    }
    SettingsPanel("Hard block protection", R.drawable.ic_lock) {
        Column(Modifier.selectableGroup()) {
            HardProtection.entries.forEach { option ->
                val (label, detail) = when (option) {
                    HardProtection.CONFIRM -> "Confirm changes" to "Ask before weakening a hard block."
                    HardProtection.TYPE_UNLOCK -> "Type UNLOCK" to "Require typing before weakening a hard block."
                    HardProtection.UNTIL_MIDNIGHT -> "Lock until midnight" to "Once reached, the limit stays in force for the day."
                }
                val selected = option == settings.hardProtection
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = { onHardProtectionChange(option) })
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(selected, onClick = null, modifier = Modifier.clearAndSetSemantics {})
                    Column {
                        Text(label, style = MaterialTheme.typography.titleSmall)
                        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    SettingsPanel("Backups", R.drawable.ic_backup) {
        Text("Choose which data to include in a backup.", style = MaterialTheme.typography.bodyMedium)
        val buttonPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledTonalButton(
                onClick = onCreateBackup,
                enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = buttonPadding,
            ) {
                OfficerIcon(R.drawable.ic_backup, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Text("Create backup")
            }
            OutlinedButton(
                onClick = onRestoreBackup,
                enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = buttonPadding,
            ) {
                OfficerIcon(R.drawable.ic_restore, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Text("Restore backup")
            }
        }
    }
    AccessCard(usage, blocking, onUsage, onBlocking)
    SettingsPanel("Local data", R.drawable.ic_trash) {
        Text("ScreenOfficer stores usage history on this device.", style = MaterialTheme.typography.bodyMedium)
        if (hasRules) {
            OutlinedButton(onClick = onClearLimits, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Clear all limits")
            }
        }
        OutlinedButton(
            onClick = onClearData,
            enabled = enabled,
            modifier = Modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) { Text("Clear ScreenOfficer data") }
    }
}

@Composable
private fun ChoiceChip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        enabled = enabled,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = if (selected) { { OfficerIcon(R.drawable.ic_check, size = 18.dp) } } else null,
        modifier = Modifier.heightIn(min = 48.dp),
    )
}

@Composable
internal fun AccessCard(usage: Boolean, blocking: Boolean, onUsage: () -> Unit, onBlocking: () -> Unit, showAll: Boolean = true) {
    SettingsPanel(if (showAll) "Permissions" else "Finish setup", R.drawable.ic_check) {
        if (showAll || !usage) {
            PermissionRow("Usage Access", usage, if (usage) "Manage Usage Access" else "Enable Usage Access", onUsage)
        }
        if (showAll || !blocking) {
            PermissionRow("App blocking", blocking, if (blocking) "Manage blocking service" else "Set up app blocking", onBlocking)
        }
    }
}

@Composable
private fun PermissionRow(title: String, ready: Boolean, action: String, onClick: () -> Unit) {
    Column {
        Text("$title · ${if (ready) "On" else "Off"}", style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(action) }
    }
}

@Composable
private fun SettingsPanel(title: String, @DrawableRes icon: Int, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OfficerIcon(icon, size = 20.dp)
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            content()
        }
    }
}
