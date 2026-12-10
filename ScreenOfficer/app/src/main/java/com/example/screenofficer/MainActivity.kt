package com.example.screenofficer

import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.screenofficer.ui.theme.MidnightColors
import com.example.screenofficer.ui.theme.SunsetColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private data class SavedRules(val apps: List<AppRule>, val categories: List<CategoryRule>)
private enum class Screen(val title: String, val icon: Int? = null) {
    LIMITS("Limits", R.drawable.ic_limits),
    WEEKDAYS("Weekdays", R.drawable.ic_calendar),
    HISTORY("History", R.drawable.ic_history),
    SETTINGS("Settings", R.drawable.ic_settings),
    PICKER("Choose apps"),
    CATEGORY_MEMBERS("Category apps"),
    EDIT("Edit limit"),
}

private data class Confirmation(val title: String, val message: String, val label: String, val onConfirm: () -> Unit)
private data class HardChallenge(val protection: HardProtection, val onApprove: (HardChangeApproval) -> Unit)
private class Notice(val message: String, val autoDismiss: Boolean)

private const val LIMIT_ERROR = "Enter a whole number from 1 to 1440."
private const val REMINDER_ERROR = "Enter a reminder message."
private const val CONFIRMATION_TIMEOUT_MS = 4_000L

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val store = remember { RuleStore(applicationContext) }
            var settings by remember { mutableStateOf(store.settings()) }
            val systemDark = isSystemInDarkTheme()
            val dark = settings.theme.darkMode ?: systemDark
            LaunchedEffect(dark) {
                val transparent = android.graphics.Color.TRANSPARENT
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(transparent, transparent) { dark },
                    navigationBarStyle = SystemBarStyle.auto(transparent, transparent) { dark },
                )
            }
            OfficerTheme(settings.theme, dark) {
                ScreenOfficerApp(lifecycle, store, settings, onSettingsChanged = { settings = it })
            }
        }
    }
}

