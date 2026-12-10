package com.mediarenamer.app

import android.content.Context
import android.content.res.Configuration

/** User-selectable appearance. Default is [SYSTEM]. */
enum class ThemeMode(val label: String) {
    SYSTEM("Follow system"), LIGHT("Light"), DARK("Dark");

    companion object {
        /** Unknown or missing stored values fall back to [SYSTEM]. */
        fun parse(s: String?): ThemeMode = values().firstOrNull { it.name == s } ?: SYSTEM
    }

    /** Whether the dark palette applies, given whether the system is currently in night mode. */
    fun isDark(systemNight: Boolean): Boolean = when (this) { SYSTEM -> systemNight; LIGHT -> false; DARK -> true }
}

object Appearance {
    fun systemNight(c: Context): Boolean =
        (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun themeRes(dark: Boolean): Int = if (dark) R.style.AppTheme_Dark else R.style.AppTheme_Light

    /** WCAG 2.x contrast ratio between two opaque 0xRRGGBB colors. */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a); val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun luminance(rgb: Int): Double {
        fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch((rgb shr 16) and 0xFF) + 0.7152 * ch((rgb shr 8) and 0xFF) + 0.0722 * ch(rgb and 0xFF)
    }
}

/** Non-secret app settings. Kept apart from credentials. */
interface SettingsStore {
    fun themeMode(): ThemeMode
    fun setThemeMode(mode: ThemeMode)

    /** Rename sibling .srt subtitles together with their video. Default on. */
    fun renameSubtitles(): Boolean
    fun setRenameSubtitles(enabled: Boolean)
}

class PrefsSettingsStore(context: Context) : SettingsStore {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
    override fun themeMode() = ThemeMode.parse(prefs.getString("theme_mode", null))
    override fun setThemeMode(mode: ThemeMode) { prefs.edit().putString("theme_mode", mode.name).apply() }
    override fun renameSubtitles() = prefs.getBoolean("rename_subtitles", true)
    override fun setRenameSubtitles(enabled: Boolean) { prefs.edit().putBoolean("rename_subtitles", enabled).apply() }
}
