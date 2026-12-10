package com.mediarenamer.app

import java.text.Normalizer
import java.util.Locale

/** A sibling .srt file associated with exactly one video. [suffix] (e.g. ".en.forced", or "") is preserved verbatim. */
data class SubtitleMatch(val documentId: String, val name: String, val suffix: String, val extension: String)

/** A subtitle that looks related to a video but was rejected as ambiguous; it is left untouched. */
data class AmbiguousSubtitle(val documentId: String, val name: String, val reason: String)

data class SubtitleAssociations(
    /** Video document id -> its unambiguous subtitles. */
    val matches: Map<String, List<SubtitleMatch>>,
    val ambiguous: List<AmbiguousSubtitle>,
)

/**
 * Pure, conservative association of sibling `.srt` files with videos. A subtitle belongs to a video only when its
 * name is `<video stem>` + optional recognized suffix + `.srt` (extension case-insensitive), where the stem is
 * compared case-insensitively and the suffix is made only of dot-separated tokens that are a language code
 * (ISO 639-1/-2/-3, optionally with a region/script such as `pt-BR`) or a flag (forced, sdh, cc, hi, default).
 * A subtitle matching more than one video, or two subtitles of one video with the same suffix (ignoring case),
 * are all rejected as ambiguous and left alone. Anything else is unmatched and untouched.
 */
object SubtitleMatcher {
    const val EXTENSION = "srt"
    private val FLAGS = setOf("forced", "sdh", "cc", "hi", "default")
    private val LANGUAGES: Set<String> = buildSet {
        for (l in Locale.getISOLanguages()) {
            add(l)
            try { add(Locale(l).isO3Language.lowercase(Locale.ROOT)) } catch (_: Exception) {}
        }
        // ISO 639-2/B (bibliographic) codes that differ from the terminologic ones.
        addAll(listOf("alb", "arm", "baq", "bur", "chi", "cze", "dut", "fre", "geo", "ger", "gre", "ice", "mac", "mao",
            "may", "per", "rum", "slo", "tib", "wel", "und"))
    }

    fun isSrt(name: String): Boolean = name.length > 4 && name.regionMatches(name.length - 4, ".$EXTENSION", 0, 4, ignoreCase = true)

    /** [videos] are (documentId, name); [subtitleCandidates] are all non-folder siblings (non-.srt are ignored). */
    fun associate(videos: List<Pair<String, String>>, subtitleCandidates: List<Pair<String, String>>): SubtitleAssociations {
        val matches = LinkedHashMap<String, MutableList<SubtitleMatch>>()
        val ambiguous = ArrayList<AmbiguousSubtitle>()
        val claims = HashMap<String, MutableList<Pair<String, SubtitleMatch>>>() // subtitle id -> (video id, match)
        for ((subId, subName) in subtitleCandidates) {
            if (!isSrt(subName)) continue
            val stem = subName.substring(0, subName.length - 4)
            val ext = subName.substring(subName.length - 4)
            for ((vidId, vidName) in videos) {
                val suffix = suffixFor(stem, stemOf(vidName)) ?: continue
                claims.getOrPut(subId) { ArrayList() } += vidId to SubtitleMatch(subId, subName, suffix, ext)
            }
        }
        // Subtitles claimed by several videos are ambiguous.
        val single = ArrayList<Pair<String, SubtitleMatch>>()
        for ((subId, c) in claims) {
            if (c.size > 1) ambiguous += AmbiguousSubtitle(subId, c[0].second.name, "matches more than one video")
            else single += c[0]
        }
        // Two subtitles with the same suffix (ignoring case) for one video are ambiguous.
        for ((vid, group) in single.groupBy { it.first }) {
            val bySuffix = group.groupBy { it.second.suffix.lowercase(Locale.ROOT) }
            for (g in bySuffix.values) {
                if (g.size > 1) g.forEach { ambiguous += AmbiguousSubtitle(it.second.documentId, it.second.name, "another subtitle has the same language/suffix for this video") }
                else matches.getOrPut(vid) { ArrayList() } += g[0].second
            }
        }
        return SubtitleAssociations(matches, ambiguous)
    }

    internal fun stemOf(name: String): String { val i = name.lastIndexOf('.'); return if (i > 0) name.substring(0, i) else name }

    /** Returns the preserved suffix (possibly empty) when [subStem] = [videoStem] + recognized suffix, else null. */
    private fun suffixFor(subStem: String, videoStem: String): String? {
        val vk = RenamePlanner.collisionKey(videoStem)
        if (vk.isEmpty()) return null
        for (i in 1..subStem.length) {
            if (i < subStem.length && subStem[i] != '.') continue
            if (RenamePlanner.collisionKey(subStem.substring(0, i)) != vk) continue
            val suffix = subStem.substring(i)
            return if (recognized(suffix)) suffix else null
        }
        return null
    }

    internal fun recognized(suffix: String): Boolean {
        if (suffix.isEmpty()) return true
        val tokens = suffix.substring(1).split('.')
        if (tokens.size > 3) return false
        var languages = 0
        for (t in tokens) {
            val lower = Normalizer.normalize(t, Normalizer.Form.NFC).lowercase(Locale.ROOT)
            when {
                lower in FLAGS -> {}
                isLanguage(lower) -> languages++
                else -> return false
            }
        }
        return languages <= 1 && tokens.toSet().size == tokens.size
    }

    private fun isLanguage(t: String): Boolean {
        val parts = t.split('-', '_')
        if (parts.size > 2 || parts[0] !in LANGUAGES) return false
        if (parts.size == 1) return true
        val r = parts[1]
        return (r.length == 2 && r.all { it in 'a'..'z' }) || (r.length == 4 && r.all { it in 'a'..'z' })
    }
}
