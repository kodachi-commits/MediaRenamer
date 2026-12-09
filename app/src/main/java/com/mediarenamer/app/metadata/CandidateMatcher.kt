package com.mediarenamer.app.metadata

import com.mediarenamer.app.MediaHint
import java.text.Normalizer

/**
 * Scores candidates from evidence only:
 *  - exact normalized title: +0.60 (otherwise token overlap up to +0.30)
 *  - year equal: +0.25; year differs (both known): -0.20
 *  - episode title found for requested SxxExx: +0.15
 * A candidate is [Outcome.Preferred] only if it is clearly best (>= [PREFERRED_MIN] and
 * ahead of the runner-up by [MARGIN]); otherwise the user must select. Even a preferred
 * candidate is only a suggestion: nothing is renamed without preview approval.
 */
object CandidateMatcher {
    const val PREFERRED_MIN = 0.75
    const val MARGIN = 0.15

    sealed class Outcome {
        object NoMatch : Outcome()
        data class Preferred(val candidate: Candidate, val others: List<Candidate>) : Outcome()
        data class NeedsSelection(val candidates: List<Candidate>) : Outcome()
    }

    fun normalize(s: String?): String =
        Normalizer.normalize(s.orEmpty(), Normalizer.Form.NFKD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase()
            .replace("&", " and ")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()

    fun score(hint: MediaHint, c: Candidate): Double {
        val want = normalize(hint.title)
        val have = normalize(c.title)
        var s = 0.0
        if (want.isNotEmpty() && want == have) s += 0.60
        else if (want.isNotEmpty() && have.isNotEmpty()) {
            val a = want.split(' ').toSet(); val b = have.split(' ').toSet()
            s += 0.30 * (a.intersect(b).size.toDouble() / a.union(b).size)
        }
        if (hint.year != null && c.year != null) s += if (hint.year == c.year) 0.25 else -0.20
        if (hint.season != null && hint.episode != null && !c.episodeTitle.isNullOrBlank()) s += 0.15
        return s.coerceIn(0.0, 1.0)
    }

    fun rank(hint: MediaHint, candidates: List<Candidate>): List<Candidate> =
        candidates.map { it.copy(confidence = score(hint, it)) }
            .sortedWith(compareByDescending<Candidate> { it.confidence }.thenBy { it.providerId })

    fun decide(hint: MediaHint, candidates: List<Candidate>): Outcome {
        val ranked = rank(hint, candidates)
        if (ranked.isEmpty()) return Outcome.NoMatch
        val best = ranked[0]
        val second = ranked.getOrNull(1)
        // Exact-duplicate titles (e.g. remakes) without a year hint are ambiguous even at equal score.
        val clear = best.confidence >= PREFERRED_MIN && (second == null || best.confidence - second.confidence >= MARGIN)
        return if (clear) Outcome.Preferred(best, ranked.drop(1)) else Outcome.NeedsSelection(ranked)
    }
}
