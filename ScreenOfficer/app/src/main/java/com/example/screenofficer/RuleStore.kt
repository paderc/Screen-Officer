package com.example.screenofficer

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

internal data class RuleBackup(
    val apps: List<AppRule>,
    val categories: List<CategoryRule>,
    val settings: OfficerSettings,
    val categoryMembers: Map<AppCategoryPreset, Set<String>>? = null,
)

/** Persists limits, blocking preferences and today’s per-limit state. */
class RuleStore(context: Context) {
    val preferences: SharedPreferences = context.applicationContext
        .getSharedPreferences("screenofficer_rules", Context.MODE_PRIVATE)

    init {
        migrateCategoryCounters()
    }

    fun allRules(): List<AppRule> = synchronized(mutationLock) {
        preferences.all.mapNotNull { (key, value) ->
            if (!key.startsWith(RULE_PREFIX) || value !is String) return@mapNotNull null
            runCatching {
                val (baseId, weekday) = splitScope(key.removePrefix(RULE_PREFIX))
                val json = JSONObject(value)
                val sharedApps = if (json.has("apps")) json.getJSONObject("apps") else null
                AppRule(
                    packageName = baseId,
                    label = json.getString("label"),
                    limitMinutes = json.getInt("limitMinutes"),
                    message = json.getString("message"),
                    mode = BlockMode.valueOf(json.getString("mode")),
                    enabled = json.optBoolean("enabled", true),
                    sharedApps = sharedApps?.let { apps ->
                        apps.keys().asSequence().associateWith(apps::getString)
                    }.orEmpty(),
                    weekdayLimits = json.weekdayLimits(),
                    weekday = weekday,
                    scheduledDays = json.scheduledDays(),
                ).also(::validate)
            }.getOrNull()
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    fun save(rule: AppRule, approval: HardChangeApproval? = null) = synchronized(mutationLock) {
        validate(rule)
        val previous = allRules().find { it.id == rule.id }
        val now = System.currentTimeMillis()
        val day = Weekday.today(now)
        authorizeSave(previous, rule, day, now, approval)
        val editor = preferences.edit().putRule(rule)
        if (previous?.sameAllowance(rule, day) != true) editor.removeSnooze(rule.id)
        if (previous != null && (previous.mode != rule.mode || previous.packages != rule.packages)) {
            editor.removeUsageOffset(rule.id)
        }
        editor.apply()
    }

    fun allCategoryRules(): List<CategoryRule> = synchronized(mutationLock) {
        preferences.all.mapNotNull { (key, value) ->
            if (!key.startsWith(CATEGORY_RULE_PREFIX) || value !is String) return@mapNotNull null
            runCatching {
                val (category, weekday) = splitScope(key.removePrefix(CATEGORY_RULE_PREFIX))
                val preset = AppCategoryPreset.valueOf(category)
                val json = JSONObject(value)
                CategoryRule(
                    category = preset,
                    limitMinutes = json.getInt("limitMinutes"),
                    message = json.getString("message"),
                    mode = BlockMode.valueOf(json.getString("mode")),
                    enabled = json.optBoolean("enabled", true),
                    weekdayLimits = json.weekdayLimits(),
                    weekday = weekday,
                    scheduledDays = json.scheduledDays(),
                    label = json.optString("label", preset.title),
                ).also(::validate)
            }.getOrNull()
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    fun save(rule: CategoryRule, approval: HardChangeApproval? = null) = synchronized(mutationLock) {
        validate(rule)
        val previous = allCategoryRules().find { it.id == rule.id }?.asAppRule()
        val current = rule.asAppRule()
        val now = System.currentTimeMillis()
        val day = Weekday.today(now)
        authorizeSave(previous, current, day, now, approval)
        val editor = preferences.edit().putRule(rule)
        if (previous?.sameAllowance(current, day) != true) editor.removeSnooze(rule.id)
        if (previous != null && previous.mode != rule.mode) editor.removeUsageOffset(rule.id)
        editor.apply()
    }

    fun categoryMembers(category: AppCategoryPreset): Set<String> = synchronized(mutationLock) {
        preferences.getStringSet(CATEGORY_MEMBERS_PREFIX + category.name, null).orEmpty().toSet()
    }

    fun categoryMemberships(): Map<AppCategoryPreset, Set<String>> = synchronized(mutationLock) {
        AppCategoryPreset.entries.associateWith(::categoryMembers).filterValues { it.isNotEmpty() }
    }

    fun saveCategoryMembers(
        category: AppCategoryPreset,
        packages: Set<String>,
        approval: HardChangeApproval? = null,
    ) = synchronized(mutationLock) {
        val previous = categoryMembers(category)
        if (previous == packages) return@synchronized
        val rules = allCategoryRules().filter { it.category == category }
        if (!packages.containsAll(previous)) authorizeHardChanges(rules.map { it.asAppRule() }, approval)
        val editor = preferences.edit().putCategoryMembers(category, packages)
        // The counter and its offsets refer to the set of apps in the category.
        rules.forEach { editor.removeSnooze(it.id).removeUsageOffset(it.id) }
        editor.apply()
    }

    fun remove(id: String, approval: HardChangeApproval? = null) = synchronized(mutationLock) {
        val rule = allRules().find { it.id == id } ?: return@synchronized
        authorizeHardChanges(listOf(rule), approval)
        removeRule(RULE_PREFIX + id, id)
    }

    fun removeCategory(
        category: AppCategoryPreset,
        approval: HardChangeApproval? = null,
        weekday: Weekday? = null,
    ) = synchronized(mutationLock) {
        val id = category.limitId.scopedTo(weekday)
        authorizeHardChanges(listOfNotNull(allCategoryRules().find { it.id == id }?.asAppRule()), approval)
        removeRule(CATEGORY_RULE_PREFIX + category.name.scopedTo(weekday), id)
    }

    private fun removeRule(key: String, id: String) {
        preferences.edit()
            .remove(key)
            .removeSnooze(id)
            .removeUsageOffset(id)
            .remove(HARD_DAY_PREFIX + id)
            .apply()
    }

    /** An extension counts measured app use. */
    fun snooze(
        id: String,
        usedMs: Long,
        mode: BlockMode,
        enabled: Boolean,
        now: Long = System.currentTimeMillis(),
    ): Boolean = synchronized(mutationLock) {
        val extensionMinutes = settings().softExtension.minutes
        val extensionMs = extensionMinutes * 60_000L
        if (mode != BlockMode.SOFT || !enabled || extensionMs == 0L) return@synchronized false
        val rule = findRule(id)
        if (rule?.mode != BlockMode.SOFT || !rule.enabled || !rule.appliesOn(Weekday.today(now))) {
            return@synchronized false
        }
        val baseMs = maxOf(usedMs, snoozeThreshold(id, now) ?: 0L)
        val thresholdMs = baseMs.coerceIn(0L, Long.MAX_VALUE - extensionMs) + extensionMs
        val addedMinutes = snoozeAddedMinutes(id, now) + extensionMinutes
        preferences.edit().putLong(SNOOZE_DAY_PREFIX + id, localDayStart(now))
            .putLong(SNOOZE_USAGE_PREFIX + id, thresholdMs)
            .putLong(SNOOZE_MINUTES_PREFIX + id, addedMinutes)
            .apply()
        true
    }

    fun snoozeThreshold(id: String, now: Long = System.currentTimeMillis()): Long? =
        synchronized(mutationLock) {
            if (preferences.getLong(SNOOZE_DAY_PREFIX + id, Long.MIN_VALUE) != localDayStart(now)) {
                return@synchronized null
            }
            preferences.getLong(SNOOZE_USAGE_PREFIX + id, 0L).takeIf { it > 0L }
        }

    fun snoozeAddedMinutes(id: String, now: Long = System.currentTimeMillis()): Long =
        synchronized(mutationLock) {
            if (snoozeThreshold(id, now) == null) return@synchronized 0L
            // Older versions only recorded the threshold. One extension is known in that case.
            preferences.getLong(SNOOZE_MINUTES_PREFIX + id, settings().softExtension.minutes.toLong())
        }

    /** Resets the limit’s usage counter for today without changing its measured history. */
    fun resetUsage(
        id: String,
        measuredUsageMs: Long,
        snapshotDayStart: Long = localDayStart(System.currentTimeMillis()),
        approval: HardChangeApproval? = null,
    ) = synchronized(mutationLock) {
        val now = System.currentTimeMillis()
        require(snapshotDayStart == localDayStart(now)) { "Today’s usage has changed. Try again." }
        val rule = requireNotNull(findRule(id)) { "This limit was removed." }
        val day = Weekday.today(now)
        require(rule.appliesOn(day)) { "This limit does not apply today." }
        val effectiveRule = rule.effectiveOn(day)
        if (effectiveRule.enabled && effectiveRule.mode == BlockMode.HARD &&
            settings().hardProtection == HardProtection.UNTIL_MIDNIGHT &&
            BlockPolicy.shouldBlock(effectiveRule, measuredUsageMs.coerceAtLeast(0L) - usageOffset(id, now), null)
        ) {
            noteHardLimitReached(effectiveRule, measuredUsageMs, now)
            throw HardChangeLocked()
        }
        authorizeHardChanges(listOf(rule), approval, now)
        preferences.edit()
            .putLong(RESET_DAY_PREFIX + id, snapshotDayStart)
            .putLong(RESET_USAGE_PREFIX + id, measuredUsageMs.coerceAtLeast(0L))
            .removeSnooze(id)
            .apply()
    }

    fun usageOffset(id: String, now: Long = System.currentTimeMillis()): Long =
        synchronized(mutationLock) {
            if (preferences.getLong(RESET_DAY_PREFIX + id, Long.MIN_VALUE) != localDayStart(now)) {
                return@synchronized 0L
            }
            preferences.getLong(RESET_USAGE_PREFIX + id, 0L)
        }

    fun settings(): OfficerSettings = synchronized(mutationLock) {
        val defaults = OfficerSettings()
        OfficerSettings(
            preferences.enumSetting(THEME_KEY, defaults.theme),
            preferences.enumSetting(SOFT_KEY, defaults.softExtension),
            preferences.enumSetting(HARD_KEY, defaults.hardProtection),
            preferences.getBoolean(EXTRA_THEMES_KEY, defaults.extraThemesUnlocked),
        )
    }

    fun saveSettings(settings: OfficerSettings, approval: HardChangeApproval? = null) =
        synchronized(mutationLock) {
            val previous = this.settings()
            if (settings.hardProtection < previous.hardProtection) {
                authorizeHardChanges(allLimits(), approval)
            }
            val editor = preferences.edit().putSettings(settings)
            if (previous.softExtension != settings.softExtension) {
                allLimits().forEach { editor.removeSnooze(it.id) }
            }
            editor.apply()
        }

    internal fun noteHardLimitReached(rule: AppRule, measuredUsageMs: Long, now: Long) =
        synchronized(mutationLock) {
            val dayStart = localDayStart(now)
            if (settings().hardProtection != HardProtection.UNTIL_MIDNIGHT ||
                dayStart != localDayStart(System.currentTimeMillis()) ||
                preferences.getLong(HARD_DAY_PREFIX + rule.id, Long.MIN_VALUE) == dayStart
            ) return@synchronized
            val day = Weekday.today(now)
            val current = findRule(rule.id)?.effectiveOn(day) ?: return@synchronized
            if (current.mode == BlockMode.HARD && current.appliesOn(day) && current == rule &&
                BlockPolicy.shouldBlock(current, measuredUsageMs.coerceAtLeast(0L) - usageOffset(rule.id, now), null)
            ) {
                preferences.edit().putLong(HARD_DAY_PREFIX + rule.id, dayStart).apply()
            }
        }

    fun clear(approval: HardChangeApproval? = null, resetSettings: Boolean = false) =
        synchronized(mutationLock) {
            authorizeHardChanges(allLimits(), approval)
            val editor = preferences.edit()
            if (resetSettings) {
                editor.clear()
            } else {
                preferences.all.keys.filterNot { it in SETTINGS_KEYS || it.startsWith(CATEGORY_MEMBERS_PREFIX) }
                    .forEach(editor::remove)
            }
            check(editor.commit()) { "Could not erase the saved limits." }
        }

    internal fun backupRules(): RuleBackup = synchronized(mutationLock) {
        RuleBackup(allRules(), allCategoryRules(), settings(), categoryMemberships())
    }

    internal fun restoreRules(
        backup: RuleBackup,
        approval: HardChangeApproval? = null,
        restoreHistory: () -> Unit,
    ) = restoreRules(backup, backup.settings, approval, backup.categoryMembers, restoreHistory)

    internal fun restoreRules(
        backup: RuleBackup?,
        settings: OfficerSettings?,
        approval: HardChangeApproval? = null,
        categoryMembers: Map<AppCategoryPreset, Set<String>>? = null,
        restoreHistory: () -> Unit,
    ) = synchronized(mutationLock) {
        if (backup == null && settings == null && categoryMembers == null) return@synchronized restoreHistory()
        val current = allLimits().associateBy { it.id }
        val replacements = if (backup == null) {
            current
        } else {
            backup.apps.forEach(::validate)
            backup.categories.forEach(::validate)
            val rules = backup.apps + backup.categories.map { it.asAppRule() }
            rules.associateBy { it.id }.also {
                require(it.size == rules.size) { "This backup contains duplicate limits." }
            }
        }
        val now = System.currentTimeMillis()
        val day = Weekday.today(now)
        val currentSettings = this.settings()
        val newSettings = settings ?: currentSettings
        val downgrade = newSettings.hardProtection < currentSettings.hardProtection
        val previousMembers = if (categoryMembers == null) emptyMap() else categoryMemberships()
        val editedCategories = if (categoryMembers == null) emptyList() else allCategoryRules().filter { rule ->
            previousMembers[rule.category].orEmpty() != categoryMembers[rule.category].orEmpty()
        }
        val changedCategoryIds = editedCategories.map { it.id }.toSet()
        val weakenedCategoryIds = editedCategories.filter { rule ->
            !categoryMembers?.get(rule.category).orEmpty().containsAll(previousMembers[rule.category].orEmpty())
        }.map { it.id }.toSet()
        authorizeHardChanges(current.values.filter { previous ->
            val replacement = replacements[previous.id]
            downgrade || previous.id in weakenedCategoryIds || replacement == null ||
                weakensHardLimit(previous, replacement, day)
        }, approval, now)

        val before = preferences.all
        val editor = preferences.edit()
        if (settings != null) editor.putSettings(settings)
        if (categoryMembers != null) {
            AppCategoryPreset.entries.forEach { editor.putCategoryMembers(it, categoryMembers[it].orEmpty()) }
        }
        val extensionChanged = currentSettings.softExtension != newSettings.softExtension
        for (key in before.keys) {
            if (backup != null && (key.startsWith(RULE_PREFIX) || key.startsWith(CATEGORY_RULE_PREFIX))) {
                editor.remove(key)
            }
            val counter = COUNTER_PREFIXES.firstOrNull { key.startsWith(it) } ?: continue
            val id = key.removePrefix(counter)
            val old = current[id]
            val replacement = replacements[id]
            val retain = old != null && replacement != null && when (counter) {
                in SNOOZE_PREFIXES ->
                    id !in changedCategoryIds && !extensionChanged && old.sameAllowance(replacement, day)
                RESET_DAY_PREFIX, RESET_USAGE_PREFIX ->
                    id !in changedCategoryIds && old.mode == replacement.mode && old.packages == replacement.packages
                else ->
                    old.enabled && replacement.enabled &&
                        old.mode == BlockMode.HARD && replacement.mode == BlockMode.HARD
            }
            if (!retain) editor.remove(key)
        }
        backup?.apps?.forEach { editor.putRule(it) }
        backup?.categories?.forEach { editor.putRule(it) }

        try {
            check(editor.commit()) { "Could not restore the saved limits." }
            restoreHistory()
        } catch (failure: Throwable) {
            // A failed commit can still update the in-memory copy. Restore both copies.
            try {
                restorePreferences(before)
            } catch (rollback: Throwable) {
                failure.addSuppressed(rollback)
            }
            throw failure
        }
    }

    private fun restorePreferences(values: Map<String, *>) {
        val editor = preferences.edit().clear()
        for ((key, value) in values) {
            when (value) {
                is String -> editor.putString(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        check(editor.commit()) { "Could not restore the previous limits." }
    }

    private fun allLimits(): List<AppRule> = allRules() + allCategoryRules().map { it.asAppRule() }

    private fun findRule(id: String): AppRule? = if (splitScope(id).first.startsWith(CATEGORY_LIMIT_ID_PREFIX)) {
        allCategoryRules().find { it.id == id }?.asAppRule()
    } else {
        allRules().find { it.id == id }
    }

    private fun splitScope(id: String): Pair<String, Weekday?> {
        if (!id.startsWith(WEEKDAY_LIMIT_ID_PREFIX)) return id to null
        val scoped = id.removePrefix(WEEKDAY_LIMIT_ID_PREFIX)
        val weekday = Weekday.valueOf(scoped.substringBefore(':'))
        val baseId = scoped.substringAfter(':', "")
        require(baseId.isNotBlank()) { "A weekday limit is missing its app or category." }
        return baseId to weekday
    }

    private fun migrateCategoryCounters() = synchronized(mutationLock) {
        // Older category IDs could match an Android package name. Leave ambiguous counters
        // with the app rule, since they were stored under the same key.
        val editor = preferences.edit()
        for (category in AppCategoryPreset.entries) {
            val oldId = "category.${category.name}"
            if (!preferences.contains(CATEGORY_RULE_PREFIX + category.name) ||
                preferences.contains(RULE_PREFIX + oldId)
            ) continue
            for (prefix in MIGRATED_COUNTER_PREFIXES) {
                val key = prefix + oldId
                if (!preferences.contains(key)) continue
                editor.putLong(prefix + category.limitId, preferences.getLong(key, 0L)).remove(key)
            }
        }
        editor.apply()
    }

    private fun authorizeSave(
        previous: AppRule?,
        requested: AppRule,
        day: Weekday,
        now: Long,
        approval: HardChangeApproval?,
    ) {
        if (previous == null) return
        if (weakensHardLimit(previous, requested, day)) authorizeHardChanges(listOf(previous), approval, now)
    }

    private fun weakensHardLimit(previous: AppRule, requested: AppRule, day: Weekday): Boolean =
        !requested.appliesOn(day) || !requested.enabled || requested.mode != BlockMode.HARD ||
            requested.limitFor(day) > previous.limitFor(day) || !requested.packages.containsAll(previous.packages)

    private fun authorizeHardChanges(
        rules: List<AppRule>,
        approval: HardChangeApproval?,
        now: Long = System.currentTimeMillis(),
    ) {
        val day = Weekday.today(now)
        val hardRules = rules.filter { it.enabled && it.mode == BlockMode.HARD && it.appliesOn(day) }
        if (hardRules.isEmpty()) return
        val protection = settings().hardProtection
        if (protection == HardProtection.UNTIL_MIDNIGHT) {
            val today = localDayStart(now)
            if (hardRules.any { preferences.getLong(HARD_DAY_PREFIX + it.id, Long.MIN_VALUE) == today }) {
                throw HardChangeLocked()
            }
        }
        val required = if (protection == HardProtection.CONFIRM) HardProtection.CONFIRM else HardProtection.TYPE_UNLOCK
        val needsText = required == HardProtection.TYPE_UNLOCK
        if (approval == null || (needsText && !approval.text.trim().equals("UNLOCK", ignoreCase = true))) {
            throw HardChangeRequired(required)
        }
    }

    private fun JSONObject.weekdayLimits(): Map<Weekday, Int> {
        val times = optJSONObject("weekdayLimits") ?: return emptyMap()
        return Weekday.entries.filter { times.has(it.name) }.associateWith { times.getInt(it.name) }
    }

    private fun JSONObject.scheduledDays(): Set<Weekday>? {
        val days = optJSONArray("scheduledDays") ?: return null
        return (0 until days.length()).map { Weekday.valueOf(days.getString(it)) }.toSet()
    }

    private fun JSONObject.putSchedule(limits: Map<Weekday, Int>, days: Set<Weekday>?) {
        if (limits.isNotEmpty()) put("weekdayLimits", JSONObject(limits.mapKeys { it.key.name }))
        if (days != null) put("scheduledDays", JSONArray(days.sorted().map { it.name }))
    }

    private fun SharedPreferences.Editor.putRule(rule: AppRule): SharedPreferences.Editor {
        val json = JSONObject()
            .put("label", rule.label)
            .put("limitMinutes", rule.limitMinutes)
            .put("message", rule.message.trim())
            .put("mode", rule.mode.name)
            .put("enabled", rule.enabled)
        if (rule.sharedApps.isNotEmpty()) json.put("apps", JSONObject(rule.sharedApps))
        json.putSchedule(rule.weekdayLimits, rule.scheduledDays)
        return putString(RULE_PREFIX + rule.id, json.toString())
    }

    private fun SharedPreferences.Editor.putRule(rule: CategoryRule): SharedPreferences.Editor {
        val json = JSONObject()
            .put("label", rule.label)
            .put("limitMinutes", rule.limitMinutes)
            .put("message", rule.message.trim())
            .put("mode", rule.mode.name)
            .put("enabled", rule.enabled)
        json.putSchedule(rule.weekdayLimits, rule.scheduledDays)
        return putString(CATEGORY_RULE_PREFIX + rule.category.name.scopedTo(rule.weekday), json.toString())
    }

    private fun SharedPreferences.Editor.putSettings(settings: OfficerSettings): SharedPreferences.Editor =
        putString(THEME_KEY, settings.theme.name)
            .putString(SOFT_KEY, settings.softExtension.name)
            .putString(HARD_KEY, settings.hardProtection.name)
            .putBoolean(EXTRA_THEMES_KEY, settings.extraThemesUnlocked)

    private fun SharedPreferences.Editor.putCategoryMembers(
        category: AppCategoryPreset,
        packages: Set<String>,
    ): SharedPreferences.Editor {
        require(packages.none { it.isBlank() })
        val key = CATEGORY_MEMBERS_PREFIX + category.name
        return if (packages.isEmpty()) remove(key) else putStringSet(key, packages.toSet())
    }

    private fun validate(rule: AppRule) {
        require(rule.packageName.isNotBlank()) { "Choose an app." }
        require(!rule.packageName.startsWith(CATEGORY_LIMIT_ID_PREFIX) &&
            !rule.packageName.startsWith(WEEKDAY_LIMIT_ID_PREFIX)
        ) { "An app limit uses a reserved identifier." }
        require(rule.label.isNotBlank()) { "The app name cannot be blank." }
        if (rule.sharedApps.isNotEmpty()) {
            require(rule.sharedApps.size >= 2 && rule.sharedApps.all { (pkg, label) ->
                pkg.isNotBlank() && label.isNotBlank()
            }) { "Choose at least two apps for a shared limit." }
        }
        validateLimit(rule.limitMinutes, rule.weekdayLimits, rule.days, rule.message)
    }

    private fun validate(rule: CategoryRule) {
        require(rule.label.isNotBlank()) { "The category limit name cannot be blank." }
        validateLimit(rule.limitMinutes, rule.weekdayLimits, rule.days, rule.message)
    }

    private fun validateLimit(minutes: Int, weekdayLimits: Map<Weekday, Int>, days: Set<Weekday>, message: String) {
        require(days.isNotEmpty()) { "Choose at least one day." }
        require(minutes in 1..1440 && weekdayLimits.values.all { it in 1..1440 }) {
            "Choose a limit from 1 to 1440 minutes."
        }
        require(message.isNotBlank() && message.length <= 120) {
            "Enter a reminder of 1 to 120 characters."
        }
    }

    private fun SharedPreferences.Editor.removeSnooze(id: String): SharedPreferences.Editor =
        remove(SNOOZE_DAY_PREFIX + id).remove(SNOOZE_USAGE_PREFIX + id).remove(SNOOZE_MINUTES_PREFIX + id)

    private fun SharedPreferences.Editor.removeUsageOffset(id: String): SharedPreferences.Editor =
        remove(RESET_DAY_PREFIX + id).remove(RESET_USAGE_PREFIX + id)

    private inline fun <reified T : Enum<T>> SharedPreferences.enumSetting(key: String, default: T): T {
        val value = getString(key, null)
        return enumValues<T>().find { it.name == value } ?: default
    }

    private companion object {
        const val RULE_PREFIX = "rule."
        const val CATEGORY_RULE_PREFIX = "category.rule."
        const val CATEGORY_MEMBERS_PREFIX = "category.members."
        const val SNOOZE_DAY_PREFIX = "snooze.day."
        const val SNOOZE_USAGE_PREFIX = "snooze.usage."
        const val SNOOZE_MINUTES_PREFIX = "snooze.minutes."
        const val RESET_DAY_PREFIX = "reset.day."
        const val RESET_USAGE_PREFIX = "reset.usage."
        const val HARD_DAY_PREFIX = "hard.day."
        const val THEME_KEY = "settings.theme"
        const val SOFT_KEY = "settings.soft"
        const val HARD_KEY = "settings.hard"
        const val EXTRA_THEMES_KEY = "settings.extraThemes"
        val MIGRATED_COUNTER_PREFIXES = listOf(SNOOZE_DAY_PREFIX, SNOOZE_USAGE_PREFIX, RESET_DAY_PREFIX, RESET_USAGE_PREFIX)
        val SNOOZE_PREFIXES = setOf(SNOOZE_DAY_PREFIX, SNOOZE_USAGE_PREFIX, SNOOZE_MINUTES_PREFIX)
        val COUNTER_PREFIXES = MIGRATED_COUNTER_PREFIXES + listOf(SNOOZE_MINUTES_PREFIX, HARD_DAY_PREFIX)
        val SETTINGS_KEYS = setOf(THEME_KEY, SOFT_KEY, HARD_KEY, EXTRA_THEMES_KEY)
        val mutationLock = Any()
    }
}

internal fun localDayStart(now: Long, dayOffset: Int = 0): Long = Calendar.getInstance().apply {
    timeInMillis = now
    add(Calendar.DATE, dayOffset)
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis
