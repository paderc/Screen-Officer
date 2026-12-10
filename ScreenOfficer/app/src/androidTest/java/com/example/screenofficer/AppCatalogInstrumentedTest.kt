package com.example.screenofficer

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppCatalogInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun eligibleInstalledAppsCanBeSelectedBeforeGrantingUsageAccess() {
        assumeFalse("Run on a test device with Usage Access off", UsageRepository(context).hasAccess())
        val protected = SafetyApps.protectedPackages(context)
        val launchable = context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0,
        ).map { it.activityInfo.packageName }.toSet()
        val eligible = launchable.filter { it !in protected && !it.contains("gov") }
        assumeTrue("Install at least one eligible launchable app", eligible.isNotEmpty())

        val available = AppCatalog(context).loadApps().map { it.packageName }.toSet()

        assertTrue("The picker must list eligible apps without Usage Access", available.containsAll(eligible))
        assertTrue("The picker must exclude essential phone controls", available.intersect(protected).isEmpty())
    }

    @Test fun categoryLimitIncludesManuallyAssignedInstalledApp() {
        val catalog = AppCatalog(context)
        val store = RuleStore(context)
        val category = AppCategoryPreset.STREAMING
        val eligible = catalog.loadApps().firstOrNull { category !in it.categories }
        assumeTrue("Install an eligible app outside the streaming category", eligible != null)
        assumeTrue("Use a test device with no streaming limit", store.allCategoryRules().none { it.category == category })
        val app = requireNotNull(eligible)
        val original = store.categoryMembers(category)
        try {
            store.saveCategoryMembers(category, original + app.packageName)
            val catalogWithAssignment = catalog.loadApps()
            val updated = catalogWithAssignment.single { it.packageName == app.packageName }
            assertTrue(category in updated.categories)
            assertTrue(category !in updated.builtInCategories)
            assertTrue(app.packageName in CategoryRule(category).asTarget(catalogWithAssignment).packages)
        } finally {
            store.saveCategoryMembers(category, original)
        }
    }
}
