package com.mediarenamer.app.metadata

enum class Provider { TVMAZE, TMDB }
enum class MediaType { MOVIE, TV }

/** A possible identification of a file. Never applied automatically; the user must pick and preview. */
data class Candidate(
    val provider: Provider,
    val providerId: String,
    val mediaType: MediaType,
    val title: String,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    /** 0.0..1.0, evidence based; see [CandidateMatcher]. */
    val confidence: Double = 0.0,
)

enum class ErrorKind { NETWORK, TIMEOUT, RATE_LIMITED, UNAUTHORIZED, NOT_FOUND, SERVER, BAD_RESPONSE, MISSING_KEY, CANCELLED }

data class MetadataError(val kind: ErrorKind, val message: String, val retryAfterSeconds: Int? = null)

sealed class ApiResult<out T> {
    data class Ok<T>(val value: T) : ApiResult<T>()
    data class Err(val error: MetadataError) : ApiResult<Nothing>()
}

/** A show/movie search hit before episode details are attached. */
data class SearchHit(val id: String, val title: String?, val year: Int?)

data class EpisodeInfo(val season: Int?, val number: Int?, val title: String?)
