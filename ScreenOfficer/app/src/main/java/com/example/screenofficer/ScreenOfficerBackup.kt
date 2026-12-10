package com.example.screenofficer

import android.content.ContentResolver
import android.net.Uri
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.io.Reader
import java.util.TimeZone

internal enum class BackupSection(val title: String) {
    HISTORY("History"),
    LIMITS("Limits"),
    SETTINGS("Settings"),
}

internal data class BackupLimits(val apps: List<AppRule>, val categories: List<CategoryRule>)

internal data class ScreenOfficerBackup(
    val limits: BackupLimits? = null,
    val settings: OfficerSettings? = null,
    val history: List<SavedDailyUsage>? = null,
    val categoryMembers: Map<AppCategoryPreset, Set<String>>? = null,
) {
    val sections: Set<BackupSection> get() = buildSet {
        if (history != null) add(BackupSection.HISTORY)
        if (limits != null) add(BackupSection.LIMITS)
        if (settings != null) add(BackupSection.SETTINGS)
    }
}

internal class BackupReadException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal class BackupFiles(
    private val files: ContentResolver,
    private val rules: RuleStore,
    private val usage: UsageRepository,
) {
    fun create(uri: Uri, sections: Set<BackupSection>) {
        require(sections.isNotEmpty()) { "Select at least one section to back up." }
        val savedRules = if (BackupSection.LIMITS in sections || BackupSection.SETTINGS in sections) {
            rules.backupRules()
        } else null
        val backup = ScreenOfficerBackup(
            limits = savedRules?.takeIf { BackupSection.LIMITS in sections }?.let { BackupLimits(it.apps, it.categories) },
            settings = savedRules?.settings?.takeIf { BackupSection.SETTINGS in sections },
            history = if (BackupSection.HISTORY in sections) usage.backupHistory() else null,
            categoryMembers = savedRules?.categoryMembers?.takeIf { BackupSection.SETTINGS in sections },
        )
        val json = BackupFormat.encode(backup)
        val stream = files.openOutputStream(uri, "wt") ?: throw IOException("Couldn't open the backup file.")
        stream.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
    }

    fun read(uri: Uri): ScreenOfficerBackup {
        val stream = files.openInputStream(uri) ?: throw IOException("Couldn't open the backup file.")
        return stream.bufferedReader(Charsets.UTF_8).use(BackupFormat::decode)
    }

    fun restore(
        backup: ScreenOfficerBackup,
        approval: HardChangeApproval?,
        sections: Set<BackupSection> = backup.sections,
    ) {
        require(sections.isNotEmpty() && backup.sections.containsAll(sections)) {
            "Select at least one section that is present in the backup."
        }
        val limits = backup.limits?.takeIf { BackupSection.LIMITS in sections }
        val settings = backup.settings?.takeIf { BackupSection.SETTINGS in sections }
        val categoryMembers = backup.categoryMembers?.takeIf { BackupSection.SETTINGS in sections }
        val history = backup.history?.takeIf { BackupSection.HISTORY in sections }
        val payload = limits?.let { RuleBackup(it.apps, it.categories, settings ?: OfficerSettings()) }
        rules.restoreRules(backup = payload, settings = settings, approval = approval, categoryMembers = categoryMembers) {
            if (history != null) usage.restoreHistory(history)
        }
    }
}

/** Backups store app data in a versioned format independent of preferences and database schemas. */
internal object BackupFormat {
    private const val FORMAT = "screenofficer-backup"
    private const val LEGACY_VERSION = 1L
    private const val SECTIONS_VERSION = 2L
    private const val VERSION = 3L
    private const val MAX_CHARS = 16 * 1024 * 1024
    private const val MAX_DAILY_USAGE_MS = 48 * 60 * 60 * 1_000L
    private val utc = TimeZone.getTimeZone("UTC")

    fun encode(backup: ScreenOfficerBackup): String {
        require(backup.sections.isNotEmpty()) { "Select at least one section to back up." }
        val root = JSONObject().put("format", FORMAT).put("version", VERSION)
        backup.limits?.let { root.put("limits", writeLimits(it)) }
        backup.settings?.let { settings ->
            val json = JSONObject().put("theme", settings.theme.name)
                .put("softExtension", settings.softExtension.name)
                .put("hardProtection", settings.hardProtection.name)
                .put("extraThemesUnlocked", settings.extraThemesUnlocked)
            backup.categoryMembers?.let { memberships ->
                val encoded = JSONObject()
                memberships.forEach { (category, packages) ->
                    encoded.put(category.name, JSONArray(packages.sorted()))
                }
                json.put("categoryMembers", encoded)
            }
            root.put("settings", json)
        }
        backup.history?.let { root.put("history", writeHistory(it)) }
        val result = root.toString()
        if (result.length > MAX_CHARS) throw IOException("This backup exceeds the supported file size.")
        return result
    }

