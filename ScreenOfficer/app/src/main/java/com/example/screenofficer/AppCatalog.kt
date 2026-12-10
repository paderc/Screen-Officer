package com.example.screenofficer

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.util.Locale

/** Lists eligible launchable apps independently of Usage Access. */
class AppCatalog(private val context: Context, private val store: RuleStore = RuleStore(context)) {
    fun loadApps(): List<TrackedApp> {
        val protectedPackages = SafetyApps.protectedPackages(context)
        val memberships = store.categoryMemberships()
        return context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            PackageManager.MATCH_ALL
        )
            .filter {
                val packageName = it.activityInfo.packageName
                packageName !in protectedPackages && !packageName.contains("gov")
            }
            .map {
                val packageName = it.activityInfo.packageName
                val appInfo = it.activityInfo.applicationInfo
                val builtInCategories = AppCategoryClassifier.categoriesFor(
                    packageName,
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) appInfo.category else -1,
                )
                TrackedApp(
                    packageName = packageName,
                    label = it.loadLabel(context.packageManager).toString(),
                    categories = builtInCategories + memberships.filterValues { packageName in it }.keys,
                    builtInCategories = builtInCategories,
                )
            }
            .distinctBy { it.packageName }
            .sortedWith(compareBy { it.label.lowercase(Locale.getDefault()) })
            .toList()
    }
}

object SafetyApps {
    fun isProtected(context: Context, packageName: String): Boolean =
        packageName in protectedPackages(context)

    // Resolve on demand so newly installed launchers and dialers are protected too.
    internal fun protectedPackages(context: Context): Set<String> = buildSet {
        add(context.packageName)
        addAll(listOf(
            "android", "com.android.systemui", "com.android.settings",
            "com.android.phone", "com.android.server.telecom",
            "com.android.emergency", "com.android.permissioncontroller",
            "com.google.android.permissioncontroller", "com.android.packageinstaller",
            "com.google.android.packageinstaller", "com.samsung.android.packageinstaller",
        ))
        val intents = listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            Intent(Intent.ACTION_DIAL),
            Intent(Settings.ACTION_SETTINGS),
            Intent("android.intent.action.EMERGENCY_DIAL"),
        )
        intents.forEach { intent ->
            context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
                .forEach { add(it.activityInfo.packageName) }
        }
    }
}

object PermissionAccess {
    fun openAccessibilitySettings(context: Context) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        } catch (_: ActivityNotFoundException) {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }
    fun openUsageSettings(context: Context) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        } catch (_: ActivityNotFoundException) {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }
}
