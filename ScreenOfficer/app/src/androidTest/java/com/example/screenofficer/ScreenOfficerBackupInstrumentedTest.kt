package com.example.screenofficer

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScreenOfficerBackupInstrumentedTest {
    private val backup = ScreenOfficerBackup(
        limits = BackupLimits(
            apps = listOf(
                AppRule("demo.clock", "Clock", limitMinutes = 30),
                AppRule("demo.clock", "Clock", limitMinutes = 20, mode = BlockMode.HARD, weekday = Weekday.WEDNESDAY),
                AppRule(
                    "group.demo", "Study break",
                    message = "Czas na przerwę ⏱",
                    mode = BlockMode.HARD,
                    enabled = false,
                    sharedApps = linkedMapOf("demo.games" to "Games", "demo.videos" to "Videos"),
                    weekdayLimits = mapOf(Weekday.MONDAY to 12),
                    scheduledDays = setOf(Weekday.MONDAY, Weekday.FRIDAY),
                ),
            ),
            categories = listOf(
                CategoryRule(AppCategoryPreset.GAMES, weekdayLimits = mapOf(Weekday.SUNDAY to 60)),
                CategoryRule(AppCategoryPreset.GAMES, limitMinutes = 40, weekday = Weekday.THURSDAY, label = "Game night"),
            ),
        ),
        settings = OfficerSettings(ThemeMode.DARK, SoftExtension.TEN_MINUTES, HardProtection.UNTIL_MIDNIGHT),
        categoryMembers = mapOf(AppCategoryPreset.GAMES to setOf("demo.clock")),
        history = listOf(
            SavedDailyUsage(
                date = 20261127,
                firstEventMs = 1_795_737_600_000,
                capturedThroughMs = 1_795_774_000_000,
                complete = true,
                apps = listOf(AppUsage("demo.clock", "Clock", 250_000)),
                fromAndroidStats = true,
            ),
        ),
    )

    @Test fun backupRoundTripsAllSupportedContent() {
        assertEquals(backup, BackupFormat.decode(BackupFormat.encode(backup).reader()))
    }

    @Test fun backupOlderThanTheAndroidTotalsFlagDefaultsToLocalHistory() {
        val encoded = JSONObject(BackupFormat.encode(backup))
        encoded.getJSONArray("history").getJSONObject(0).remove("fromAndroidStats")
        val restored = BackupFormat.decode(encoded.toString().reader())
        assertEquals(backup.history!!.single().copy(fromAndroidStats = false), restored.history!!.single())
    }

    @Test fun omittedSectionsStayAbsentAndAnIncludedEmptySectionStaysPresent() {
        val cases = listOf(
            BackupSection.HISTORY to ScreenOfficerBackup(history = backup.history),
            BackupSection.LIMITS to ScreenOfficerBackup(limits = BackupLimits(emptyList(), emptyList())),
            BackupSection.SETTINGS to ScreenOfficerBackup(settings = backup.settings),
        )
        for ((section, partial) in cases) {
            val encoded = BackupFormat.encode(partial)
            val restored = BackupFormat.decode(encoded.reader())
            assertEquals(setOf(section), restored.sections)
            assertEquals(partial, restored)
            assertEquals(setOf("format", "version", section.name.lowercase()), JSONObject(encoded).keys().asSequence().toSet())
        }
        assertThrows(IllegalArgumentException::class.java) { BackupFormat.encode(ScreenOfficerBackup()) }
    }

    @Test fun versionOneRestoresAllSectionsAndPreservesLegacyWeekdayOverrides() {
        val legacy = """
            {
                "format": "screenofficer-backup",
                "version": 1,
                "rules": [
                    {
                        "id": "demo.clock",
                        "label": "Clock",
                        "limitMinutes": 30,
                        "message": "Time to stop",
                        "mode": "SOFT",
                        "enabled": true,
                        "members": {},
                        "weekdays": { "MONDAY": 20 }
                    }
                ],
                "categories": [],
                "settings": {
                    "theme": "DARK",
                    "softExtension": "TEN_MINUTES",
                    "hardProtection": "UNTIL_MIDNIGHT"
                },
                "history": []
            }
        """.trimIndent()
        val restored = BackupFormat.decode(legacy.reader())
        val app = restored.limits!!.apps.single()
        assertEquals(BackupSection.entries.toSet(), restored.sections)
        assertEquals(backup.settings, restored.settings)
        assertEquals("demo.clock", app.id)
        assertEquals(mapOf(Weekday.MONDAY to 20), app.weekdayLimits)
        assertNull(app.weekday)
    }

    @Test fun versionTwoRestoresAWeekdayScopedCategoryWithItsOriginalId() {
        val legacy = """
            {
                "format": "screenofficer-backup",
                "version": 2,
                "limits": {
                    "rules": [],
                    "categories": [{
                        "category": "GAMES",
                        "limitMinutes": 40,
                        "message": "Time to stop",
                        "mode": "SOFT",
                        "enabled": true,
                        "weekdays": {},
                        "weekday": "THURSDAY"
                    }]
                }
            }
        """.trimIndent()
        val restored = BackupFormat.decode(legacy.reader()).limits!!.categories.single()
        assertEquals("weekday:THURSDAY:category:GAMES", restored.id)
        assertEquals(setOf(Weekday.THURSDAY), restored.days)
        assertEquals(AppCategoryPreset.GAMES.title, restored.label)
    }

    @Test fun invalidAndUnsupportedBackupsAreRejected() {
        val valid = BackupFormat.encode(backup)
        val wrongVersion = JSONObject(valid).put("version", 4).toString()
        val duplicateDates = BackupFormat.encode(backup.copy(history = backup.history.orEmpty() + backup.history.orEmpty()))
        val negativeDuration = valid.replace("\"durationMs\":250000", "\"durationMs\":-250000")
        val invalidWeekday = valid.replace("\"weekday\":\"THURSDAY\"", "\"weekday\":\"SOMEDAY\"")
        val emptySchedule = valid.replace("\"scheduledDays\":[\"MONDAY\",\"FRIDAY\"]", "\"scheduledDays\":[]")
        val malformedLimits = JSONObject(valid).put("limits", JSONObject()).toString()
        val noSections = """{"format":"screenofficer-backup","version":2}"""
        for (invalid in listOf(
            "unrelated file", valid + "{}", wrongVersion, duplicateDates, negativeDuration,
            invalidWeekday, emptySchedule, malformedLimits, noSections,
        )) {
            assertThrows(BackupReadException::class.java) { BackupFormat.decode(invalid.reader()) }
        }
    }
}
