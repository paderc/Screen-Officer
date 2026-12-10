package com.example.screenofficer

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.swipeUp
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LimitAccessibilityInstrumentedTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun limitEditorExposesLabelValidationAndSaveAction() {
        val store = RuleStore(compose.activity.applicationContext)
        val category = AppCategoryPreset.GAMES
        assumeTrue("Use a test device with no existing Games limit.", store.allCategoryRules().none { it.category == category })

        try {
            compose.onNodeWithText("Add a limit").performScrollTo().performClick()
            compose.onNodeWithText("Choose apps")
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                .assertIsDisplayed()
            compose.onNodeWithText("Games").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithText("Limit all games apps together").performScrollTo().performClick()

            val today = Weekday.today()
            val unscheduled = Weekday.entries.first { it != today }
            Weekday.entries.forEach { day ->
                compose.onNodeWithContentDescription(day.title).performScrollTo().assertIsSelected()
            }
            compose.onNodeWithContentDescription(unscheduled.title).performScrollTo().performClick().assertIsNotSelected()
            compose.onNodeWithText("Open time picker").performScrollTo().performClick()
            compose.onNodeWithText("Set daily limit").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            compose.onNode(hasText("Limit name") and hasSetTextAction()).performScrollTo().performTextReplacement("Game time")

            val duration = compose.onNode(hasText("Daily limit in minutes") and hasSetTextAction())
            duration.performScrollTo().performTextReplacement("0")
            compose.onNodeWithText("Save limit").assertIsDisplayed().performClick()
            duration.performScrollTo().assert(
                SemanticsMatcher.expectValue(SemanticsProperties.Error, "Enter a whole number from 1 to 1440."),
            )
            assertEquals(0, store.allCategoryRules().count { it.category == category })

            duration.performTextReplacement("60")
            compose.onNodeWithText("Save limit").assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Shared limit saved for Game time.").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Game time").performScrollTo().assertIsDisplayed()
            val saved = store.allCategoryRules().single { it.category == category }
            assertEquals("Game time", saved.label)
            assertEquals(60, saved.limitMinutes)
            assertEquals(Weekday.entries.toSet() - unscheduled, saved.days)

            compose.onNodeWithContentDescription("Previous week").assertDoesNotExist()
            compose.onNodeWithText("Weekdays").performClick()
            compose.onNodeWithText("Add a limit").assertDoesNotExist()
            val weekdayBounds = Weekday.entries.map { day ->
                compose.onNodeWithContentDescription(day.title).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            }
            assertEquals("All seven weekdays should share one row", 1, weekdayBounds.map { it.top }.distinct().size)
            assertTrue(
                "Weekday selectors should not overlap",
                weekdayBounds.sortedBy { it.left }.zipWithNext().all { (first, second) -> first.right <= second.left },
            )
            compose.onNodeWithContentDescription(today.title).assertIsSelected()
            compose.onNodeWithText("Set time").performScrollTo().performClick()
            compose.onNodeWithText("${today.title} limit").assertIsDisplayed()
            onView(withContentDescription("Minutes")).inRoot(isDialog()).perform(swipeUp())
            compose.onNodeWithText("Apply time").performClick()
            compose.waitUntil(5_000) {
                store.allCategoryRules().single { it.category == category }.weekdayLimits.containsKey(today)
            }
            val edited = store.allCategoryRules().single { it.category == category }
            assertTrue(edited.limitFor(today) > 60)
            assertEquals(60, edited.limitMinutes)
            assertEquals(setOf(today), edited.weekdayLimits.keys)
        } finally {
            store.removeCategory(category)
        }
    }
}