@Composable
private fun OfficerTheme(theme: ThemeMode, dark: Boolean, content: @Composable () -> Unit) {
    val colors = when {
        theme == ThemeMode.MIDNIGHT -> MidnightColors
        theme == ThemeMode.SUNSET -> SunsetColors
        dark -> darkColorScheme(
            primary = Color(0xFF9BD5C4), onPrimary = Color(0xFF00382E),
            primaryContainer = Color(0xFF1F3B32), onPrimaryContainer = Color(0xFFFFFCF5),
            secondaryContainer = Color(0xFF3A2F1E), onSecondaryContainer = Color(0xFFF5DCA6),
            background = Color(0xFF121814), surface = Color(0xFF121814),
            onBackground = Color(0xFFFFFCF5), onSurface = Color(0xFFFFFCF5),
            surfaceVariant = Color(0xFF24372E), onSurfaceVariant = Color(0xFFC7D5CC),
            surfaceContainer = Color(0xFF1C2721), surfaceContainerHigh = Color(0xFF24342C),
            outline = Color(0xFF81958A), outlineVariant = Color(0xFF394D42),
        )
        else -> lightColorScheme(
            primary = Color(0xFF145E52), onPrimary = Color.White,
            primaryContainer = Color(0xFFDDEFE5), onPrimaryContainer = Color(0xFF163D36),
            secondaryContainer = Color(0xFFF5DCA6), onSecondaryContainer = Color(0xFF163D36),
            background = Color(0xFFFFFCF5), surface = Color(0xFFFFFCF5),
            onBackground = Color(0xFF163D36), onSurface = Color(0xFF163D36),
            surfaceVariant = Color(0xFFE6EFE7), onSurfaceVariant = Color(0xFF4C6159),
            surfaceContainer = Color(0xFFF4F4E9), surfaceContainerHigh = Color(0xFFEBEDE2),
            outline = Color(0xFF74867B), outlineVariant = Color(0xFFCFDACF),
        )
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ScreenOfficerApp(
    lifecycle: Lifecycle,
    store: RuleStore,
    settings: OfficerSettings,
    onSettingsChanged: (OfficerSettings) -> Unit,
) {
    val context = LocalContext.current
    val repository = remember { UsageRepository(context.applicationContext) }
    val backups = remember { BackupFiles(context.contentResolver, store, repository) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val accessibility = LocalAccessibilityManager.current
    var resumed by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var refreshVersion by remember { mutableIntStateOf(0) }
    var catalogVersion by remember { mutableIntStateOf(0) }
    var rules by remember { mutableStateOf(emptyList<AppRule>()) }
    var categoryRules by remember { mutableStateOf(emptyList<CategoryRule>()) }
    var apps by remember { mutableStateOf(emptyList<TrackedApp>()) }
    var appsLoading by remember { mutableStateOf(true) }
    var appsError by remember { mutableStateOf<String?>(null) }
    var snapshot by remember { mutableStateOf<UsageSnapshot?>(null) }
    var usageAllowed by remember { mutableStateOf(false) }
    var serviceConnected by remember { mutableStateOf(false) }
    var screen by rememberSaveable { mutableStateOf(Screen.LIMITS) }
    var selectedWeekday by rememberSaveable { mutableStateOf(Weekday.today()) }
    var weekdayRuleId by rememberSaveable { mutableStateOf<String?>(null) }
    var editBackScreen by rememberSaveable { mutableStateOf(Screen.LIMITS) }
    var draftTargetId by rememberSaveable { mutableStateOf("") }
    var selectedLabel by rememberSaveable { mutableStateOf("") }
    var selectedCategoryRule by rememberSaveable { mutableStateOf<String?>(null) }
    var draftApps by rememberSaveable { mutableStateOf(linkedMapOf<String, String>()) }
    var draftLimit by rememberSaveable { mutableStateOf("30") }
    var draftMessage by rememberSaveable { mutableStateOf(DEFAULT_MESSAGE) }
    var draftMode by rememberSaveable { mutableStateOf(BlockMode.SOFT.name) }
    var draftEnabled by rememberSaveable { mutableStateOf(true) }
    var draftLegacyDay by rememberSaveable { mutableStateOf<Weekday?>(null) }
    var draftDays by rememberSaveable { mutableStateOf(Weekday.entries.toSet()) }
    var draftWeekdayLimits by rememberSaveable { mutableStateOf(emptyMap<Weekday, Int>()) }
    var durationPickerOpen by rememberSaveable { mutableStateOf(false) }
    var validation by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var categoryFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var appSelection by rememberSaveable { mutableStateOf(linkedMapOf<String, String>()) }
    var categoryMembers by rememberSaveable { mutableStateOf(emptySet<String>()) }
    var categorySearch by rememberSaveable { mutableStateOf("") }
    var historyDate by rememberSaveable { mutableStateOf<Int?>(null) }
    var history by remember { mutableStateOf<DailyUsage?>(null) }
    var weeklyHistory by remember { mutableStateOf<WeeklyUsage?>(null) }
    var historyEarliestDay by remember { mutableLongStateOf(localDayStart(System.currentTimeMillis())) }
    var notice by remember { mutableStateOf<Notice?>(null) }
    var titleIconTaps by rememberSaveable { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var backupOptionsOpen by rememberSaveable { mutableStateOf(false) }
    var backupSectionNames by rememberSaveable { mutableStateOf(BackupSection.entries.map { it.name }) }
    var permissionDialog by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }
    var hardChallenge by remember { mutableStateOf<HardChallenge?>(null) }
    var hardText by remember { mutableStateOf("") }

    fun showNotice(message: String?, autoDismiss: Boolean = false) {
        notice = message?.takeIf { it.isNotBlank() }?.let { Notice(it, autoDismiss) }
    }

    LaunchedEffect(notice, accessibility) {
        val displayed = notice?.takeIf { it.autoDismiss } ?: return@LaunchedEffect
        val duration = accessibility?.calculateRecommendedTimeoutMillis(
            CONFIRMATION_TIMEOUT_MS, containsText = true,
        ) ?: CONFIRMATION_TIMEOUT_MS
        delay(duration)
        if (notice === displayed) notice = null
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(store) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshVersion++ }
        store.preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { store.preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(resumed, refreshVersion, apps) {
        if (!resumed) return@LaunchedEffect
        do {
            try {
                val result = withContext(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    val currentRules = store.allRules()
                    val currentCategories = store.allCategoryRules()
                    val day = Weekday.today(now)
                    val trackedPackages = currentRules.filter { it.appliesOn(day) }.flatMap { it.packages }.toSet() +
                        currentCategories.filter { it.appliesOn(day) }.flatMap { it.asTarget(apps).packages }
                    Triple(SavedRules(currentRules, currentCategories), repository.hasAccess(), repository.snapshot(trackedPackages, now))
                }
                rules = result.first.apps
                categoryRules = result.first.categories
                usageAllowed = result.second
                snapshot = result.third
                serviceConnected = AppBlockingService.connected
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                snapshot = null
                usageAllowed = false
                serviceConnected = AppBlockingService.connected
            }
            delay(3_000)
        } while (resumed)
    }
    LaunchedEffect(resumed) {
        if (!resumed) return@LaunchedEffect
        var retryPartialDays = true
        while (true) {
            withContext(Dispatchers.IO) { repository.recordHistory(retryPartialDays = retryPartialDays) }
            retryPartialDays = false
            delay(60_000)
        }
    }
    LaunchedEffect(resumed, catalogVersion) {
        if (!resumed) return@LaunchedEffect
        appsLoading = true
        appsError = null
        try {
            apps = withContext(Dispatchers.IO) { AppCatalog(context.applicationContext, store).loadApps() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            appsError = "Installed apps could not be loaded. Return to this screen to try again."
        } finally {
            appsLoading = false
        }
    }

    val today = localDayStart(snapshot?.checkedAtMs ?: System.currentTimeMillis())
    val todayWeekday = Weekday.today(today)
    val historyDay = historyDate?.let(::historyDateStart) ?: today
    LaunchedEffect(resumed, screen, historyDay, refreshVersion, usageAllowed) {
        if (!resumed || screen != Screen.HISTORY) return@LaunchedEffect
        while (true) {
            val (day, week, earliest) = withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                Triple(
                    repository.history(historyDay, now),
                    repository.weeklyHistory(historyDay, now),
                    repository.earliestHistoryDay(now),
                )
            }
            history = day
            weeklyHistory = week
            historyEarliestDay = earliest
            delay(15_000)
        }
    }

    fun editRule(rule: AppRule, category: AppCategoryPreset? = null) {
        editBackScreen = screen
        draftTargetId = rule.packageName
        selectedCategoryRule = category?.name
        selectedLabel = rule.label
        draftApps = LinkedHashMap(rule.sharedApps)
        draftLimit = rule.limitMinutes.toString()
        draftMessage = rule.message
        draftMode = rule.mode.name
        draftEnabled = rule.enabled
        draftLegacyDay = rule.weekday
        draftDays = rule.days
        draftWeekdayLimits = rule.weekdayLimits
        durationPickerOpen = false
        validation = false
        notice = null
        keyboard?.hide()
        screen = Screen.EDIT
    }

    fun openPicker() {
        search = ""
        categoryFilter = null
        appSelection = linkedMapOf()
        notice = null
        screen = Screen.PICKER
    }

    fun editCategory(category: AppCategoryPreset) {
        val matching = categoryRules.filter { it.category == category }
        val rule = matching.firstOrNull { it.weekday == null } ?: matching.singleOrNull() ?: CategoryRule(category)
        editRule(rule.asAppRule(), category)
    }

    fun editSelection() {
        if (appSelection.isEmpty()) return
        val matching = rules.filter { it.packages == appSelection.keys }
        val existing = matching.firstOrNull { it.weekday == null } ?: matching.singleOrNull()
        val rule = existing ?: if (appSelection.size == 1) {
            val (packageName, label) = appSelection.entries.single()
            AppRule(packageName, label)
        } else {
            AppRule("group.${UUID.randomUUID()}", "Shared limit", sharedApps = appSelection)
        }
        editRule(rule)
    }

    fun changeRule(
        action: (HardChangeApproval?) -> Unit,
        success: String,
        destination: Screen = screen,
        afterSaved: () -> Unit = {},
        approval: HardChangeApproval? = null,
        failure: String = "Your change could not be saved. Please try again.",
    ) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                val (updated, updatedSettings) = withContext(Dispatchers.IO) {
                    action(approval)
                    SavedRules(store.allRules(), store.allCategoryRules()) to store.settings()
                }
                rules = updated.apps
                categoryRules = updated.categories
                onSettingsChanged(updatedSettings)
                afterSaved()
                refreshVersion++
                showNotice(success, autoDismiss = true)
                keyboard?.hide()
                screen = destination
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (required: HardChangeRequired) {
                hardText = ""
                hardChallenge = HardChallenge(required.protection) { accepted ->
                    changeRule(action, success, destination, afterSaved, accepted, failure)
                }
            } catch (locked: HardChangeLocked) {
                showNotice(locked.message)
            } catch (_: Exception) {
                showNotice(failure)
            } finally {
                saving = false
            }
        }
    }

    val createBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null && !saving) {
            saving = true
            notice = null
            val sections = BackupSection.entries.filter { it.name in backupSectionNames }.toSet()
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { backups.create(uri, sections) }
                    showNotice("Backup saved.", autoDismiss = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    showNotice("Couldn't save the backup. Choose a writable location and try again.")
                } finally {
                    saving = false
                }
            }
        }
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !saving) {
            saving = true
            notice = null
            scope.launch {
                try {
                    val backup = withContext(Dispatchers.IO) { backups.read(uri) }
                    val effects = buildList {
                        if (BackupSection.LIMITS in backup.sections) add("Replace your saved limits.")
                        if (BackupSection.SETTINGS in backup.sections) add("Replace your app settings.")
                        if (BackupSection.HISTORY in backup.sections) add("Merge usage history by date.")
                    }
                    confirmation = Confirmation(
                        "Restore backup?",
                        effects.joinToString(" "),
                        "Restore backup",
                    ) {
                        changeRule(
                            { backups.restore(backup, it) },
                            "Backup restored.",
                            afterSaved = {
                                catalogVersion++
                                if (BackupSection.HISTORY in backup.sections) {
                                    history = null
                                    historyDate = null
                                }
                            },
                            failure = "Couldn't restore the backup.",
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (invalid: BackupReadException) {
                    showNotice(invalid.message)
                } catch (_: Exception) {
                    showNotice("Couldn't open the selected backup. Try choosing the file again.")
                } finally {
                    saving = false
                }
            }
        }
    }

    fun goBack() {
        if (saving) return
        keyboard?.hide()
        notice = null
        screen = when {
            screen == Screen.EDIT -> editBackScreen
            screen == Screen.CATEGORY_MEMBERS -> Screen.PICKER
            else -> Screen.LIMITS
        }
    }
    BackHandler(screen != Screen.LIMITS, onBack = ::goBack)

    fun saveRule(rule: AppRule, category: AppCategoryPreset?, approval: HardChangeApproval?) {
        if (category == null) {
            store.save(rule, approval = approval)
        } else {
            store.save(
                CategoryRule(
                    category, rule.limitMinutes, rule.message, rule.mode, rule.enabled,
                    weekdayLimits = rule.weekdayLimits, weekday = rule.weekday,
                    scheduledDays = rule.scheduledDays, label = rule.label,
                ),
                approval = approval,
            )
        }
    }

    fun removeRule(rule: AppRule) {
        val category = categoryRules.firstOrNull { it.id == rule.id }?.category
        val remove = {
            changeRule(
                action = { approval ->
                    if (category == null) store.remove(rule.id, approval = approval)
                    else store.removeCategory(category, approval = approval, weekday = rule.weekday)
                },
                success = "Limit cleared.",
            )
        }
        if (rule.enabled && rule.mode == BlockMode.HARD) remove()
        else confirmation = Confirmation(
            "Clear ${rule.label} limit?",
            "Remove this limit from its scheduled days.",
            "Clear limit", remove,
        )
    }

    fun resetRule(target: LimitTarget) {
        val rule = target.rule
        val reset = {
            changeRule(
                action = {
                    val current = repository.snapshot(target.packages)
                    check(current.available) { "Usage is unavailable." }
                    val raw = target.usedMs(current.usageMs)
                    store.resetUsage(rule.id, raw, snapshotDayStart = current.dayStartMs, approval = it)
                },
                success = "${rule.label} usage reset.",
            )
        }
        if (rule.enabled && rule.mode == BlockMode.HARD) reset()
        else confirmation = Confirmation(
            "Reset today's usage?",
            "${rule.label} gets its full allowance again today. Recorded usage stays visible in History.",
            "Reset usage",
            reset,
        )
    }

    val draftMinutes = draftLimit.trim().toIntOrNull()?.takeIf { it in 1..1440 }
    val invalidLimit = validation && draftMinutes == null
    val invalidReminder = validation && draftMessage.isBlank()
    val invalidDays = validation && draftDays.isEmpty()
    val invalidName = validation && selectedLabel.isBlank()

    fun saveDraft() {
        validation = true
        keyboard?.hide()
        if (draftMinutes == null || draftMessage.isBlank() || draftDays.isEmpty() || selectedLabel.isBlank()) return
        val mode = BlockMode.valueOf(draftMode)
        val category = selectedCategoryRule?.let(AppCategoryPreset::valueOf)
        val rule = AppRule(
            draftTargetId, selectedLabel.trim(), draftMinutes, draftMessage.trim(),
            mode, draftEnabled, draftApps,
            weekdayLimits = draftWeekdayLimits.filterKeys { it in draftDays },
            weekday = draftLegacyDay, scheduledDays = draftDays,
        )
        val message = if (category != null || draftApps.isNotEmpty()) {
            "Shared limit saved for ${rule.label}."
        } else {
            "Limit saved for ${rule.label}."
        }
        val destination = if (editBackScreen == Screen.PICKER) Screen.LIMITS else editBackScreen
        changeRule({ saveRule(rule, category, it) }, message, destination)
    }

    val limitTargets = rules.map { LimitTarget(it) } + categoryRules.map { it.asTarget(apps) }
    val todayTargets = limitTargets.filter { it.rule.appliesOn(todayWeekday) }
    val weekdayTargets = limitTargets.filter { it.rule.appliesOn(selectedWeekday) }

    fun setWeekdayTime(rule: AppRule, minutes: Int?) {
        val day = selectedWeekday
        val duration = minutes?.takeUnless { it == rule.limitMinutes }
        val times = if (duration == null) rule.weekdayLimits - day else rule.weekdayLimits + (day to duration)
        val category = categoryRules.firstOrNull { it.id == rule.id }?.category
        changeRule(
            { saveRule(rule.copy(weekdayLimits = times), category, it) },
            "Saved ${day.title} time for ${rule.label}.",
        )
    }

    fun openCategoryMembers(category: AppCategoryPreset) {
        categoryMembers = store.categoryMembers(category)
        categorySearch = ""
        screen = Screen.CATEGORY_MEMBERS
    }

    fun saveCategoryMembers() {
        val category = categoryFilter?.let(AppCategoryPreset::valueOf) ?: return
        val members = categoryMembers
        changeRule(
            { store.saveCategoryMembers(category, members, approval = it) },
            "${category.title} apps saved.",
            Screen.PICKER,
            afterSaved = { catalogVersion++ },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        modifier = Modifier.imePadding(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).statusBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (screen.icon == null) {
                    IconButton(onClick = ::goBack, enabled = !saving) { OfficerIcon(R.drawable.ic_back, "Back") }
                } else {
                    val artwork = painterResource(R.drawable.icon)
                    val iconModifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                    if (settings.extraThemesUnlocked) {
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            Image(artwork, null, iconModifier)
                        }
                    } else {
                        IconButton(
                            enabled = !saving,
                            onClick = {
                                titleIconTaps++
                                if (titleIconTaps == 10) {
                                    titleIconTaps = 0
                                    changeRule(
                                        action = { store.saveSettings(store.settings().copy(extraThemesUnlocked = true), approval = it) },
                                        success = "Extra themes unlocked. Find Midnight and Sunset under Settings, Appearance.",
                                    )
                                }
                            },
                        ) { Image(artwork, "ScreenOfficer icon", iconModifier) }
                    }
                }
                Text("ScreenOfficer", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
        },
        bottomBar = {
            if (screen.icon != null) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    Screen.entries.forEach { tab ->
                        tab.icon?.let { icon ->
                            NavigationBarItem(
                                selected = screen == tab,
                                onClick = {
                                    notice = null
                                    screen = tab
                                },
                                enabled = !saving,
                                icon = { OfficerIcon(icon) },
                                label = { Text(tab.title) },
                                colors = NavigationBarItemDefaults.colors(selectedTextColor = MaterialTheme.colorScheme.onSurface),
                            )
                        }
                    }
                }
            } else {
                val picking = screen == Screen.PICKER
                val managingCategory = screen == Screen.CATEGORY_MEMBERS
                Surface(tonalElevation = 3.dp) {
                    Button(
                        onClick = when {
                            picking -> ::editSelection
                            managingCategory -> ::saveCategoryMembers
                            else -> ::saveDraft
                        },
                        enabled = !saving && (!picking || appSelection.isNotEmpty()),
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 12.dp).heightIn(min = 52.dp),
                    ) {
                        val action = if (picking) {
                            when (appSelection.size) {
                                0 -> "Continue"
                                1 -> "Continue with 1 app"
                                else -> "Continue with ${appSelection.size} apps"
                            }
                        } else if (saving) "Saving…" else if (managingCategory) "Save category" else "Save limit"
                        Text(action)
                    }
                }
            }
        },
    ) { padding ->
        key(screen) {
            val scroll = rememberScrollState()
            LaunchedEffect(notice) {
                if (notice != null) scroll.animateScrollTo(0)
            }
            Column(
                Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                    .semantics { paneTitle = screen.title }
                    .verticalScroll(scroll)
                    .padding(horizontal = if (screen == Screen.WEEKDAYS) 12.dp else 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                notice?.let {
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(16.dp)) {
                        Text(it.message, Modifier.fillMaxWidth().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite })
                    }
                }
                when (screen) {
                    Screen.PICKER -> {
                        Heading(Screen.PICKER.title, "Select apps to share one limit.")
                        if (!usageAllowed) {
                            OutlinedButton(onClick = { permissionDialog = "usage" }) {
                                OfficerIcon(R.drawable.ic_clock)
                                Spacer(Modifier.width(8.dp))
                                Text("Enable Usage Access")
                            }
                        }
                        Text("Browse by category", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilterChip(
                                selected = categoryFilter == null,
                                onClick = { categoryFilter = null },
                                label = { Text("All apps") },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                            AppCategoryPreset.entries.forEach { category ->
                                FilterChip(
                                    selected = categoryFilter == category.name,
                                    onClick = { categoryFilter = category.name },
                                    label = { Text(category.title) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                        val selectedCategory = categoryFilter?.let { AppCategoryPreset.valueOf(it) }
                        selectedCategory?.let { category ->
                            Button(
                                onClick = { editCategory(category) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            ) { Text("Limit all ${category.title.lowercase()} apps together") }
                            OutlinedButton(
                                onClick = { openCategoryMembers(category) },
                                enabled = !saving,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) { Text("Manage ${category.title.lowercase()} apps") }
                        }
                        OutlinedTextField(
                            value = search, onValueChange = { search = it }, label = { Text("Search apps") },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                            leadingIcon = { OfficerIcon(R.drawable.ic_search) },
                        )
                        if (appsLoading) Text("Loading installed apps…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        appsError?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
                        val matching = apps.filter {
                            (selectedCategory == null || selectedCategory in it.categories) &&
                                (it.label.contains(search, true) || it.packageName.contains(search, true))
                        }
                        if (!appsLoading && appsError == null && matching.isEmpty()) {
                            Text(if (search.isBlank() && selectedCategory == null) "No eligible apps are installed." else "No matching installed apps.")
                        }
                        matching.forEach { app ->
                            AppSelectionRow(app, checked = app.packageName in appSelection, onCheckedChange = { checked ->
                                appSelection = LinkedHashMap(appSelection).apply {
                                    if (checked) put(app.packageName, app.label) else remove(app.packageName)
                                }
                            })
                        }
                    }
                    Screen.CATEGORY_MEMBERS -> {
                        val category = categoryFilter?.let(AppCategoryPreset::valueOf)
                        if (category != null) {
                            Heading("${category.title} apps", "Choose additional apps to include in this category.")
                            OutlinedTextField(
                                value = categorySearch, onValueChange = { categorySearch = it },
                                label = { Text("Search apps") }, singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                leadingIcon = { OfficerIcon(R.drawable.ic_search) },
                            )
                            if (appsLoading) Text("Loading installed apps…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            appsError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            val unlisted = categoryMembers - apps.map { it.packageName }.toSet()
                            val matching = (apps + unlisted.sorted().map { TrackedApp(it, it) }).filter {
                                it.label.contains(categorySearch, true) || it.packageName.contains(categorySearch, true)
                            }
                            if (!appsLoading && appsError == null && matching.isEmpty()) Text("No matching installed apps.")
                            matching.forEach { app ->
                                val builtIn = category in app.builtInCategories
                                AppSelectionRow(
                                    app,
                                    checked = builtIn || app.packageName in categoryMembers,
                                    enabled = !builtIn && !saving,
                                    detail = if (builtIn) "Included by default" else null,
                                    onCheckedChange = { checked ->
                                        categoryMembers = if (checked) categoryMembers + app.packageName
                                            else categoryMembers - app.packageName
                                    },
                                )
                            }
                        }
                    }
                    Screen.EDIT -> {
                        val category = selectedCategoryRule?.let { AppCategoryPreset.valueOf(it) }
                        val limitField = remember { BringIntoViewRequester() }
                        val reminderField = remember { BringIntoViewRequester() }
                        val daysField = remember { BringIntoViewRequester() }
                        val nameField = remember { BringIntoViewRequester() }
                        LaunchedEffect(invalidName, invalidLimit, invalidDays, invalidReminder) {
                            when {
                                invalidName -> nameField.bringIntoView()
                                invalidLimit -> limitField.bringIntoView()
                                invalidDays -> daysField.bringIntoView()
                                invalidReminder -> reminderField.bringIntoView()
                            }
                        }
                        val shared = category != null || draftApps.isNotEmpty()
                        Heading(
                            if (shared) "Shared limit" else "App limit",
                            when {
                                category != null -> "All ${category.title.lowercase()} apps share this allowance."
                                draftApps.isNotEmpty() -> draftApps.values.joinToString(", ")
                                else -> selectedLabel
                            },
                        )
                        if (shared) {
                            OutlinedTextField(
                                value = selectedLabel,
                                onValueChange = { selectedLabel = it.take(80) },
                                label = { Text("Limit name") },
                                singleLine = true,
                                isError = invalidName,
                                supportingText = if (invalidName) ({ Text("Enter a name for the shared limit.") }) else null,
                                modifier = Modifier.fillMaxWidth().bringIntoViewRequester(nameField),
                            )
                        }
                        OutlinedTextField(
                            value = draftLimit,
                            onValueChange = { draftLimit = it },
                            label = { Text("Daily limit in minutes") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            isError = invalidLimit,
                            modifier = Modifier.fillMaxWidth().bringIntoViewRequester(limitField)
                                .semantics { if (invalidLimit) error(LIMIT_ERROR) },
                            supportingText = {
                                if (invalidLimit) {
                                    Text(LIMIT_ERROR, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                                }
                            },
                        )
                        OutlinedButton(
                            onClick = {
                                keyboard?.hide()
                                durationPickerOpen = true
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            OfficerIcon(R.drawable.ic_clock, size = 18.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Open time picker")
                        }
                        Box(Modifier.bringIntoViewRequester(daysField)) {
                            ScheduledDaysEditor(draftDays, invalidDays) { draftDays = it }
                        }
                        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("When the limit is reached", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            ModeChoice("Soft block", settings.softExtension.summary, R.drawable.ic_clock, draftMode == BlockMode.SOFT.name) { draftMode = BlockMode.SOFT.name }
                            ModeChoice("Hard block", "Blocks access after the limit.", R.drawable.ic_lock, draftMode == BlockMode.HARD.name) { draftMode = BlockMode.HARD.name }
                        }
                        OutlinedTextField(
                            value = draftMessage, onValueChange = { draftMessage = it.take(120) },
                            modifier = Modifier.fillMaxWidth().bringIntoViewRequester(reminderField)
                                .semantics { if (invalidReminder) error(REMINDER_ERROR) },
                            label = { Text("Your reminder message") }, minLines = 2, maxLines = 4,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                            isError = invalidReminder,
                            supportingText = {
                                if (invalidReminder) {
                                    Text(REMINDER_ERROR, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                                } else {
                                    Text("${draftMessage.length}/120 characters")
                                }
                            },
                        )
                    }
                    Screen.HISTORY -> UsageHistory(
                        dayStart = historyDay,
                        today = today,
                        earliestDay = historyEarliestDay,
                        history = history?.takeIf { it.dayStartMs == historyDay },
                        weekly = weeklyHistory,
                        usageAllowed = usageAllowed,
                        onDayChange = { historyDate = it.takeUnless { day -> day == today }?.let(::historyDateKey) },
                        onEnableUsage = { permissionDialog = "usage" },
                    )
                    Screen.LIMITS -> {
                        Heading("Daily limits")
                        if (!usageAllowed || !serviceConnected) {
                            AccessCard(
                                usageAllowed, serviceConnected,
                                onUsage = { permissionDialog = "usage" },
                                onBlocking = { permissionDialog = "blocking" },
                                showAll = false,
                            )
                        }
                        AddLimitButton("Add a limit", enabled = !saving, onClick = ::openPicker)
                        if (limitTargets.isEmpty()) {
                            LimitsEmptyState()
                        } else if (todayTargets.isEmpty()) {
                            Text("No limits scheduled for today.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            snapshot?.error?.takeIf { usageAllowed }?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            todayTargets.forEach { target ->
                                key(target.rule.id) {
                                    val rule = target.rule
                                    val category = categoryRules.firstOrNull { it.id == rule.id }?.category
                                    val current = snapshot?.takeIf {
                                        it.available && usageAllowed && target.packages.isNotEmpty() &&
                                            it.usageMs.keys.containsAll(target.packages)
                                    }
                                    val used = current?.let { target.usedMs(it.usageMs, store.usageOffset(rule.id, it.checkedAtMs)) }
                                    val checkedAt = snapshot?.checkedAtMs ?: System.currentTimeMillis()
                                    val extraMinutes = if (rule.mode == BlockMode.SOFT) {
                                        store.snoozeAddedMinutes(rule.id, checkedAt)
                                    } else {
                                        0L
                                    }
                                    RuleCard(
                                        rule, todayWeekday, used, extraMinutes,
                                        snoozeThresholdMs = if (rule.mode == BlockMode.SOFT) {
                                            store.snoozeThreshold(rule.id, checkedAt)
                                        } else null,
                                        members = if (category != null) "All ${category.title.lowercase()} apps"
                                            else rule.sharedApps.values.takeIf { it.isNotEmpty() }?.joinToString(", "),
                                        onEdit = { editRule(rule, category) },
                                        onToggle = {
                                            changeRule(
                                                { saveRule(rule.copy(enabled = !rule.enabled), category, it) },
                                                if (rule.enabled) "${rule.label} limit paused." else "${rule.label} limit resumed.",
                                            )
                                        },
                                        onReset = { resetRule(target) },
                                        onClear = { removeRule(rule) },
                                        enabled = !saving,
                                    )
                                }
                            }
                        }
                    }
                    Screen.WEEKDAYS -> {
                        Heading("Weekday schedule")
                        WeekdaySchedulePicker(selectedWeekday, enabled = !saving) { day ->
                            selectedWeekday = day
                            notice = null
                        }
                        Text(
                            selectedWeekday.title, Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                        )
                        if (weekdayTargets.isEmpty()) {
                            Text("No limits scheduled.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            weekdayTargets.forEach { target ->
                                val rule = target.rule
                                val category = categoryRules.firstOrNull { it.id == rule.id }?.category
                                WeekdayLimitRow(
                                    rule, selectedWeekday, enabled = !saving,
                                    onEditSchedule = { editRule(rule, category) },
                                ) {
                                    weekdayRuleId = rule.id
                                }
                            }
                        }
                    }
                    Screen.SETTINGS -> {
                        OfficerSettingsScreen(
                            settings = settings,
                            onThemeChange = { theme ->
                                changeRule({ store.saveSettings(settings.copy(theme = theme), approval = it) }, "")
                            },
                            onSoftExtensionChange = { extension ->
                                changeRule({ store.saveSettings(settings.copy(softExtension = extension), approval = it) }, "")
                            },
                            onHardProtectionChange = { protection ->
                                changeRule({ store.saveSettings(settings.copy(hardProtection = protection), approval = it) }, "")
                            },
                            usage = usageAllowed,
                            blocking = serviceConnected,
                            onUsage = { permissionDialog = "usage" },
                            onBlocking = { permissionDialog = "blocking" },
                            onOpenTalkBack = {
                                try {
                                    PermissionAccess.openAccessibilitySettings(context)
                                } catch (_: Exception) {
                                    showNotice("Open Android Settings, then choose Accessibility and TalkBack.")
                                }
                            },
                            onCreateBackup = {
                                backupSectionNames = BackupSection.entries.map { it.name }
                                backupOptionsOpen = true
                            },
                            onRestoreBackup = { openBackup.launch(arrayOf("*/*")) },
                            hasRules = limitTargets.isNotEmpty(),
                            enabled = !saving,
                            onClearLimits = {
                                confirmation = Confirmation(
                                    "Clear all limits?", "Remove all limits, schedules and extensions.", "Clear all limits",
                                ) {
                                    changeRule({ store.clear(approval = it) }, "All limits cleared.")
                                }
                            },
                            onClearData = {
                                confirmation = Confirmation(
                                    "Clear ScreenOfficer data?",
                                    "Erase saved limits, settings and local history. Android keeps its usage records and permission settings.",
                                    "Clear data",
                                ) {
                                    changeRule(
                                        action = {
                                            store.clear(approval = it, resetSettings = true)
                                            repository.clearHistory()
                                            BlockedUsageStore(context.applicationContext).clear()
                                        },
                                        success = "ScreenOfficer data cleared.",
                                        afterSaved = {
                                            history = null
                                            historyDate = null
                                            catalogVersion++
                                            draftTargetId = ""
                                            selectedLabel = ""
                                            selectedCategoryRule = null
                                            draftApps = linkedMapOf()
                                            draftLimit = "30"
                                            draftMessage = DEFAULT_MESSAGE
                                            draftMode = BlockMode.SOFT.name
                                            draftEnabled = true
                                            draftLegacyDay = null
                                            draftDays = Weekday.entries.toSet()
                                            draftWeekdayLimits = emptyMap()
                                            appSelection = linkedMapOf()
                                            search = ""
                                            categoryFilter = null
                                        },
                                    )
                                }
                            },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
    if (backupOptionsOpen) {
        AlertDialog(
            onDismissRequest = { backupOptionsOpen = false },
            icon = { OfficerIcon(R.drawable.ic_backup) },
            title = { Text("What should the backup include?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BackupSection.entries.forEach { section ->
                        val selected = section.name in backupSectionNames
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(selected, role = Role.Checkbox, onValueChange = { checked ->
                                    backupSectionNames = if (checked) backupSectionNames + section.name
                                        else backupSectionNames - section.name
                                }),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Checkbox(selected, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {})
                            Text(section.title)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = backupSectionNames.isNotEmpty(),
                    onClick = {
                        backupOptionsOpen = false
                        val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
                        createBackup.launch("ScreenOfficer-backup-$date.json")
                    },
                ) { Text("Choose file") }
            },
            dismissButton = { TextButton(onClick = { backupOptionsOpen = false }) { Text("Cancel") } },
        )
    }
    if (permissionDialog != null) {
        val usage = permissionDialog == "usage"
        val blockingServiceLabel = stringResource(R.string.blocking_service_label)
        AlertDialog(
            onDismissRequest = { permissionDialog = null },
            title = { Text(if (usage) "Allow usage tracking" else "Set up app blocking") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (usage) {
                        Text("Usage Access lets ScreenOfficer measure app use for daily limits and show recent daily totals in History. Results stay on this device. You can revoke access in Android Settings.")
                    } else {
                        Text("The accessibility service detects the open app so ScreenOfficer can show your blocking card. You can turn it off at any time in Android Settings.")
                        Text("On Samsung, tap Installed apps in Accessibility. On other phones, look under Downloaded apps or in the list of services.")
                        Text("Select $blockingServiceLabel, turn it on, and confirm. Return to ScreenOfficer to check that the service is connected.")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    permissionDialog = null
                    try {
                        if (usage) PermissionAccess.openUsageSettings(context) else PermissionAccess.openAccessibilitySettings(context)
                    } catch (_: Exception) {
                        showNotice(if (usage) {
                            "Open Android Settings to enable Usage Access."
                        } else {
                            "Open Accessibility in Android Settings and select $blockingServiceLabel."
                        })
                    }
                }) { Text(if (usage) "Open Usage Access settings" else "Open Accessibility settings") }
            },
            dismissButton = { TextButton(onClick = { permissionDialog = null }) { Text("Cancel") } },
        )
    }
    confirmation?.let { pending ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(pending.title) },
            text = { Text(pending.message) },
            confirmButton = {
                Button(onClick = {
                    confirmation = null
                    pending.onConfirm()
                }) { Text(pending.label) }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } },
        )
    }
    hardChallenge?.let { pending ->
        val typeUnlock = pending.protection == HardProtection.TYPE_UNLOCK
        AlertDialog(
            onDismissRequest = { hardChallenge = null },
            icon = { OfficerIcon(R.drawable.ic_lock) },
            title = { Text("Change hard block protection?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("This change weakens a hard block or its protection.")
                    if (typeUnlock) {
                        OutlinedTextField(
                            value = hardText,
                            onValueChange = { hardText = it },
                            label = { Text("Type UNLOCK") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !typeUnlock || hardText.trim().equals("UNLOCK", ignoreCase = true),
                    onClick = {
                        hardChallenge = null
                        pending.onApprove(HardChangeApproval(text = hardText))
                        hardText = ""
                    },
                ) { Text("Apply change") }
            },
            dismissButton = { TextButton(onClick = { hardChallenge = null }) { Text("Cancel") } },
        )
    }
    if (screen == Screen.EDIT && durationPickerOpen) {
        LimitDurationDialog(
            "Set daily limit",
            initialMinutes = draftMinutes ?: 30,
            onDismiss = { durationPickerOpen = false },
            onSave = {
                draftLimit = it.toString()
                durationPickerOpen = false
            },
        )
    }
    weekdayTargets.firstOrNull { it.rule.id == weekdayRuleId }?.rule?.let { rule ->
        val day = selectedWeekday
        LimitDurationDialog(
            title = "${day.title} limit",
            initialMinutes = rule.limitFor(day),
            onDismiss = { weekdayRuleId = null },
            onSave = {
                weekdayRuleId = null
                setWeekdayTime(rule, it)
            },
            detail = "${rule.label} · Default ${rule.limitMinutes} min",
            onUseDefault = if (day in rule.weekdayLimits) ({
                weekdayRuleId = null
                setWeekdayTime(rule, null)
            }) else null,
        )
    }
}

@Composable
private fun AppSelectionRow(
    app: TrackedApp,
    checked: Boolean,
    enabled: Boolean = true,
    detail: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        color = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.clearAndSetSemantics {})
            Column(Modifier.weight(1f)) {
                Text(app.label, style = MaterialTheme.typography.titleMedium)
                Text(
                    detail ?: app.categories.takeIf { it.isNotEmpty() }?.joinToString(" · ") { it.title } ?: app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
internal fun Heading(title: String, description: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        if (description != null) Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ModeChoice(title: String, description: String, icon: Int, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().selectable(selected, onClick = onClick, role = Role.RadioButton).semantics(mergeDescendants = true) {},
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp), border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OfficerIcon(icon)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(description, style = MaterialTheme.typography.bodyMedium)
            }
            RadioButton(selected, onClick = null, modifier = Modifier.clearAndSetSemantics {})
        }
    }
}

@Composable
private fun RuleCard(
    rule: AppRule,
    day: Weekday,
    usedMs: Long?,
    extraMinutes: Long,
    snoozeThresholdMs: Long?,
    members: String?,
    onEdit: () -> Unit,
    onToggle: () -> Unit,
    onReset: () -> Unit,
    onClear: () -> Unit,
    enabled: Boolean,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val limit = rule.limitFor(day)
    val allowanceMs = maxOf(limit * 60_000L, snoozeThresholdMs ?: 0L)
    val hard = rule.mode == BlockMode.HARD
    val toggle = if (rule.enabled) "Pause" else "Resume"
    val targetLabel = rule.label
    val reached = rule.enabled && usedMs != null && usedMs >= allowanceMs
    OutlinedCard(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconTile(if (hard) R.drawable.ic_lock else R.drawable.ic_clock)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(rule.label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    members?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Text(
                        "${if (hard) "Hard block" else "Soft block"}${if (!rule.enabled) " · Paused" else ""}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Box {
                    IconButton(onClick = { menuOpen = true }, enabled = enabled) {
                        OfficerIcon(R.drawable.ic_more, "More actions for $targetLabel")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Reset usage") },
                            leadingIcon = { OfficerIcon(R.drawable.ic_history) },
                            enabled = usedMs != null && usedMs > 0L && enabled,
                            onClick = { menuOpen = false; onReset() },
                        )
                        DropdownMenuItem(
                            text = { Text("Clear limit") },
                            leadingIcon = { OfficerIcon(R.drawable.ic_trash) },
                            enabled = enabled,
                            onClick = { menuOpen = false; onClear() },
                        )
                    }
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    if (usedMs == null) "Usage unavailable" else formatUsage(usedMs),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (reached) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    if (extraMinutes > 0) "$limit + $extraMinutes min" else "$limit min limit",
                    modifier = if (extraMinutes > 0) Modifier.clearAndSetSemantics {
                        contentDescription = "$limit minute limit plus $extraMinutes extra minutes"
                    } else Modifier,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            if (usedMs != null) {
                LinearProgressIndicator(
                    progress = { (usedMs.toFloat() / allowanceMs).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(7.dp).semantics { contentDescription = "Daily usage for $targetLabel" },
                    color = if (reached) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
            if (day in rule.weekdayLimits) {
                Text("${day.title} time", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onEdit,
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Edit limit for $targetLabel" },
                ) {
                    OfficerIcon(R.drawable.ic_edit, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Edit")
                }
                FilledTonalButton(
                    onClick = onToggle,
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$toggle limit for $targetLabel" },
                ) {
                    OfficerIcon(if (rule.enabled) R.drawable.ic_pause else R.drawable.ic_play, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(toggle)
                }
            }
        }
    }
}
internal fun formatUsage(millis: Long): String {
    val seconds = millis.coerceAtLeast(0) / 1_000
    return when {
        seconds >= 3600 -> "${seconds / 3600} hr ${seconds / 60 % 60} min"
        seconds >= 60 -> "${seconds / 60} min ${seconds % 60} sec"
        else -> "$seconds sec"
    }
}

