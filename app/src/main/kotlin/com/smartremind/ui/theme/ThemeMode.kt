package com.smartremind.ui.theme

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import com.smartremind.R

/**
 * User's theme choice. Applied through [AppCompatDelegate.setDefaultNightMode] — the same mechanism
 * the app already uses for language — so both the AppCompat DayNight theme and Compose's
 * isSystemInDarkTheme() honor it, with no change to [SmartRemindTheme]. Persisted in a small
 * SharedPreferences so it survives cold starts (AppCompat does not persist the night mode itself).
 */
enum class ThemeMode(val nightMode: Int, val labelRes: Int) {
    SYSTEM(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, R.string.theme_system),
    LIGHT(AppCompatDelegate.MODE_NIGHT_NO, R.string.theme_light),
    DARK(AppCompatDelegate.MODE_NIGHT_YES, R.string.theme_dark);

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.name == key } ?: SYSTEM
    }
}

class ThemeModeStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var mode: ThemeMode
        get() = ThemeMode.fromKey(prefs.getString(KEY, null))
        set(value) { prefs.edit().putString(KEY, value.name).apply() }

    /** Apply the stored choice app-wide. Safe to call from Application.onCreate. */
    fun apply() = AppCompatDelegate.setDefaultNightMode(mode.nightMode)

    private companion object {
        const val PREFS = "smartremind_theme"
        const val KEY = "theme_mode"
    }
}
