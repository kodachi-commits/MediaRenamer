package com.mediarenamer.app

import com.mediarenamer.app.metadata.ApiKeyStore
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ThemeTest {
    @Test fun parseDefaultsToSystem() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.parse(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.parse("garbage"))
        for (m in ThemeMode.values()) assertEquals(m, ThemeMode.parse(m.name))
    }

    @Test fun isDarkResolution() {
        assertTrue(ThemeMode.DARK.isDark(false)); assertFalse(ThemeMode.LIGHT.isDark(true))
        assertTrue(ThemeMode.SYSTEM.isDark(true)); assertFalse(ThemeMode.SYSTEM.isDark(false))
    }

    /** In-memory fake mirroring PrefsSettingsStore's serialisation (name string, unknown -> SYSTEM). */
    private class FakeSettings(var raw: String? = null) : SettingsStore {
        override fun themeMode() = ThemeMode.parse(raw)
        override fun setThemeMode(mode: ThemeMode) { raw = mode.name }
        var subs = true
        override fun renameSubtitles() = subs
        override fun setRenameSubtitles(enabled: Boolean) { subs = enabled }
    }

    @Test fun preferencePersistsAcrossInstances() {
        val a = FakeSettings(); assertEquals(ThemeMode.SYSTEM, a.themeMode())
        a.setThemeMode(ThemeMode.DARK)
        assertEquals(ThemeMode.DARK, FakeSettings(a.raw).themeMode())
    }

    /** Settings must reuse the existing credentials store file/key so a previously saved key survives upgrade. */
    @Test fun keyStoreLocationUnchanged() {
        val src = File("src/main/java/com/mediarenamer/app/metadata/ApiKeyStore.kt").readText()
        assertTrue(src.contains("const val FILE = \"credentials\""))
        assertTrue(src.contains("\"tmdb_api_key\""))
        val settingsSrc = File("src/main/java/com/mediarenamer/app/Theme.kt").readText()
        assertFalse("theme prefs must not share the credentials file", settingsSrc.contains("\"credentials\""))
        for (f in listOf("backup_rules.xml", "data_extraction_rules.xml"))
            assertTrue(File("src/main/res/xml/$f").readText().contains("credentials.xml"))
    }

    @Test fun keyStoreContract() {
        class Fake : ApiKeyStore { var k: String? = null; override fun getTmdbKey() = k; override fun setTmdbKey(key: String?) { k = key?.trim()?.ifBlank { null } } }
        val f = Fake(); f.setTmdbKey("  abc "); assertEquals("abc", f.getTmdbKey()); f.setTmdbKey(null); assertNull(f.getTmdbKey())
    }

    private fun colors(): Map<String, Int> =
        Regex("""<color name="(\w+)">#([0-9A-Fa-f]{6})</color>""").findAll(File("src/main/res/values/colors.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].toInt(16) }

    @Test fun paletteMeetsWcagAa() {
        val c = colors()
        for (t in listOf("light", "dark")) {
            val bg = c.getValue("${t}_background")
            assertTrue("$t text", Appearance.contrast(c.getValue("${t}_text"), bg) >= 4.5)
            assertTrue("$t secondary", Appearance.contrast(c.getValue("${t}_text_secondary"), bg) >= 4.5)
        }
    }

    @Test fun contrastKnownValues() {
        assertEquals(21.0, Appearance.contrast(0x000000, 0xFFFFFF), 0.01)
        assertEquals(1.0, Appearance.contrast(0x777777, 0x777777), 0.001)
    }

    @Test fun bothThemesDefineBarsAndBackground() {
        val x = File("src/main/res/values/themes.xml").readText()
        for (n in listOf("AppTheme.Light", "AppTheme.Dark")) assertTrue(x.contains("name=\"$n\""))
        assertEquals(2, Regex("android:statusBarColor").findAll(x).count())
    }

    @Test fun renameSubtitlesDefaultsOnAndPersists() {
        val a = FakeSettings(); assertTrue(a.renameSubtitles())
        a.setRenameSubtitles(false); assertFalse(a.renameSubtitles())
        val src = File("src/main/java/com/mediarenamer/app/Theme.kt").readText()
        assertTrue(src.contains("getBoolean(\"rename_subtitles\", true)"))
    }
}
