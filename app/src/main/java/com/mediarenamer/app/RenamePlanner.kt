package com.mediarenamer.app

import com.mediarenamer.app.metadata.Candidate
import com.mediarenamer.app.metadata.MediaType
import java.text.Normalizer
import java.util.Locale

/** Naming presets. [TV_SIMPLE] omits the episode title. */
enum class NamingPreset { MOVIE, TV, TV_SIMPLE }

enum class PlanState { READY, UNCHANGED, SKIPPED, UNMATCHED, CONFLICT, BLOCKED }

/**
 * One file offered to the planner. [id] is the caller's stable identity (e.g. a document URI string).
 * [candidate] is only the metadata the user explicitly selected; null means none selected.
 */
data class PlanItem(
    val id: String,
    val originalName: String,
    val candidate: Candidate?,
    val selected: Boolean = true,
    /** Overrides the preset implied by the candidate's media type (e.g. [NamingPreset.TV_SIMPLE]). */
    val preset: NamingPreset? = null,
)

data class PlanEntry(
    val id: String,
    val originalName: String,
    /** Proposed name; set for READY and UNCHANGED, and for CONFLICT when a name could be built. */
    val proposedName: String?,
    val state: PlanState,
    /** Human-readable blocking reasons; empty for READY/UNCHANGED/SKIPPED. */
    val reasons: List<String> = emptyList(),
    /** True when only letter case differs; needs care on case-insensitive storage (SAF preflight). */
    val caseOnly: Boolean = false,
)

/**
 * Pure rename planner for files in ONE directory. Performs no I/O and never overwrites.
 *
 * [siblingNames] must be the complete listing of the directory (including unselected files and
 * the planned files themselves). If null, nothing is marked READY: entries are BLOCKED.
 * Targets that equal any other existing name (including another planned file's current name,
 * which rules out swaps, cycles and chains) or collide case-insensitively are CONFLICT.
 */
object RenamePlanner {
    const val MAX_NAME_BYTES = 255
    private const val MAX_EXT_CHARS = 16
    private val INVALID = Regex("[\\u0000-\\u001F\\u007F-\\u009F/\\\\:*?\"<>|\\u2028\\u2029]")

    fun plan(items: List<PlanItem>, siblingNames: Collection<String>?): List<PlanEntry> {
        val keyCounts = HashMap<String, Int>()
        siblingNames?.forEach { keyCounts.merge(collisionKey(it), 1, Int::plus) }

        // First pass: per-item results before cross-item checks.
        val first = items.map { first(it) }

        // Duplicate targets among entries that would otherwise be ready (conservative, case-insensitive).
        val targetGroups = first.filter { it.state == PlanState.READY }
            .groupBy { collisionKey(it.proposedName!!) }

        return first.map { e ->
            if (e.state != PlanState.READY) return@map e
            val key = collisionKey(e.proposedName!!)
            val reasons = ArrayList<String>()
            if (siblingNames == null) {
                return@map e.copy(state = PlanState.BLOCKED, reasons = listOf("Folder listing unavailable; cannot check for existing files"))
            }
            if (collisionKey(e.originalName) !in keyCounts) {
                return@map e.copy(state = PlanState.BLOCKED, reasons = listOf("Folder listing does not contain this file"))
            }
            if ((targetGroups[key]?.size ?: 0) > 1) reasons += "Another file would get the same name"
            val own = if (collisionKey(e.originalName) == key) 1 else 0
            if ((keyCounts[key] ?: 0) - own > 0) reasons += "A file with this name (ignoring case) already exists"
            if (reasons.isEmpty()) e else e.copy(state = PlanState.CONFLICT, reasons = reasons)
        }
    }

