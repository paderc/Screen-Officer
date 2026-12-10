package com.example.screenofficer

import android.content.pm.ApplicationInfo
import java.util.Locale

/**
 * Friendly groups for the app picker. Android only supplies a reliable category for
 * some apps, so common package families fill in the gaps for the useful presets.
 */
enum class AppCategoryPreset(val title: String) {
    SOCIAL_MEDIA("Social media"),
    GAMES("Games"),
    STREAMING("Video & streaming"),
    MESSAGING("Messaging"),
    SHOPPING("Shopping"),
}

object AppCategoryClassifier {
    fun categoriesFor(packageName: String, androidCategory: Int): Set<AppCategoryPreset> {
        val normalized = packageName.lowercase(Locale.ROOT)
        return buildSet {
            if (androidCategory == ApplicationInfo.CATEGORY_GAME || normalized.matchesFamily(GAME_PACKAGES)) {
                add(AppCategoryPreset.GAMES)
            }
            if (androidCategory == ApplicationInfo.CATEGORY_SOCIAL || normalized.matchesFamily(SOCIAL_PACKAGES)) {
                add(AppCategoryPreset.SOCIAL_MEDIA)
            }
            if (androidCategory == ApplicationInfo.CATEGORY_VIDEO || normalized.matchesFamily(STREAMING_PACKAGES)) {
                add(AppCategoryPreset.STREAMING)
            }
            if (normalized.matchesFamily(MESSAGING_PACKAGES)) add(AppCategoryPreset.MESSAGING)
            if (normalized.matchesFamily(SHOPPING_PACKAGES)) add(AppCategoryPreset.SHOPPING)
        }
    }

    private fun String.matchesFamily(packages: Set<String>) =
        packages.any { this == it || startsWith("$it.") }

    private val GAME_PACKAGES = setOf(
        "com.supercell", "com.king", "com.mojang.minecraftpe", "com.roblox.client",
        "com.epicgames.fortnite", "com.innersloth.spacemafia", "com.nianticlabs.pokemongo",
    )
    private val SOCIAL_PACKAGES = setOf(
        "com.instagram", "com.facebook", "com.twitter", "com.x",
        "com.reddit", "com.snapchat", "com.linkedin", "com.pinterest", "com.tumblr",
        "com.threads", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
        "xyz.blueskyweb.app", "org.joinmastodon.android", "com.vkontakte.android",
    )
    private val STREAMING_PACKAGES = setOf(
        "com.netflix", "com.google.android.youtube", "com.google.android.apps.youtube",
        "com.disney", "com.amazon.avod", "tv.twitch", "com.hbo", "com.wbd.stream",
        "com.spotify", "com.soundcloud.android", "deezer.android.app", "com.apple.android.music",
        "com.crunchyroll.crunchyroid", "com.hulu", "com.canalplus", "pl.tvn.player",
    )
    private val MESSAGING_PACKAGES = setOf(
        "com.whatsapp", "org.telegram", "com.discord", "com.slack", "com.facebook.orca",
        "com.google.android.apps.messaging", "com.viber", "com.skype", "org.thoughtcrime.securesms",
        "com.microsoft.teams", "jp.naver.line.android", "com.tencent.mm", "com.samsung.android.messaging",
    )
    private val SHOPPING_PACKAGES = setOf(
        "com.amazon", "com.ebay", "com.etsy", "com.alibaba", "com.shein", "com.temu",
        "com.einnovation.temu", "com.vinted", "pl.allegro", "pl.olx", "com.zalando",
        "com.trendyol", "com.wallapop",
    )
}
