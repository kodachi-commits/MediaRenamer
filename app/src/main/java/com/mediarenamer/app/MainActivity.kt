package com.mediarenamer.app
import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.provider.DocumentsContract
import com.mediarenamer.app.storage.FileJournalStore
import com.mediarenamer.app.storage.ItemState
import com.mediarenamer.app.storage.SafDirectoryStorage
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import android.content.Intent
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.widget.*
import com.mediarenamer.app.metadata.*

/**
 * Single picked files stay read-only previews. A granted folder (ACTION_OPEN_DOCUMENT_TREE) enables
 * preview-approved rename, recovery and undo via [RenameSession]; nothing is renamed without an
 * explicit confirmation of the exact batch.
 */
class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var renamePanel: LinearLayout
    private lateinit var session: RenameSession
    private var treeMode = false
    private lateinit var readOnlyNotice: LinearLayout
    private lateinit var reviewBar: LinearLayout
    private lateinit var reviewInfo: TextView
    private lateinit var reviewButton: Button
    private fun pickFolder() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION), 2)
    private var treeFilesKey: List<Pair<String, String>> = emptyList()
    private var treeDocIds: List<String> = emptyList()
    private var dialog: AlertDialog? = null
    private var dialogToken = -1L
    private lateinit var settings: SettingsStore
    private var dark = false
    private var appliedKey: String? = null
    private var sessionIdle = true
    private var resumed = false
    private lateinit var store: ApiKeyStore
    private lateinit var controller: PreviewController
    private var lookup: MetadataLookup? = null
    private val transport = UrlConnectionTransport()

    override fun onCreate(savedInstanceState: Bundle?) {
        settings = PrefsSettingsStore(this)
        dark = applyTheme(settings.themeMode())
        super.onCreate(savedInstanceState)
        applySystemBars(dark)
        store = PrivateApiKeyStore(this)
        appliedKey = store.getTmdbKey()
        controller = PreviewController(
            startLookup = { hint, cb -> currentLookup().lookupAsync(hint, cb) },
            post = { runOnUiThread(it) },
            onChange = { render(it) },
        )
        session = RenameSession(
            journal = FileJournalStore(File(filesDir, "journal")),
            background = { task -> EXECUTOR.execute(task) },
            post = { runOnUiThread(it) },
            onChange = { renderSession(it) },
            newBatchId = { "b" + UUID.randomUUID().toString() },
        )
        session.setRenameSubtitles(settings.renameSubtitles())
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24,24,24,24) }
        layout.addView(TextView(this).apply { text = "MediaRenamer — identification preview"; textSize = 22f })
        layout.addView(Button(this).apply { text = "Settings"; contentDescription = "Settings: TMDB key and appearance"
            setOnClickListener { startActivity(Intent(context, SettingsActivity::class.java)) } })
        layout.addView(Button(this).apply { text = "Choose folder to rename (recommended)"; setOnClickListener { pickFolder() } })
        layout.addView(Button(this).apply { text = "Select individual files (read-only preview, cannot rename)"; setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "video/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true) }, 1)
        } })
        readOnlyNotice = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(TextView(context).apply { text = "Read-only mode: individually picked files cannot be renamed because Android gives this app no access to their folder. Nothing here changes any file. To rename, grant the folder that contains them." })
            addView(Button(context).apply { text = "Grant folder to enable renaming"; setOnClickListener { pickFolder() } })
        }
        layout.addView(readOnlyNotice)
        renamePanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addView(TextView(this).apply { text = "No files modified. Select files to inspect filename hints." })
        layout.addView(ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(-1, 0, 1f); addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(renamePanel); addView(list) }) })
        // Pinned outside the scroll area so "Review rename" and its status stay visible with long lists.
        reviewInfo = TextView(this)
        reviewButton = Button(this).apply { text = "Review rename"; isEnabled = false; setOnClickListener { session.requestApproval() } }
        reviewBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; addView(reviewInfo); addView(reviewButton) }
        layout.addView(reviewBar)
        if (Insets.needsManualInsets(android.os.Build.VERSION.SDK_INT)) {
            // Edge-to-edge is enforced from Android 15: pad by the bars exactly once. Older versions lay
            // content out inside the bars already, so no extra padding is added there.
            layout.setOnApplyWindowInsetsListener { v, w ->
                val b = w.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(Insets.padding(android.os.Build.VERSION.SDK_INT, 24, b.left), Insets.padding(android.os.Build.VERSION.SDK_INT, 24, b.top),
                    Insets.padding(android.os.Build.VERSION.SDK_INT, 24, b.right), Insets.padding(android.os.Build.VERSION.SDK_INT, 24, b.bottom))
                android.view.WindowInsets.CONSUMED
            }
        }
        setContentView(layout)
        layout.requestApplyInsets()
        readOnlyNotice.visibility = View.VISIBLE
        // Restart: re-attach the saved folder; the session recovers the journal (never replays a rename).
        getSharedPreferences("prefs", MODE_PRIVATE).getString("tree_uri", null)?.let { openTree(Uri.parse(it)) }
    }

    private fun currentLookup(): MetadataLookup = synchronized(this) {
        lookup ?: MetadataLookup(TvmazeClient(transport), store.getTmdbKey()?.let { TmdbClient(transport, it) }).also { lookup = it }
    }

    /** Picks up a TMDB key or theme change made in Settings. Theme change recreates only when no storage work is running. */
    override fun onResume() {
        super.onResume()
        resumed = true
        val k = store.getTmdbKey()
        if (k != appliedKey) {
            appliedKey = k
            synchronized(this) { lookup = null }
            controller.restartAll()
        }
        session.setRenameSubtitles(settings.renameSubtitles())
        recreateIfThemeStale()
    }

    override fun onPause() { super.onPause(); resumed = false }

    private fun themeStale() = settings.themeMode().isDark(Appearance.systemNight(this)) != dark

    private fun recreateIfThemeStale() {
        // Recreating drops unconfirmed in-memory state (selections, any open approval); never mid-operation.
        if (sessionIdle && themeStale()) recreate()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        recreateIfThemeStale()
    }

    override fun onStop() {
        super.onStop()
        // Cancel in-flight requests; pending ones are shown as cancelled and can be retried.
        controller.cancelInFlight()
    }

    override fun onDestroy() {
        super.onDestroy()
        dialog?.dismiss()
        session.close()
        controller.close()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode == 2 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            if (!SafDirectoryStorage.persistGrant(contentResolver, uri)) {
                Toast.makeText(this, "Could not keep access to that folder", Toast.LENGTH_LONG).show(); return
            }
            getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("tree_uri", uri.toString()).apply()
            openTree(uri)
            return
        }
        if(requestCode != 1 || resultCode != RESULT_OK || data == null) return
        // Single picked files are read-only: no folder is known, so nothing here can be renamed.
        treeMode = false
        session.setSelections(emptyMap())
        val uris = data.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: listOfNotNull(data.data)
        controller.setFiles(uris.map { uri ->
            val name = contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { if(it.moveToFirst()) it.getString(0) else null } ?: "Unknown"
            name to FilenameParser.parse(name)
        })
    }

    private fun openTree(uri: Uri) {
        treeMode = true
        val label = try { DocumentsContract.getTreeDocumentId(uri) } catch (e: Exception) { uri.toString() }
        session.load(SafDirectoryStorage(contentResolver, uri), label)
    }

    private fun renderSession(s: SessionState) {
        val idle = s.busy == null
        sessionIdle = idle
        if (idle && resumed) recreateIfThemeStale()
        renamePanel.removeAllViews()
        reviewBar.visibility = if (treeMode && s.directory != null) View.VISIBLE else View.GONE
        readOnlyNotice.visibility = if (treeMode) View.GONE else View.VISIBLE
        val reason = s.reviewBlockedReason
        reviewButton.isEnabled = reason == null && idle
        reviewButton.text = if (s.readyCount > 0) "Review rename (${s.readyCount} file(s))" else "Review rename"
        reviewInfo.text = reason ?: "${s.readyCount} file(s) ready. Tap Review rename to see exact old and new names; nothing changes until you confirm."
        fun text(t: String) = renamePanel.addView(TextView(this).apply { text = t })
        if (s.directory == null) return
        // Keep metadata lookups in step with the media files of the granted folder.
        val key = s.rows.filter { it.subtitleOf == null }.map { it.documentId to it.originalName }
        if (treeMode && key != treeFilesKey) {
            treeFilesKey = key; treeDocIds = key.map { it.first }
            controller.setFiles(key.map { (_, n) -> n to FilenameParser.parse(n) })
        }
        text("Folder: ${s.directory}" + if (!s.grantOk) " (access unavailable)" else "")
        s.busy?.let { text("Working: ${it.name.lowercase()}… controls are disabled until this finishes.") }
        s.message?.let { text(it) }
        s.listingError?.let { text(it) }
        s.writeBlock.forEach { text("New renames are blocked: $it") }
        renamePanel.addView(LinearLayout(this).apply {
            val presets = listOf<Pair<String, NamingPreset?>>("Auto" to null, "Movie" to NamingPreset.MOVIE, "TV" to NamingPreset.TV, "TV simple" to NamingPreset.TV_SIMPLE)
            for ((label, p) in presets) addView(Button(context).apply {
                text = (if (s.preset == p) "● " else "") + label; isEnabled = idle
                setOnClickListener { session.setPreset(p) }
            })
        })
        text("Filename preview (proposed new names; nothing is renamed until you review and confirm):")
        s.subtitleNotes.forEach { text("Subtitle: $it") }
        for (r in s.rows) text((if (r.subtitleOf != null) "  (subtitle) " else "") + "${r.originalName}\n  → ${r.proposedName ?: "(no new name)"}  [${r.status}]" +
            r.reasons.joinToString("") { "\n  • $it" })
        renamePanel.addView(LinearLayout(this).apply {
            addView(Button(context).apply { text = "Refresh folder"; isEnabled = idle; setOnClickListener { session.refresh() } })
        })
        if (s.history.isNotEmpty()) text("Journal history:")
        for (b in s.history.reversed()) {
            text("Batch ${b.batchId.take(8)} (${b.items.size} files)" + if (b.treeId != s.history.firstOrNull { true }?.treeId && false) "" else "")
            for (i in b.items) {
                text("  ${i.originalName} → ${i.requestedName}: ${i.state}" + (i.error?.let { " ($it)" } ?: ""))
                if (i.state == ItemState.AMBIGUOUS) {
                    val ev = session.evidence(b.batchId, i.documentId)
                    text("  Folder now shows: original name ${if (ev?.originalNamePresent == true) "present" else "absent"}, new name ${if (ev?.requestedNamePresent == true) "present" else "absent"}. Unresolved; nothing is retried.")
                    renamePanel.addView(LinearLayout(this).apply {
                        addView(Button(context).apply { text = "It happened"; isEnabled = idle; setOnClickListener { session.resolveAmbiguous(b.batchId, i.documentId, true) } })
                        addView(Button(context).apply { text = "It did not happen"; isEnabled = idle; setOnClickListener { session.resolveAmbiguous(b.batchId, i.documentId, false) } })
                    })
                }
            }
            if (b.items.any { it.state == ItemState.APPLIED }) renamePanel.addView(Button(this).apply {
                text = "Undo batch ${b.batchId.take(8)}"; isEnabled = idle && b.treeId == s.treeId; setOnClickListener { session.requestUndo(b.batchId) }
            })
        }
        showConfirmDialog(s)
    }

    private fun showConfirmDialog(s: SessionState) {
        val a = s.approval; val u = s.undoApproval
        val token = a?.token ?: u?.token ?: -1L
        if (token == -1L) { dialog?.dismiss(); dialog = null; dialogToken = -1L; return }
        if (token == dialogToken) return
        dialog?.dismiss()
        dialogToken = token
        val body = if (a != null) "Rename ${a.count} file(s) in ${a.directory}:\n\n" + a.requests.joinToString("\n") { "${it.originalName}\n  → ${it.requestedName}" }
        else "Undo ${u!!.count} rename(s) in ${u.directory}, in reverse order:\n\n" + u.steps.joinToString("\n") { "${it.originalName}\n  → ${it.requestedName}" }
        dialog = AlertDialog.Builder(this)
            .setTitle(if (a != null) "Confirm rename" else "Confirm undo")
            .setMessage(body)
            .setPositiveButton(if (a != null) "Rename ${a.count} file(s)" else "Undo") { _, _ ->
                if (a != null) session.confirmApproval(a.token) else session.confirmUndo(u!!.token)
            }
            .setNegativeButton("Cancel") { _, _ -> session.cancelApproval() }
            .setOnCancelListener { session.cancelApproval() }
            .show()
    }

    private fun render(entries: List<PreviewEntry>) {
        if (treeMode) {
            val sel = HashMap<String, Candidate>()
            for (e in entries) { val c = e.selected ?: continue; treeDocIds.getOrNull(e.id)?.let { sel[it] = c } }
            session.setSelections(sel)
        }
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
                    note(if (e.selected != null) (if (treeMode) "Metadata selected (this is the title match, not the filename preview; see proposed names above):" else "Selected (read-only preview, nothing renamed):") else "Choose a match:")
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

    companion object {
        /** One process-wide thread: storage and journal work is strictly serialized, even across Activity re-creation. */
        private val EXECUTOR = Executors.newSingleThreadExecutor()
    }
}
