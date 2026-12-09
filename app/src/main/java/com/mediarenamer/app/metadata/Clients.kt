package com.mediarenamer.app.metadata

import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.str(name: String): String? =
    if (isNull(name)) null else optString(name).trim().ifEmpty { null }

internal fun JSONObject.intOrNull(name: String): Int? = if (has(name) && !isNull(name)) optInt(name, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE } else null

internal fun yearOf(date: String?): Int? = date?.take(4)?.toIntOrNull()

/** TVmaze: no API key needed. Blocking calls; run off the main thread. */
class TvmazeClient(private val transport: HttpTransport, private val baseUrl: String = "https://api.tvmaze.com") {
    fun searchShows(query: String, token: CancellationToken = CancellationToken()): ApiResult<List<SearchHit>> =
        execute(transport, "$baseUrl/search/shows?q=${enc(query)}", token) { body ->
            val arr = JSONArray(body)
            (0 until arr.length()).mapNotNull { i ->
                val show = arr.getJSONObject(i).optJSONObject("show") ?: return@mapNotNull null
                val id = show.intOrNull("id") ?: return@mapNotNull null
                SearchHit(id.toString(), show.str("name"), yearOf(show.str("premiered")))
            }
        }

    fun episode(showId: String, season: Int, number: Int, token: CancellationToken = CancellationToken()): ApiResult<EpisodeInfo> {
        if (!showId.all { it.isDigit() } || showId.isEmpty()) return ApiResult.Err(MetadataError(ErrorKind.BAD_RESPONSE, "Invalid show id"))
        return execute(transport, "$baseUrl/shows/$showId/episodebynumber?season=$season&number=$number", token) { body ->
            val o = JSONObject(body)
            EpisodeInfo(o.intOrNull("season"), o.intOrNull("number"), o.str("name"))
        }
    }
}

/** TMDB: needs a user-supplied v3 API key. The key is only ever placed in the request URL, never logged. */
class TmdbClient(
    private val transport: HttpTransport,
    private val apiKey: String,
    private val baseUrl: String = "https://api.themoviedb.org/3",
) {
    private fun missingKey() = apiKey.isBlank()
    private val noKey = ApiResult.Err(MetadataError(ErrorKind.MISSING_KEY, "TMDB API key not set"))

    fun searchMovies(query: String, year: Int? = null, token: CancellationToken = CancellationToken()): ApiResult<List<SearchHit>> {
        if (missingKey()) return noKey
        val y = year?.let { "&year=$it" } ?: ""
        return execute(transport, "$baseUrl/search/movie?api_key=${enc(apiKey)}&query=${enc(query)}$y", token) { parseHits(it, "title", "release_date") }
    }

    fun searchTv(query: String, year: Int? = null, token: CancellationToken = CancellationToken()): ApiResult<List<SearchHit>> {
        if (missingKey()) return noKey
        val y = year?.let { "&first_air_date_year=$it" } ?: ""
        return execute(transport, "$baseUrl/search/tv?api_key=${enc(apiKey)}&query=${enc(query)}$y", token) { parseHits(it, "name", "first_air_date") }
    }

    fun episode(tvId: String, season: Int, number: Int, token: CancellationToken = CancellationToken()): ApiResult<EpisodeInfo> {
        if (missingKey()) return noKey
        if (tvId.isEmpty() || !tvId.all { it.isDigit() }) return ApiResult.Err(MetadataError(ErrorKind.BAD_RESPONSE, "Invalid id"))
        return execute(transport, "$baseUrl/tv/$tvId/season/$season/episode/$number?api_key=${enc(apiKey)}", token) { body ->
            val o = JSONObject(body)
            EpisodeInfo(o.intOrNull("season_number"), o.intOrNull("episode_number"), o.str("name"))
        }
    }

    private fun parseHits(body: String, titleField: String, dateField: String): List<SearchHit> {
        val arr = JSONObject(body).getJSONArray("results")
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val id = o.intOrNull("id") ?: return@mapNotNull null
            SearchHit(id.toString(), o.str(titleField), yearOf(o.str(dateField)))
        }
    }
}
