package com.example.screenofficer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockPolicyTest {
    private val rule = AppRule("app.one", "One", limitMinutes = 30)
    private val group = LimitTarget(
        rule.copy(packageName = "group.test", sharedApps = mapOf("app.one" to "One", "app.two" to "Two")),
    )
    private val sharedUsage = mapOf("app.one" to 20 * 60_000L, "app.two" to 10 * 60_000L)

    @Test fun sharedAllowanceUsesTheSumOfItsMembersOnly() {
        val usage = sharedUsage + ("app.three" to 30 * 60_000L)

        assertEquals(group, BlockPolicy.exceededLimit(listOf(group), "app.one", usage) { null })
        assertEquals(group, BlockPolicy.exceededLimit(listOf(group), "app.two", usage) { null })
        assertNull(BlockPolicy.exceededLimit(listOf(group), "app.three", usage) { null })
        assertNull(BlockPolicy.exceededLimit(listOf(group), "app.one", usage) { 35 * 60_000L })
    }

    @Test fun anOverlappingLimitCanBlockEvenWhenAnotherIsUnderItsThreshold() {
        val individual = LimitTarget(rule)

        assertEquals(group, BlockPolicy.exceededLimit(listOf(individual, group), "app.one", sharedUsage) { null })
    }

    @Test fun aReachedHardLimitTakesPriorityOverASoftLimit() {
        val hard = LimitTarget(rule.copy(mode = BlockMode.HARD, limitMinutes = 10))

        assertEquals(hard, BlockPolicy.exceededLimit(listOf(group, hard), "app.one", sharedUsage) { null })
    }
    private val limitMs = 30 * 60_000L

    @Test fun aCategoryBlocksAtTheCombinedLimitOfItsMatchingApps() {
        val games = CategoryRule(AppCategoryPreset.GAMES, limitMinutes = 1)
        val first = TrackedApp("test.game.one", "First game", setOf(AppCategoryPreset.GAMES))
        val second = TrackedApp("test.game.two", "Second game", setOf(AppCategoryPreset.GAMES))
        val unrelated = TrackedApp("test.notes", "Notes")
        val target = games.asTarget(listOf(first, second, unrelated))
        val usage = mapOf(
            first.packageName to 30_000L,
            second.packageName to 29_999L,
            unrelated.packageName to 60_000L,
        )

        assertNull(BlockPolicy.exceededLimit(listOf(target), second.packageName, usage) { null })
        val atLimit = usage + (second.packageName to 30_000L)
        assertEquals(target, BlockPolicy.exceededLimit(listOf(target), second.packageName, atLimit) { null })
        assertNull(BlockPolicy.exceededLimit(listOf(target), unrelated.packageName, atLimit) { null })
    }

    @Test fun aCategoryWithNoMatchingAppsCannotBlockAnUnrelatedApp() {
        val unrelated = TrackedApp("test.notes", "Notes")
        val target = CategoryRule(AppCategoryPreset.GAMES, limitMinutes = 1).asTarget(listOf(unrelated))
        val usage = mapOf(unrelated.packageName to 60_000L)

        assertTrue(target.packages.isEmpty())
        assertNull(BlockPolicy.exceededLimit(listOf(target), unrelated.packageName, usage) { null })
    }

    @Test fun aPausedCategoryDoesNotOverrideAnActiveAppLimit() {
        val app = TrackedApp(rule.packageName, rule.label, setOf(AppCategoryPreset.GAMES))
        val paused = CategoryRule(AppCategoryPreset.GAMES, limitMinutes = 1, mode = BlockMode.HARD, enabled = false)
            .asTarget(listOf(app))
        val active = LimitTarget(rule)
        val usage = mapOf(app.packageName to limitMs)

        assertEquals(active, BlockPolicy.exceededLimit(listOf(paused, active), app.packageName, usage) { null })
    }

    @Test fun blocksAtExactlyTheLimit() {
        assertFalse(BlockPolicy.shouldBlock(rule, limitMs - 1, null))
        assertTrue(BlockPolicy.shouldBlock(rule, limitMs, null))
        assertTrue(BlockPolicy.shouldBlock(rule, limitMs + 1, null))
    }

    @Test fun pausedRuleNeverBlocks() {
        assertFalse(BlockPolicy.shouldBlock(rule.copy(enabled = false), limitMs * 10, null))
    }

    @Test fun softBlockRespectsFiveMoreMinutesOfUsage() {
        val extension = limitMs + 300_000L
        assertFalse(BlockPolicy.shouldBlock(rule, limitMs, extension))
        assertFalse(BlockPolicy.shouldBlock(rule, extension - 1, extension))
        assertTrue(BlockPolicy.shouldBlock(rule, extension, extension))
    }

    @Test fun expiredSnoozeRestoresDailyLimit() {
        assertTrue(BlockPolicy.shouldBlock(rule, limitMs, null))
    }

    @Test fun snoozeCannotReduceTheSavedDailyGoal() {
        assertFalse(BlockPolicy.shouldBlock(rule, limitMs - 1, limitMs - 100))
    }

    @Test fun hardBlockIgnoresAnySoftSnoozeState() {
        assertTrue(BlockPolicy.shouldBlock(rule.copy(mode = BlockMode.HARD), limitMs, limitMs * 10))
    }

    @Test fun selectedWeekdaysShareALimitWithAnOptionalDaySpecificDuration() {
        val scheduled = rule.copy(
            weekdayLimits = mapOf(Weekday.MONDAY to 10),
            scheduledDays = setOf(Weekday.MONDAY, Weekday.TUESDAY),
        )
        assertTrue(scheduled.appliesOn(Weekday.MONDAY))
        assertTrue(scheduled.appliesOn(Weekday.TUESDAY))
        assertFalse(scheduled.appliesOn(Weekday.WEDNESDAY))
        assertEquals(rule.id, scheduled.id)
        assertTrue(BlockPolicy.shouldBlock(scheduled.effectiveOn(Weekday.MONDAY), 10 * 60_000L, null))
        assertFalse(BlockPolicy.shouldBlock(scheduled.effectiveOn(Weekday.TUESDAY), 10 * 60_000L, null))
        assertFalse(BlockPolicy.shouldBlock(scheduled.effectiveOn(Weekday.WEDNESDAY), limitMs, null))
        val category = CategoryRule(AppCategoryPreset.GAMES, weekdayLimits = scheduled.weekdayLimits)
        assertEquals(10, category.asAppRule().effectiveOn(Weekday.MONDAY).limitMinutes)
    }

    @Test fun aUsageResetOnlyReducesTheMatchingLimitCounter() {
        val individual = LimitTarget(rule)
        val atBothLimits = sharedUsage + ("app.one" to limitMs)

        val exceeded = BlockPolicy.exceededLimit(
            listOf(individual, group), "app.one", atBothLimits,
            usageOffset = { if (it == individual.rule.id) limitMs else 0L },
        ) { null }

        assertEquals(group, exceeded)
        assertEquals(limitMs, individual.usedMs(atBothLimits))
    }

    @Test fun aWeekdayRuleAppliesOnItsDayAlongsideADailyHardLimit() {
        val hard = LimitTarget(rule.copy(mode = BlockMode.HARD))
        val monday = LimitTarget(rule.copy(limitMinutes = 5, weekday = Weekday.MONDAY))
        val limits = listOf(hard, monday)
        val pastWeekdayLimit = mapOf(rule.packageName to 10 * 60_000L)
        val pastBothLimits = mapOf(rule.packageName to limitMs)

        val mondayLimits = limits.filter { it.rule.appliesOn(Weekday.MONDAY) }
        val tuesdayLimits = limits.filter { it.rule.appliesOn(Weekday.TUESDAY) }
        assertEquals(monday, BlockPolicy.exceededLimit(mondayLimits, rule.packageName, pastWeekdayLimit) { null })
        assertNull(BlockPolicy.exceededLimit(tuesdayLimits, rule.packageName, pastWeekdayLimit) { null })
        assertEquals(hard, BlockPolicy.exceededLimit(mondayLimits, rule.packageName, pastBothLimits) { null })
    }
}