    private fun writeLimits(limits: BackupLimits): JSONObject {
        val apps = JSONArray()
        for (rule in limits.apps) {
            apps.put(rule.policyJson().put("id", rule.packageName).put("label", rule.label)
                .put("members", JSONObject(rule.sharedApps)))
        }
        val categories = JSONArray()
        for (rule in limits.categories) {
            categories.put(rule.asAppRule().policyJson().put("category", rule.category.name).put("label", rule.label))
        }
        return JSONObject().put("rules", apps).put("categories", categories)
    }

    private fun writeHistory(history: List<SavedDailyUsage>): JSONArray {
        val days = JSONArray()
        for (day in history) {
            val usage = JSONArray()
            for (app in day.apps) {
                usage.put(JSONObject().put("package", app.packageName).put("label", app.label).put("durationMs", app.usedMs))
            }
            days.put(
                JSONObject().put("date", day.date)
                    .put("firstEventMs", day.firstEventMs)
                    .put("capturedThroughMs", day.capturedThroughMs)
                    .put("complete", day.complete)
                    .put("apps", usage)
                    .apply { if (day.fromAndroidStats) put("fromAndroidStats", true) },
            )
        }
        return days
    }

    fun decode(reader: Reader): ScreenOfficerBackup {
        val text = readText(reader)
        try {
            val tokens = JSONTokener(text)
            val root = tokens.nextValue() as? JSONObject
                ?: throw BackupReadException("Choose a ScreenOfficer backup file.")
            require(tokens.nextClean() == '\u0000' && root.text("format") == FORMAT)
            val version = root.wholeNumber("version")
            if (version !in LEGACY_VERSION..VERSION) {
                throw BackupReadException("This backup uses an unsupported ScreenOfficer format version.")
            }
            val legacy = version == LEGACY_VERSION
            val limits = when {
                legacy -> readLimits(root, version)
                root.has("limits") -> readLimits(root.getJSONObject("limits"), version)
                else -> null
            }
            val settingsJson = if (legacy || root.has("settings")) root.getJSONObject("settings") else null
            val settings = settingsJson?.run {
                OfficerSettings(
                    enum("theme"), enum("softExtension"), enum("hardProtection"),
                    extraThemesUnlocked = has("extraThemesUnlocked") && flag("extraThemesUnlocked"),
                )
            }
            val categoryMembers = settingsJson?.takeIf { it.has("categoryMembers") }
                ?.getJSONObject("categoryMembers")?.readCategoryMembers()
            val history = if (legacy || root.has("history")) {
                root.objects("history", ::readDay).requireUnique(SavedDailyUsage::date)
            } else null
            return ScreenOfficerBackup(limits, settings, history, categoryMembers).also { require(it.sections.isNotEmpty()) }
        } catch (invalid: JSONException) {
            throw BackupReadException("Couldn't read a ScreenOfficer backup from this file.", invalid)
        } catch (invalid: IllegalArgumentException) {
            throw BackupReadException("Couldn't read a ScreenOfficer backup from this file.", invalid)
        } catch (nested: StackOverflowError) {
            throw BackupReadException("Couldn't read a ScreenOfficer backup from this file.", nested)
        }
    }

    private fun readLimits(limits: JSONObject, version: Long): BackupLimits {
        val apps = limits.objects("rules") { rule ->
            val members = rule.getJSONObject("members")
            val id = rule.text("id")
            require(!id.startsWith(CATEGORY_LIMIT_ID_PREFIX) && !id.startsWith(WEEKDAY_LIMIT_ID_PREFIX))
            rule.readPolicy(
                id,
                rule.text("label"),
                version,
                members.keys().asSequence().associateWith { members.text(it) },
            )
        }.requireUnique(AppRule::id)
        val categories = limits.objects("categories") { rule ->
            val category = rule.enum<AppCategoryPreset>("category")
            val label = if (rule.has("label")) rule.text("label") else category.title
            val policy = rule.readPolicy(category.limitId, label, version)
            CategoryRule(
                category, policy.limitMinutes, policy.message, policy.mode, policy.enabled,
                policy.weekdayLimits, policy.weekday, policy.scheduledDays, policy.label,
            )
        }.requireUnique(CategoryRule::id)
        return BackupLimits(apps, categories)
    }

