package com.mediarenamer.app

import android.app.Activity
import android.app.AlertDialog
import android.content.res.Configuration
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.*
import com.mediarenamer.app.metadata.ApiKeyStore
import com.mediarenamer.app.metadata.PrivateApiKeyStore

/**
 * Settings: TMDB key (masked, explicit save/remove, saved value never displayed or logged) and
 * appearance. Reuses the existing [PrivateApiKeyStore] file, so a key saved by earlier builds is kept.
 */
class SettingsActivity : Activity() {
    private lateinit var store: ApiKeyStore
    private lateinit var settings: SettingsStore
    private lateinit var status: TextView
    private lateinit var input: EditText
    private var shown = false
    private var dark = false

    override fun onCreate(savedInstanceState: Bundle?) {
        settings = PrefsSettingsStore(this)
        dark = applyTheme(settings.themeMode())
        super.onCreate(savedInstanceState)
        applySystemBars(dark)
        store = PrivateApiKeyStore(this)
        val pad = 24
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        fun heading(t: String) = TextView(this).apply { text = t; textSize = 18f; setPadding(0, 24, 0, 8); if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }
        layout.addView(TextView(this).apply { text = "Settings"; textSize = 22f; if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })

        layout.addView(heading("TMDB API key (v3)"))
        status = TextView(this)
        layout.addView(status)
        input = EditText(this).apply {
            hint = "Enter TMDB API key"
            contentDescription = "TMDB API key"
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setSingleLine()
        }
        applyMask()
        layout.addView(input)
        val toggle = CheckBox(this).apply { text = "Show key being typed"; setOnCheckedChangeListener { _, c -> shown = c; applyMask() } }
        layout.addView(toggle)
        layout.addView(LinearLayout(this).apply {
            addView(Button(context).apply { text = "Save key"; setOnClickListener {
                val k = input.text.toString().trim()
                if (k.isEmpty()) { Toast.makeText(context, "Enter a key first", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                store.setTmdbKey(k); input.setText(""); updateStatus()
                Toast.makeText(context, "Key saved", Toast.LENGTH_SHORT).show()
            } })
            addView(Button(context).apply { text = "Remove key"; setOnClickListener {
                if (store.getTmdbKey() == null) { input.setText(""); return@setOnClickListener }
                AlertDialog.Builder(context).setTitle("Remove saved TMDB key?")
                    .setMessage("Movie lookups will stop working until you save a key again.")
                    .setPositiveButton("Remove") { _, _ -> store.setTmdbKey(null); input.setText(""); updateStatus() }
                    .setNegativeButton("Cancel", null).show()
            } })
        })
        layout.addView(TextView(this).apply { text = "The key is stored only in this app's private storage, is excluded from backup and device transfer, and is never logged or shown again after saving." })

        layout.addView(heading("Appearance"))
        val group = RadioGroup(this)
        val ids = HashMap<Int, ThemeMode>()
        for (m in ThemeMode.values()) {
            val rb = RadioButton(this).apply { text = m.label; id = View.generateViewId() }
            ids[rb.id] = m; group.addView(rb)
            if (m == settings.themeMode()) group.check(rb.id)
        }
        group.setOnCheckedChangeListener { _, id ->
            val m = ids[id] ?: return@setOnCheckedChangeListener
            if (m != settings.themeMode()) { settings.setThemeMode(m); recreate() }
        }
        layout.addView(group)

        layout.addView(heading("Subtitles"))
        layout.addView(CheckBox(this).apply {
            text = "Rename associated subtitles"
            isChecked = settings.renameSubtitles()
            setOnCheckedChangeListener { _, c -> settings.setRenameSubtitles(c) }
        })
        layout.addView(TextView(this).apply { text = "When on, sibling .srt files named like the video (optionally with a language, forced or SDH suffix) are renamed with it and listed in the preview. Ambiguous matches are left untouched." })

        layout.addView(heading("About"))
        val v = try { packageManager.getPackageInfo(packageName, 0).let { "${it.versionName} (code ${it.longVersionCode})" } } catch (e: Exception) { "unknown" }
        layout.addView(TextView(this).apply { text = "MediaRenamer version $v" })

        if (Insets.needsManualInsets(android.os.Build.VERSION.SDK_INT)) {
            layout.setOnApplyWindowInsetsListener { view, w ->
                val b = w.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                val sdk = android.os.Build.VERSION.SDK_INT
                view.setPadding(Insets.padding(sdk, pad, b.left), Insets.padding(sdk, pad, b.top), Insets.padding(sdk, pad, b.right), Insets.padding(sdk, pad, b.bottom))
                android.view.WindowInsets.CONSUMED
            }
        }
        setContentView(ScrollView(this).apply { isFillViewport = true; fitsSystemWindows = false; addView(layout) })
        layout.requestApplyInsets()
        updateStatus()
    }

    private fun applyMask() {
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            (if (shown) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD)
        input.setSelection(input.text.length)
    }

    private fun updateStatus() {
        status.text = if (store.getTmdbKey() != null) "A key is saved (hidden). Enter a new one and tap Save to replace it."
        else "No key saved. TV lookups use TVmaze; movie lookups need a TMDB key."
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (settings.themeMode() == ThemeMode.SYSTEM && settings.themeMode().isDark(Appearance.systemNight(this)) != dark) recreate()
    }
}
