package ru.kwantix.home

import android.content.Context

/** Что показывать на главном экране лаунчера. */
data class HomePrefs(
    val showHero: Boolean = true,
    val showApps: Boolean = true,
    val showWeather: Boolean = true,
    val showClock: Boolean = true,
    val showScreensaver: Boolean = true
) {
    /** Есть ли на главной хоть один видимый блок (иначе показываем заглушку). */
    val hasVisibleContent: Boolean
        get() = showHero || showApps || showWeather || showClock

    /** Сколько разделов скрыто (для подписи в настройках). */
    val hiddenCount: Int
        get() = listOf(showHero, showApps, showWeather, showClock).count { !it }
}

object HomePrefsStore {
    private const val PREFS = "kwantix_home_prefs"
    private const val KEY_HERO = "show_hero"
    private const val KEY_APPS = "show_apps"
    private const val KEY_WEATHER = "show_weather"
    private const val KEY_CLOCK = "show_clock"
    private const val KEY_SCREENSAVER = "show_screensaver"

    fun load(context: Context): HomePrefs {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return HomePrefs(
            showHero = p.getBoolean(KEY_HERO, true),
            showApps = p.getBoolean(KEY_APPS, true),
            showWeather = p.getBoolean(KEY_WEATHER, true),
            showClock = p.getBoolean(KEY_CLOCK, true),
            showScreensaver = p.getBoolean(KEY_SCREENSAVER, true)
        )
    }

    fun save(context: Context, prefs: HomePrefs) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_HERO, prefs.showHero)
            .putBoolean(KEY_APPS, prefs.showApps)
            .putBoolean(KEY_WEATHER, prefs.showWeather)
            .putBoolean(KEY_CLOCK, prefs.showClock)
            .putBoolean(KEY_SCREENSAVER, prefs.showScreensaver)
            .apply()
    }

    fun reset(context: Context): HomePrefs {
        val defaults = HomePrefs()
        save(context, defaults)
        return defaults
    }
}