    private fun AppRule.policyJson(): JSONObject =
        JSONObject().put("limitMinutes", limitMinutes)
            .put("message", message)
            .put("mode", mode.name)
            .put("enabled", enabled)
            .put("weekdays", JSONObject(weekdayLimits.mapKeys { it.key.name }))
            .put("weekday", weekday?.name)
            .apply { scheduledDays?.let { put("scheduledDays", JSONArray(it.sorted().map(Weekday::name))) } }

    private fun JSONObject.readPolicy(
        id: String,
        label: String,
        version: Long,
        members: Map<String, String> = emptyMap(),
    ): AppRule {
        val weekdays = getJSONObject("weekdays")
        val limits = weekdays.keys().asSequence().associate { day ->
            Weekday.valueOf(day) to weekdays.minutes(day)
        }
        val weekday = if (version >= SECTIONS_VERSION && has("weekday")) enum<Weekday>("weekday") else null
        val scheduledDays = if (version >= VERSION && has("scheduledDays")) {
            strings("scheduledDays").map(Weekday::valueOf).toSet().also { require(it.isNotEmpty()) }
        } else null
        val reminder = text("message")
        require(version >= VERSION || weekday == null || limits.isEmpty())
        require(id.isNotBlank() && label.isNotBlank() && reminder.isNotBlank() && reminder.length <= 120)
        require(members.isEmpty() || members.size >= 2 && members.all { (pkg, name) -> pkg.isNotBlank() && name.isNotBlank() })
        return AppRule(
            id, label, minutes("limitMinutes"), reminder, enum("mode"), flag("enabled"),
            members, limits, weekday, scheduledDays,
        )
    }

    private fun JSONObject.readCategoryMembers(): Map<AppCategoryPreset, Set<String>> =
        keys().asSequence().associate { name ->
            AppCategoryPreset.valueOf(name) to strings(name).also { require(it.none(String::isBlank)) }.toSet()
        }

    private fun JSONObject.strings(name: String): List<String> {
        val array = getJSONArray(name)
        return List(array.length()) { index ->
            array.get(index) as? String ?: throw IllegalArgumentException("Expected text in $name.")
        }
    }

    private fun readDay(day: JSONObject): SavedDailyUsage {
        val date = day.wholeNumber("date").also { require(it in 10101L..99991231L) }.toInt()
        require(historyDateKey(historyDateStart(date, utc), utc) == date)
        val first = day.wholeNumber("firstEventMs")
        val through = day.wholeNumber("capturedThroughMs")
        require(first <= through && through - first in 0L..MAX_DAILY_USAGE_MS)
        val apps = day.objects("apps") { app ->
            val packageName = app.text("package")
            val label = app.text("label")
            val duration = app.wholeNumber("durationMs")
            require(packageName.isNotBlank() && duration in 1..MAX_DAILY_USAGE_MS)
            AppUsage(packageName, label, duration)
        }.requireUnique(AppUsage::packageName)
        val complete = day.flag("complete")
        val fromAndroidStats = day.has("fromAndroidStats") && day.flag("fromAndroidStats")
        require(complete || !fromAndroidStats)
        return SavedDailyUsage(date, first, through, complete, apps, fromAndroidStats)
    }

    private fun readText(reader: Reader): String {
        val buffer = CharArray(8192)
        val result = StringBuilder()
        while (true) {
            val size = reader.read(buffer)
            if (size == -1) return result.toString()
            if (result.length + size > MAX_CHARS) throw BackupReadException("This backup exceeds the supported file size.")
            result.append(buffer, 0, size)
        }
    }

    private fun JSONObject.text(name: String): String =
        get(name) as? String ?: throw IllegalArgumentException("Expected text in $name.")

    private fun JSONObject.flag(name: String): Boolean =
        get(name) as? Boolean ?: throw IllegalArgumentException("Expected a boolean in $name.")

    private fun JSONObject.wholeNumber(name: String): Long = when (val value = get(name)) {
        is Int -> value.toLong()
        is Long -> value
        else -> throw IllegalArgumentException("Expected a whole number in $name.")
    }

    private fun JSONObject.minutes(name: String): Int =
        wholeNumber(name).also { require(it in 1L..1440L) }.toInt()

    private inline fun <reified T : Enum<T>> JSONObject.enum(name: String): T = enumValueOf(text(name))

    private inline fun <T> JSONObject.objects(name: String, transform: (JSONObject) -> T): List<T> {
        val array = getJSONArray(name)
        return List(array.length()) { index -> transform(array.getJSONObject(index)) }
    }

    private inline fun <T, K> List<T>.requireUnique(key: (T) -> K): List<T> {
        val keys = HashSet<K>()
        require(all { keys.add(key(it)) })
        return this
    }
}
