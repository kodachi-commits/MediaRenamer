package com.mediarenamer.app
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.widget.*
import com.mediarenamer.app.metadata.*

/** Read-only preview: shows filename hints and metadata candidates. Never renames files. */
class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var keyStatus: TextView
    private lateinit var keyInput: EditText
    private lateinit var store: ApiKeyStore
    private lateinit var controller: PreviewController
    private var lookup: MetadataLookup? = null
    private val transport = UrlConnectionTransport()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PrivateApiKeyStore(this)
        controller = PreviewController(
            startLookup = { hint, cb -> currentLookup().lookupAsync(hint, cb) },
            post = { runOnUiThread(it) },
            onChange = { render(it) },
        )
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24,48,24,24) }
        layout.addView(TextView(this).apply { text = "MediaRenamer — identification preview"; textSize = 22f })
        keyStatus = TextView(this)
        keyInput = EditText(this).apply {
            hint = "TMDB API key (v3)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setSingleLine()
        }
        layout.addView(keyStatus)
        layout.addView(keyInput)
        layout.addView(LinearLayout(this).apply {
            addView(Button(context).apply { text = "Save key"; setOnClickListener {
                val k = keyInput.text.toString().trim()
                keyInput.setText("")
                if (k.isNotEmpty()) { store.setTmdbKey(k); keyChanged() }
            } })
            addView(Button(context).apply { text = "Clear key"; setOnClickListener {
                keyInput.setText(""); store.setTmdbKey(null); keyChanged()
            } })
        })
        layout.addView(Button(this).apply { text = "Select media files"; setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "video/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true) }, 1)
        } })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addView(TextView(this).apply { text = "No files modified. Select files to inspect filename hints." })
        layout.addView(ScrollView(this).apply { addView(list) })
        setContentView(layout)
        updateKeyStatus()
    }

    private fun currentLookup(): MetadataLookup = synchronized(this) {
        lookup ?: MetadataLookup(TvmazeClient(transport), store.getTmdbKey()?.let { TmdbClient(transport, it) }).also { lookup = it }
    }

    private fun keyChanged() {
        synchronized(this) { lookup = null }
        updateKeyStatus()
        controller.restartAll()
    }

    private fun updateKeyStatus() {
        keyStatus.text = if (store.getTmdbKey() != null) "TMDB key: saved (hidden). Movies and TV use TMDB + TVmaze."
        else "TMDB key: not set. TV lookups use TVmaze; movie lookups need a key."
    }

    override fun onStop() {
        super.onStop()
        // Cancel in-flight requests; pending ones are shown as cancelled and can be retried.
        controller.cancelInFlight()
    }

    override fun onDestroy() {
        super.onDestroy()
        controller.close()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode != 1 || resultCode != RESULT_OK || data == null) return
        val uris = data.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: listOfNotNull(data.data)
        controller.setFiles(uris.map { uri ->
            val name = contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { if(it.moveToFirst()) it.getString(0) else null } ?: "Unknown"
            name to FilenameParser.parse(name)
        })
    }

    private fun render(entries: List<PreviewEntry>) {
        list.removeAllViews()
        for (e in entries) {
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 24, 0, 24) }
            val h = e.hint
            box.addView(TextView(this).apply {
                text = "${e.name}\nTitle hint: ${h.title}\nSeason: ${h.season ?: "-"} Episode: ${h.episode ?: "-"} Year: ${h.year ?: "-"}"
            })
            fun note(s: String) = box.addView(TextView(this).apply { text = s })
            when (val s = e.state) {
                LookupState.Loading -> note("Looking up…")
                LookupState.NoMatch -> { note("No match found. Filename hints kept."); box.addView(retryButton(e.id)) }
                is LookupState.Failed -> { note("Lookup failed: ${describe(s.error)}. Filename hints kept."); box.addView(retryButton(e.id)) }
                is LookupState.Candidates -> {
                    note(if (e.selected != null) "Selected (preview only, nothing renamed):" else "Choose a match:")
                    for (c in s.candidates) box.addView(Button(this).apply {
                        val mark = if (c == e.selected) "✓ " else if (c == s.suggested) "(suggested) " else ""
                        text = mark + describe(c)
                        setOnClickListener { controller.select(e.id, c) }
                    })
                    if (e.selected != null) box.addView(Button(this).apply { text = "Clear selection"; setOnClickListener { controller.select(e.id, null) } })
                }
            }
            list.addView(box)
        }
    }

    private fun retryButton(id: Int) = Button(this).apply { text = "Retry"; setOnClickListener { controller.retry(id) } }

    private fun describe(c: Candidate): String {
        val p = if (c.provider == Provider.TMDB) "TMDB" else "TVmaze"
        val ep = c.episodeTitle?.let { " — $it" } ?: ""
        return "${c.title}${c.year?.let { " ($it)" } ?: ""}$ep [$p ${(c.confidence * 100).toInt()}%]"
    }

    private fun describe(e: MetadataError): String = when (e.kind) {
        ErrorKind.MISSING_KEY -> "TMDB key needed"
        ErrorKind.UNAUTHORIZED -> "TMDB key rejected"
        ErrorKind.RATE_LIMITED -> "rate limited" + (e.retryAfterSeconds?.let { ", retry in ${it}s" } ?: "")
        ErrorKind.TIMEOUT -> "timed out"
        ErrorKind.NETWORK -> "network error"
        ErrorKind.SERVER -> "provider error"
        ErrorKind.BAD_RESPONSE -> "unexpected response"
        ErrorKind.NOT_FOUND -> "not found"
        ErrorKind.CANCELLED -> "cancelled"
    }
}
