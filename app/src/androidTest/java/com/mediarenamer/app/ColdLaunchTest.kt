package com.mediarenamer.app

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test

/** Regression for the alpha.2 startup NPE in applySystemBars: cold-launch every activity in every theme. */
class ColdLaunchTest {
    private val ctx: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun launchesInEveryTheme() {
        val store = PrefsSettingsStore(ctx)
        val original = store.themeMode()
        try {
            for (mode in ThemeMode.values()) {
                store.setThemeMode(mode)
                for (cls in listOf(MainActivity::class.java, SettingsActivity::class.java)) {
                    ActivityScenario.launch<android.app.Activity>(Intent(ctx, cls)).close()
                }
            }
        } finally { store.setThemeMode(original) }
    }
}
