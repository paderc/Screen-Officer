package com.example.screenofficer

enum class ThemeMode(val label: String, val darkMode: Boolean?, val hidden: Boolean = false) {
    SYSTEM("System", null),
    LIGHT("Light", false),
    DARK("Dark", true),
    MIDNIGHT("Midnight", true, hidden = true),
    SUNSET("Sunset", false, hidden = true),
}

enum class SoftExtension(val minutes: Int) {
    NONE(0), ONE_MINUTE(1), FIVE_MINUTES(5), TEN_MINUTES(10),
}

/** Ordered by the protection required to relax a hard limit. */
enum class HardProtection { CONFIRM, TYPE_UNLOCK, UNTIL_MIDNIGHT }

data class OfficerSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val softExtension: SoftExtension = SoftExtension.FIVE_MINUTES,
    val hardProtection: HardProtection = HardProtection.TYPE_UNLOCK,
    val extraThemesUnlocked: Boolean = false,
)

data class HardChangeApproval(val text: String = "")

class HardChangeRequired(val protection: HardProtection) :
    IllegalStateException("Confirm this change to your hard limit.")

class HardChangeLocked :
    IllegalStateException("A hard limit is locked until midnight.")
