package com.mediarenamer.app.metadata

import com.mediarenamer.app.MediaHint
import java.util.concurrent.Executor
import java.util.concurrent.Executors

sealed class LookupResult {
    data class Success(val outcome: CandidateMatcher.Outcome) : LookupResult()
    data class Failure(val error: MetadataError) : LookupResult()
}

/**
 * Combines providers into typed candidates. Blocking [lookup]; [lookupAsync] runs it on a
 * background executor and returns a token for cancellation. Never renames anything.
 */
class MetadataLookup(
    private val tvmaze: TvmazeClient,
    private val tmdb: TmdbClient?,
    private val executor: Executor = Executors.newSingleThreadExecutor(),
    private val maxEpisodeFetches: Int = 3,
) {
    fun lookupAsync(hint: MediaHint, callback: (LookupResult) -> Unit): CancellationToken {
        val token = CancellationToken()
        executor.execute { callback(lookup(hint, token)) }
        return token
    }

    fun lookup(hint: MediaHint, token: CancellationToken = CancellationToken()): LookupResult {
        if (hint.title.isBlank()) return LookupResult.Success(CandidateMatcher.Outcome.NoMatch)
        val isEpisode = hint.season != null && hint.episode != null
        val candidates = mutableListOf<Candidate>()
        var firstError: MetadataError? = null
        var anyOk = false

        fun note(e: MetadataError) { if (firstError == null || e.kind == ErrorKind.CANCELLED) firstError = e }

        if (isEpisode) {
            when (val r = tvmaze.searchShows(hint.title, token)) {
                is ApiResult.Ok -> { anyOk = true; candidates += top(hint, r.value, Provider.TVMAZE, MediaType.TV) }
                is ApiResult.Err -> note(r.error)
            }
            if (tmdb != null) when (val r = tmdb.searchTv(hint.title, hint.year, token)) {
                is ApiResult.Ok -> { anyOk = true; candidates += top(hint, r.value, Provider.TMDB, MediaType.TV) }
                is ApiResult.Err -> note(r.error)
            }
        } else if (tmdb != null) {
            when (val r = tmdb.searchMovies(hint.title, hint.year, token)) {
                is ApiResult.Ok -> { anyOk = true; candidates += top(hint, r.value, Provider.TMDB, MediaType.MOVIE) }
                is ApiResult.Err -> note(r.error)
            }
        } else {
            return LookupResult.Failure(MetadataError(ErrorKind.MISSING_KEY, "Movie lookup needs a TMDB API key"))
        }
        if (token.isCancelled) return LookupResult.Failure(MetadataError(ErrorKind.CANCELLED, "Cancelled"))
        if (!anyOk) return LookupResult.Failure(firstError ?: MetadataError(ErrorKind.NETWORK, "No provider available"))

        // Attach episode titles to the most promising TV candidates only (bounded requests).
        val withEpisodes = if (isEpisode) {
            val ranked = CandidateMatcher.rank(hint, candidates)
            ranked.mapIndexed { i, c ->
                if (i >= maxEpisodeFetches || token.isCancelled) c else fetchEpisode(c, hint.season!!, hint.episode!!, token)
            }
        } else candidates
        if (token.isCancelled) return LookupResult.Failure(MetadataError(ErrorKind.CANCELLED, "Cancelled"))
        return LookupResult.Success(CandidateMatcher.decide(hint, withEpisodes))
    }

    private fun top(hint: MediaHint, hits: List<SearchHit>, p: Provider, t: MediaType): List<Candidate> =
        hits.filter { !it.title.isNullOrBlank() }.map {
            Candidate(p, it.id, t, it.title!!, it.year, hint.season, hint.episode)
        }.take(10)

    private fun fetchEpisode(c: Candidate, season: Int, ep: Int, token: CancellationToken): Candidate {
        val r = when (c.provider) {
            Provider.TVMAZE -> tvmaze.episode(c.providerId, season, ep, token)
            Provider.TMDB -> tmdb?.episode(c.providerId, season, ep, token) ?: return c
        }
        return if (r is ApiResult.Ok) c.copy(episodeTitle = r.value.title) else c
    }
}
