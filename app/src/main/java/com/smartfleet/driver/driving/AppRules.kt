package com.smartfleet.driver.driving

/** What kind of app it is, in words for the report, and whether it may be in front while the car moves. */
enum class AppGroup(val text: String, val allowed: Boolean) {
    MAPS("maps", true),
    CAR("car screen", true),
    CALL("phone call", true),
    MUSIC("music", true),
    CHAT("chat", false),
    SOCIAL("social media", false),
    VIDEO("video", false),
    GAME("game", false),
    INTERNET("internet", false),
    OTHER("other app", false),
    BY_HAND("allowed by hand", true),
    BLOCKED("forbidden by hand", false)
}

data class FrontApp(val packageName: String, val label: String, val group: AppGroup)

/**
 * Decides whether an app is fine while driving. Known apps come first, then the category that the app's maker gave it.
 * Everything that is not maps, car, call or music is not allowed, like on the Smart Fleet server.
 * No Android classes here, so it can be tested on a PC: see app/src/test.
 */
class AppRules(private val allowedByHand: Set<String> = emptySet(), private val blockedByHand: Set<String> = emptySet()) {

    /** [category]: maps, audio, social, video, game, productivity or other, as ForegroundAppTracker reports it. */
    fun groupOf(packageName: String, category: String): AppGroup {
        if (packageName in blockedByHand) return AppGroup.BLOCKED
        if (packageName in allowedByHand) return AppGroup.BY_HAND
        return byDefault(packageName, category)
    }

    /** The built-in list, without the choices that were made on this phone. */
    fun byDefault(packageName: String, category: String): AppGroup {
        return KNOWN[packageName] ?: when (category) {
            "maps" -> AppGroup.MAPS
            "audio" -> AppGroup.MUSIC
            "social" -> AppGroup.SOCIAL
            "video" -> AppGroup.VIDEO
            "game" -> AppGroup.GAME
            else -> AppGroup.OTHER
        }
    }

    private companion object {
        val KNOWN: Map<String, AppGroup> = buildMap {
            fun known(group: AppGroup, vararg packages: String) = packages.forEach { this[it] = group }
            known(
                AppGroup.MAPS, "com.google.android.apps.maps", "com.google.android.apps.mapslite", "com.waze",
                "com.here.app.maps", "com.sygic.aura", "com.huawei.maps.app", "net.osmand", "net.osmand.plus",
                "app.organicmaps", "com.mapswithme.maps.pro", "ru.yandex.yandexnavi", "ru.yandex.yandexmaps"
            )
            known(AppGroup.CAR, "com.google.android.projection.gearhead", "com.smartfleet.driver")
            known(
                AppGroup.CALL, "com.google.android.dialer", "com.android.dialer", "com.android.incallui", "com.android.phone",
                "com.android.server.telecom", "com.samsung.android.dialer", "com.samsung.android.incallui"
            )
            known(
                AppGroup.MUSIC, "com.spotify.music", "com.anghami", "com.google.android.apps.youtube.music",
                "com.soundcloud.android", "deezer.android.app", "com.sec.android.app.music"
            )
            known(
                AppGroup.CHAT, "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.telegram.messenger.web",
                "com.facebook.orca", "com.facebook.mlite", "com.viber.voip", "com.imo.android.imoim", "com.discord",
                "org.thoughtcrime.securesms", "com.google.android.apps.messaging", "com.samsung.android.messaging",
                "com.android.mms", "com.skype.raider", "com.microsoft.teams", "com.Slack", "com.tencent.mm",
                "jp.naver.line.android", "com.google.android.gm", "com.microsoft.office.outlook"
            )
            known(
                AppGroup.SOCIAL, "com.facebook.katana", "com.facebook.lite", "com.instagram.android", "com.instagram.lite",
                "com.instagram.barcelona", "com.zhiliaoapp.musically", "com.zhiliaoapp.musically.go", "com.ss.android.ugc.trill",
                "com.snapchat.android", "com.twitter.android", "com.linkedin.android", "com.pinterest",
                "com.reddit.frontpage", "com.tumblr"
            )
            known(
                AppGroup.VIDEO, "com.google.android.youtube", "com.netflix.mediaclient", "net.mbc.shahid",
                "tv.twitch.android.app", "org.videolan.vlc", "com.amazon.avod.thirdpartyclient"
            )
            known(
                AppGroup.INTERNET, "com.android.chrome", "org.mozilla.firefox", "com.opera.browser", "com.opera.mini.native",
                "com.sec.android.app.sbrowser", "com.microsoft.emmx", "com.brave.browser", "com.google.android.googlequicksearchbox"
            )
        }
    }
}
