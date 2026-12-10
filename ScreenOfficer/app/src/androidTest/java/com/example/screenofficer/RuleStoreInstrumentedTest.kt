package com.example.screenofficer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Calendar

/** Run on a test device: these tests clear ScreenOfficer's saved rules before and after each case. */
@RunWith(AndroidJUnit4::class)
class RuleStoreInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var store: RuleStore
    private val rule = AppRule("test.selected.app", "Selected app", limitMinutes = 30)
    private val usedMs = 31 * 60_000L
    private val today = Calendar.getInstance().apply {
        clear()
        set(2026, Calendar.NOVEMBER, 6, 12, 0)
    }.timeInMillis

    @Before fun prepare() {
        store = RuleStore(context)
        cleanUp()
    }

    @After fun cleanUp() {
        assertTrue(store.preferences.edit().clear().commit())
    }

    @Test fun settingsSurviveANewStoreInstance() {
        val saved = rule.copy(mode = BlockMode.HARD, message = "Time to study.", enabled = false)
        store.save(saved)
        assertEquals(listOf(saved), RuleStore(context).allRules())
    }

    @Test fun snoozePersistsForTodayWithoutChangingDailyGoalAndResetsTomorrow() {
        store.save(rule)
        store.snooze(rule.id, usedMs, rule.mode, rule.enabled, today)
        val reloaded = RuleStore(context)
        assertEquals(usedMs + 300_000L, reloaded.snoozeThreshold(rule.packageName, today))
        assertEquals(5L, reloaded.snoozeAddedMinutes(rule.id, today))
        store.snooze(rule.id, usedMs + 300_000L, rule.mode, rule.enabled, today)
        assertEquals(usedMs + 600_000L, reloaded.snoozeThreshold(rule.id, today))
        assertEquals(10L, reloaded.snoozeAddedMinutes(rule.id, today))
        assertEquals(rule, reloaded.allRules().single())
        val tomorrow = Calendar.getInstance().apply {
            timeInMillis = today
            add(Calendar.DATE, 1)
        }.timeInMillis
        assertNull(reloaded.snoozeThreshold(rule.packageName, tomorrow))
        assertEquals(0L, reloaded.snoozeAddedMinutes(rule.id, tomorrow))
    }

    @Test fun hardBlockCannotReceiveASnooze() {
        val hard = rule.copy(mode = BlockMode.HARD)
        store.save(hard)
        store.snooze(hard.id, usedMs, hard.mode, hard.enabled, today)
        assertNull(store.snoozeThreshold(rule.packageName, today))
    }

    @Test fun savingAChangedGoalClearsTheExtension() {
        store.save(rule)
        store.snooze(rule.id, usedMs, rule.mode, rule.enabled, today)
        store.save(rule.copy(limitMinutes = 45))
        assertNull(store.snoozeThreshold(rule.packageName, today))
        assertEquals(45, store.allRules().single().limitMinutes)
    }

    @Test fun invalidValuesAreRejectedWithoutOverwritingSavedSettings() {
        store.save(rule)
        listOf(
            rule.copy(limitMinutes = 0),
            rule.copy(limitMinutes = 1441),
            rule.copy(scheduledDays = emptySet()),
            rule.copy(message = " "),
            rule.copy(message = "x".repeat(121)),
        ).forEach { invalid ->
            try {
                store.save(invalid)
                fail("Invalid settings must not be saved: $invalid")
            } catch (_: IllegalArgumentException) {
                // Expected validation failure.
            }
        }
        assertEquals(listOf(rule), RuleStore(context).allRules())
    }

    @Test fun removingOrClearingRulesAlsoClearsSnoozes() {
        store.save(rule)
        store.snooze(rule.id, usedMs, rule.mode, rule.enabled, today)
        store.remove(rule.packageName)
        assertTrue(store.allRules().isEmpty())
        assertNull(store.snoozeThreshold(rule.packageName, today))
        store.save(rule)
        store.snooze(rule.id, usedMs, rule.mode, rule.enabled, today)
        store.clear()
        assertTrue(RuleStore(context).allRules().isEmpty())
        assertNull(RuleStore(context).snoozeThreshold(rule.packageName, today))
    }

    @Test fun clearingOneSharedLimitLeavesOtherLimitsAndTheirExtensions() {
        val group = rule.copy(
            packageName = "group.test",
            label = "Shared limit",
            sharedApps = mapOf(rule.packageName to rule.label, "test.second.app" to "Second app"),
        )
        store.save(rule)
        store.save(group)
        store.snooze(rule.id, usedMs, rule.mode, rule.enabled, today)
        store.snooze(group.id, usedMs, group.mode, group.enabled, today)
        val reloaded = RuleStore(context)
        assertEquals(group, reloaded.allRules().single { it.id == group.id })

        reloaded.remove(group.id)

        assertEquals(listOf(rule), store.allRules())
        assertEquals(usedMs + 300_000L, store.snoozeThreshold(rule.id, today))
        assertNull(store.snoozeThreshold(group.id, today))
    }

    @Test fun schedulesAndSettingsAreRestoredAlongsideLegacyRules() {
        val scheduled = rule.copy(weekdayLimits = mapOf(Weekday.MONDAY to 10))
        val category = CategoryRule(
            AppCategoryPreset.GAMES,
            weekdayLimits = mapOf(Weekday.SUNDAY to 25),
            scheduledDays = setOf(Weekday.FRIDAY, Weekday.SUNDAY),
            label = "Weekend games",
        )
        val members = setOf("test.game")
        val settings = OfficerSettings(ThemeMode.DARK, SoftExtension.ONE_MINUTE, extraThemesUnlocked = true)
        store.save(scheduled)
        store.save(category)
        store.saveCategoryMembers(category.category, members)
        store.saveSettings(settings)

        val reloaded = RuleStore(context)
        assertEquals(scheduled, reloaded.allRules().single())
        assertEquals(category, reloaded.allCategoryRules().single())
        assertEquals(members, reloaded.categoryMembers(category.category))
        assertEquals(settings, reloaded.settings())
        reloaded.clear()
        assertEquals(members, reloaded.categoryMembers(category.category))
        assertEquals(settings, reloaded.settings())
    }

    @Test fun resetAlsoClearsTheExtensionAndExpiresAtMidnight() {
        val now = System.currentTimeMillis()
        store.save(rule)
        store.snooze(rule.id, usedMs, rule.mode, rule.enabled, now)
        store.resetUsage(rule.id, usedMs, localDayStart(now))

        val reloaded = RuleStore(context)
        assertEquals(usedMs, reloaded.usageOffset(rule.id, now))
        assertEquals(0L, reloaded.usageOffset(rule.id, localDayStart(now, 1)))
        assertNull(reloaded.snoozeThreshold(rule.id, now))
    }

    @Test fun hardChangesRequireTheConfiguredConfirmation() {
        val hard = rule.copy(mode = BlockMode.HARD)
        store.save(hard)

        assertTrue(runCatching { store.save(hard.copy(enabled = false)) }.exceptionOrNull() is HardChangeRequired)
        assertTrue(runCatching { store.resetUsage(hard.id, usedMs) }.exceptionOrNull() is HardChangeRequired)
        assertTrue(runCatching { store.clear() }.exceptionOrNull() is HardChangeRequired)
        assertTrue(runCatching { store.remove(hard.id, HardChangeApproval()) }.exceptionOrNull() is HardChangeRequired)
        assertEquals(hard, store.allRules().single())

        store.saveSettings(store.settings().copy(hardProtection = HardProtection.CONFIRM), HardChangeApproval("UNLOCK"))
        store.remove(hard.id, HardChangeApproval())
        assertTrue(store.allRules().isEmpty())
    }

    @Test fun aReachedHardLimitStaysLockedButAllowsChangingOtherWeekdays() {
        val now = System.currentTimeMillis()
        val weekday = Weekday.today(now)
        val otherDay = Weekday.entries.first { it != weekday }
        val lock = store.settings().copy(hardProtection = HardProtection.UNTIL_MIDNIGHT)
        val hard = rule.copy(mode = BlockMode.HARD)
        val changed = hard.copy(weekdayLimits = mapOf(otherDay to 120))
        val approval = HardChangeApproval("UNLOCK")
        store.saveSettings(lock)
        store.save(hard)
        store.noteHardLimitReached(hard.effectiveOn(weekday), usedMs, now)

        val reloaded = RuleStore(context)
        reloaded.save(changed)
        assertEquals(changed, reloaded.allRules().single())
        assertTrue(runCatching {
            reloaded.save(changed.copy(weekdayLimits = changed.weekdayLimits + (weekday to 120)), approval)
        }.exceptionOrNull() is HardChangeLocked)
        assertTrue(runCatching { reloaded.resetUsage(hard.id, usedMs, approval = approval) }.exceptionOrNull() is HardChangeLocked)
        assertTrue(runCatching { reloaded.clear(approval, resetSettings = true) }.exceptionOrNull() is HardChangeLocked)
        assertTrue(runCatching {
            reloaded.saveSettings(lock.copy(hardProtection = HardProtection.CONFIRM), approval)
        }.exceptionOrNull() is HardChangeLocked)
    }

    @Test fun removingAnAppWithTheLegacyCategoryIdCannotClearTheCategoryLock() {
        val now = System.currentTimeMillis()
        val category = CategoryRule(AppCategoryPreset.GAMES, mode = BlockMode.HARD)
        val app = rule.copy(packageName = "category.GAMES")
        store.saveSettings(store.settings().copy(hardProtection = HardProtection.UNTIL_MIDNIGHT))
        store.save(category)
        store.saveCategoryMembers(category.category, setOf("test.games"))
        store.save(app)
        store.noteHardLimitReached(category.asAppRule().effectiveOn(Weekday.today(now)), usedMs, now)

        store.remove(app.id)

        assertTrue(runCatching {
            store.removeCategory(category.category, HardChangeApproval("UNLOCK"))
        }.exceptionOrNull() is HardChangeLocked)
        assertTrue(runCatching {
            store.saveCategoryMembers(category.category, emptySet(), HardChangeApproval("UNLOCK"))
        }.exceptionOrNull() is HardChangeLocked)
    }

    @Test fun aHistoryRestoreFailureRollsBackAllPreferences() {
        val now = System.currentTimeMillis()
        store.save(rule)
        store.resetUsage(rule.id, usedMs, localDayStart(now))
        store.snooze(rule.id, 60_000L, rule.mode, rule.enabled, now)
        assertTrue(store.preferences.edit().putStringSet("test.other", setOf("keep", "both")).commit())
        val before = store.preferences.all
        val imported = RuleBackup(
            apps = listOf(rule.copy(limitMinutes = 45)),
            categories = listOf(CategoryRule(AppCategoryPreset.GAMES)),
            settings = OfficerSettings(theme = ThemeMode.DARK),
            categoryMembers = mapOf(AppCategoryPreset.GAMES to setOf("test.selected.app")),
        )
        val historyFailure = IllegalStateException("Could not write history")

        val result = runCatching {
            store.restoreRules(imported) {
                assertEquals(imported, store.backupRules())
                throw historyFailure
            }
        }

        assertSame(historyFailure, result.exceptionOrNull())
        assertEquals(before, RuleStore(context).preferences.all)
    }

    @Test fun restoreCannotRelaxOrDiscardAnActiveHardLock() {
        val now = System.currentTimeMillis()
        val day = Weekday.today(now)
        val hard = rule.copy(mode = BlockMode.HARD)
        val settings = OfficerSettings(hardProtection = HardProtection.UNTIL_MIDNIGHT)
        val approval = HardChangeApproval("UNLOCK")
        store.save(hard)
        store.saveSettings(settings)
        store.noteHardLimitReached(hard.effectiveOn(day), usedMs, now)
        val before = store.backupRules()
        var historyRestored = false

        val result = runCatching {
            store.restoreRules(before.copy(apps = emptyList()), approval) { historyRestored = true }
        }
        assertTrue(result.exceptionOrNull() is HardChangeLocked)
        val weaker = before.copy(settings = settings.copy(hardProtection = HardProtection.CONFIRM))
        assertTrue(runCatching {
            store.restoreRules(weaker, approval) { historyRestored = true }
        }.exceptionOrNull() is HardChangeLocked)
        assertFalse(historyRestored)
        assertEquals(before, store.backupRules())

        store.restoreRules(before.copy(settings = settings.copy(theme = ThemeMode.DARK))) { historyRestored = true }
        assertTrue(historyRestored)
        assertTrue(runCatching { store.remove(hard.id, approval) }.exceptionOrNull() is HardChangeLocked)
    }

    @Test fun restoreRejectsDuplicateAndReservedIdentifiersBeforeWriting() {
        store.save(rule)
        val before = store.backupRules()
        val invalid = listOf(
            before.copy(apps = listOf(rule, rule.copy(limitMinutes = 45))),
            before.copy(apps = listOf(rule.copy(packageName = "category:GAMES"))),
        )

        invalid.forEach { backup ->
            val result = runCatching {
                store.restoreRules(backup) { fail("Invalid rules must be rejected before restoring history.") }
            }
            assertTrue(result.exceptionOrNull() is IllegalArgumentException)
            assertEquals(before, store.backupRules())
        }
    }

    @Test fun weekdayRulesForTheSameAppAndCategoryHaveIndependentState() {
        val now = System.currentTimeMillis()
        val day = Weekday.today(now)
        val scheduled = rule.copy(limitMinutes = 15, weekday = day)
        val category = CategoryRule(AppCategoryPreset.GAMES)
        val scheduledCategory = category.copy(limitMinutes = 20, weekday = day)
        store.save(rule)
        store.save(scheduled)
        store.save(category)
        store.save(scheduledCategory)
        store.resetUsage(scheduled.id, usedMs, localDayStart(now))
        store.snooze(scheduled.id, 60_000L, BlockMode.SOFT, enabled = true, now = now)

        val reloaded = RuleStore(context)
        assertEquals(setOf(rule, scheduled), reloaded.allRules().toSet())
        assertEquals(setOf(category, scheduledCategory), reloaded.allCategoryRules().toSet())
        assertEquals(rule.packages, scheduled.packages)
        assertEquals(scheduledCategory.id, scheduledCategory.asAppRule().id)
        assertEquals(usedMs, reloaded.usageOffset(scheduled.id, now))
        assertEquals(0L, reloaded.usageOffset(rule.id, now))
        assertEquals(360_000L, reloaded.snoozeThreshold(scheduled.id, now))
        assertNull(reloaded.snoozeThreshold(rule.id, now))

        reloaded.removeCategory(category.category, weekday = day)
        assertEquals(listOf(category), reloaded.allCategoryRules())
    }

    @Test fun aLockedWeekdayCannotBeMovedToAnotherDayViaRestore() {
        val now = System.currentTimeMillis()
        val day = Weekday.today(now)
        val otherDay = Weekday.entries.first { it != day }
        val hard = rule.copy(mode = BlockMode.HARD, weekday = day)
        val future = hard.copy(weekday = otherDay)
        store.saveSettings(OfficerSettings(hardProtection = HardProtection.UNTIL_MIDNIGHT))
        store.save(hard)
        store.save(future)
        store.noteHardLimitReached(hard.effectiveOn(day), usedMs, now)

        store.remove(future.id)
        val before = store.backupRules()
        val rescheduled = hard.copy(scheduledDays = setOf(otherDay))
        assertTrue(runCatching {
            store.save(rescheduled, HardChangeApproval("UNLOCK"))
        }.exceptionOrNull() is HardChangeLocked)
        val result = runCatching {
            store.restoreRules(before.copy(apps = listOf(rescheduled)), HardChangeApproval("UNLOCK")) {
                fail("A blocked restore must not change history.")
            }
        }

        assertTrue(result.exceptionOrNull() is HardChangeLocked)
        assertEquals(listOf(hard), store.allRules())
    }

    @Test fun partialRestoreKeepsUnselectedRulesAndSettings() {
        store.save(rule)
        val newSettings = OfficerSettings(theme = ThemeMode.DARK)
        val imported = rule.copy(weekday = Weekday.WEDNESDAY)
        store.restoreRules(backup = null, settings = newSettings) {}
        assertEquals(listOf(rule), store.allRules())

        store.restoreRules(backup = RuleBackup(listOf(imported), emptyList(), OfficerSettings()), settings = null) {}
        assertEquals(listOf(imported), store.allRules())
        assertEquals(newSettings, store.settings())
    }
}