    private fun first(item: PlanItem): PlanEntry {
        fun entry(state: PlanState, vararg reasons: String) =
            PlanEntry(item.id, item.originalName, null, state, reasons.toList())
        if (!item.selected) return entry(PlanState.SKIPPED)
        val c = item.candidate ?: return entry(PlanState.UNMATCHED, "No metadata selected")
        val stem = when (val r = buildStem(c, item.preset)) {
            is Stem.Missing -> return entry(PlanState.UNMATCHED, r.reason)
            is Stem.Ok -> r.value
        }
        val ext = extensionOf(item.originalName)
        if (ext.length > MAX_EXT_CHARS || INVALID.containsMatchIn(ext) || ext.endsWith(" ")) {
            return entry(PlanState.UNMATCHED, "Original extension is not safe to keep")
        }
        val name = bound(stem, ext) ?: return entry(PlanState.UNMATCHED, "Proposed name is empty or only dots")
        return when {
            name == item.originalName ->
                PlanEntry(item.id, item.originalName, name, PlanState.UNCHANGED)
            else -> PlanEntry(
                item.id, item.originalName, name, PlanState.READY,
                caseOnly = name.lowercase(Locale.ROOT) == item.originalName.lowercase(Locale.ROOT),
            )
        }
    }

    private sealed class Stem {
        data class Ok(val value: String) : Stem()
        data class Missing(val reason: String) : Stem()
    }

    private fun buildStem(c: Candidate, override: NamingPreset?): Stem {
        val preset = override ?: if (c.mediaType == MediaType.MOVIE) NamingPreset.MOVIE else NamingPreset.TV
        val title = sanitize(c.title)
        if (title.isEmpty()) return Stem.Missing("Title is missing")
        return when (preset) {
            NamingPreset.MOVIE -> Stem.Ok(if (c.year != null) "$title (${c.year})" else title)
            NamingPreset.TV, NamingPreset.TV_SIMPLE -> {
                val s = c.season ?: return Stem.Missing("Season number is missing")
                val e = c.episode ?: return Stem.Missing("Episode number is missing")
                if (s < 0 || e < 0) return Stem.Missing("Season/episode number is invalid")
                val code = "S${s.toString().padStart(2, '0')}E${e.toString().padStart(2, '0')}"
                if (preset == NamingPreset.TV_SIMPLE) {
                    Stem.Ok("$title - $code")
                } else {
                    val ep = sanitize(c.episodeTitle ?: "")
                    if (ep.isEmpty()) Stem.Missing("Episode title is missing")
                    else Stem.Ok("$title - $code - $ep")
                }
            }
        }
    }

    /** Replaces invalid/control characters with spaces, collapses whitespace, trims spaces and dots. */
    internal fun sanitize(s: String): String {
        val n = Normalizer.normalize(s, Normalizer.Form.NFC)
        return n.replace(INVALID, " ").replace(Regex("\\s+"), " ").trim(' ', '.')
    }

    private fun extensionOf(name: String): String {
        val i = name.lastIndexOf('.')
        return if (i > 0) name.substring(i) else ""
    }

    private fun utf8Len(s: String) = s.toByteArray(Charsets.UTF_8).size

    /** Truncates the stem (by code point) so stem+ext fits MAX_NAME_BYTES; null if nothing usable remains. */
    private fun bound(stem: String, ext: String): String? {
        var s = stem
        val budget = MAX_NAME_BYTES - utf8Len(ext)
        if (budget <= 0) return null
        if (utf8Len(s) > budget) {
            val sb = StringBuilder()
            var used = 0
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                val len = utf8Len(String(Character.toChars(cp)))
                if (used + len > budget) break
                sb.appendCodePoint(cp); used += len; i += Character.charCount(cp)
            }
            s = sb.toString().trim(' ', '.')
        }
        if (s.isEmpty() || s.all { it == '.' }) return null
        return s + ext
    }

    /** Locale-independent, conservative key: NFC + case folding. */
    internal fun collisionKey(name: String): String =
        Normalizer.normalize(name, Normalizer.Form.NFC).uppercase(Locale.ROOT).lowercase(Locale.ROOT)
}
