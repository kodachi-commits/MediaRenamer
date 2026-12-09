package com.mediarenamer.app.metadata

import com.mediarenamer.app.MediaHint
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class FakeTransport(val handler: (String) -> HttpResponse) : HttpTransport {
    val urls = mutableListOf<String>()
    override fun get(url: String, token: CancellationToken): HttpResponse { urls += url; return handler(url) }
}

private fun ok(body: String) = HttpResponse(200, body)

class ClientTest {
    @Test fun tvmazeSearchParsesAndToleratesMissingFields() {
        val t = FakeTransport { ok("""[{"score":1,"show":{"id":1,"name":"Example Show","premiered":"2019-05-01"}},
            {"show":{"id":2,"name":null,"premiered":null}},{"show":{"name":"No id"}},{"score":1}]""") }
        val r = TvmazeClient(t).searchShows("Example Show") as ApiResult.Ok
        assertEquals(listOf(SearchHit("1", "Example Show", 2019), SearchHit("2", null, null)), r.value)
        assertTrue(t.urls[0].startsWith("https://"))
    }

    @Test fun tvmazeEpisodeAndMissingEpisode() {
        val t = FakeTransport { u -> if (u.contains("number=2")) ok("""{"season":1,"number":2,"name":"Pilot"}""") else HttpResponse(404, "") }
        val c = TvmazeClient(t)
        assertEquals("Pilot", ((c.episode("1", 1, 2)) as ApiResult.Ok).value.title)
        assertEquals(ErrorKind.NOT_FOUND, (c.episode("1", 1, 9) as ApiResult.Err).error.kind)
        assertEquals(ErrorKind.BAD_RESPONSE, (c.episode("1/../x", 1, 9) as ApiResult.Err).error.kind)
    }

    @Test fun tmdbMissingKeyMakesNoRequest() {
        val t = FakeTransport { fail("no request expected"); ok("") }
        assertEquals(ErrorKind.MISSING_KEY, (TmdbClient(t, " ").searchMovies("x") as ApiResult.Err).error.kind)
    }

    @Test fun tmdbSearchWithYearAndMissingFields() {
        val t = FakeTransport { ok("""{"results":[{"id":5,"title":"Movie","release_date":"2024-03-01"},{"id":6,"title":"Undated","release_date":""},{"title":"x"}]}""") }
        val r = TmdbClient(t, "SECRET").searchMovies("Movie", 2024) as ApiResult.Ok
        assertEquals(listOf(SearchHit("5", "Movie", 2024), SearchHit("6", "Undated", null)), r.value)
        assertTrue(t.urls[0].contains("year=2024"))
    }

    @Test fun tmdbEpisode() {
        val t = FakeTransport { ok("""{"season_number":1,"episode_number":2,"name":"Ep"}""") }
        assertEquals("Ep", (TmdbClient(t, "k").episode("9", 1, 2) as ApiResult.Ok).value.title)
    }

    @Test fun rateLimitAndRetryAfter() {
        val t = FakeTransport { HttpResponse(429, "", "30") }
        val e = (TvmazeClient(t).searchShows("x") as ApiResult.Err).error
        assertEquals(ErrorKind.RATE_LIMITED, e.kind); assertEquals(30, e.retryAfterSeconds)
    }

    @Test fun networkTimeoutServerUnauthorizedAndBadJson() {
        fun kind(h: (String) -> HttpResponse) = (TmdbClient(FakeTransport(h), "k").searchTv("x") as ApiResult.Err).error.kind
        assertEquals(ErrorKind.NETWORK, kind { throw IOException("down") })
        assertEquals(ErrorKind.TIMEOUT, kind { throw SocketTimeoutException() })
        assertEquals(ErrorKind.SERVER, kind { HttpResponse(503, "") })
        assertEquals(ErrorKind.UNAUTHORIZED, kind { HttpResponse(401, "") })
        assertEquals(ErrorKind.BAD_RESPONSE, kind { ok("not json") })
        assertEquals(ErrorKind.BAD_RESPONSE, kind { ok("""{"nope":1}""") })
    }

    @Test fun errorsNeverLeakKeyOrUrl() {
        val t = FakeTransport { throw IOException("failed https://api.themoviedb.org/3/x?api_key=SECRET123") }
        val e = (TmdbClient(t, "SECRET123").searchMovies("x") as ApiResult.Err).error
        assertFalse(e.message.contains("SECRET123")); assertFalse(e.message.contains("http"))
    }

    @Test fun redactor() {
        assertEquals("u?api_key=***&q=1", Redactor.redact("u?api_key=abc&q=1"))
        assertEquals("Authorization: Bearer ***", Redactor.redact("Authorization: Bearer tok"))
    }

    @Test fun cancelledTokenSkipsRequest() {
        val t = FakeTransport { fail("no request"); ok("") }
        val tok = CancellationToken().also { it.cancel() }
        assertEquals(ErrorKind.CANCELLED, (TvmazeClient(t).searchShows("x", tok) as ApiResult.Err).error.kind)
    }

    @Test fun transportRejectsHttp() {
        try { UrlConnectionTransport().get("http://example.com", CancellationToken()); fail() } catch (_: IllegalArgumentException) {}
    }
}

class MatcherTest {
    private fun c(id: String, title: String, year: Int?, ep: String? = null) =
        Candidate(Provider.TMDB, id, MediaType.MOVIE, title, year, episodeTitle = ep)

    @Test fun exactTitleAndYearIsPreferred() {
        val o = CandidateMatcher.decide(MediaHint("The Movie", 2024), listOf(c("1", "The Movie", 2024), c("2", "The Movie 2", 2024)))
        assertEquals("1", (o as CandidateMatcher.Outcome.Preferred).candidate.providerId)
    }

    @Test fun normalizationIgnoresCaseAccentsPunctuation() {
        assertEquals(CandidateMatcher.normalize("Amélie & Co."), CandidateMatcher.normalize("amelie and co"))
    }

    @Test fun sameTitleDifferentYearsWithoutYearHintIsAmbiguous() {
        val o = CandidateMatcher.decide(MediaHint("Remake"), listOf(c("1", "Remake", 1990), c("2", "Remake", 2020)))
        assertTrue(o is CandidateMatcher.Outcome.NeedsSelection)
    }

    @Test fun yearMismatchLowersConfidence() {
        val a = CandidateMatcher.score(MediaHint("Remake", 2020), c("1", "Remake", 1990))
        val b = CandidateMatcher.score(MediaHint("Remake", 2020), c("2", "Remake", 2020))
        assertTrue(b > a)
    }

    @Test fun noCandidates() = assertEquals(CandidateMatcher.Outcome.NoMatch, CandidateMatcher.decide(MediaHint("x"), emptyList()))

    @Test fun weakMatchNeedsSelection() {
        val o = CandidateMatcher.decide(MediaHint("Alpha Beta"), listOf(c("1", "Alpha Gamma", null)))
        assertTrue(o is CandidateMatcher.Outcome.NeedsSelection)
    }
}

class LookupTest {
    private val tvmazeBody = """[{"show":{"id":1,"name":"Example Show","premiered":"2019-01-01"}}]"""

    private fun lookup(h: (String) -> HttpResponse, key: String? = null): MetadataLookup {
        val t = FakeTransport(h)
        return MetadataLookup(TvmazeClient(t), key?.let { TmdbClient(t, it) })
    }

    @Test fun episodeLookupFillsEpisodeTitle() {
        val l = lookup({ u -> if (u.contains("episodebynumber")) ok("""{"season":1,"number":2,"name":"Pilot"}""") else ok(tvmazeBody) })
        val r = l.lookup(MediaHint("Example Show", null, 1, 2)) as LookupResult.Success
        val p = r.outcome as CandidateMatcher.Outcome.Preferred
        assertEquals("Pilot", p.candidate.episodeTitle); assertEquals(Provider.TVMAZE, p.candidate.provider)
        assertEquals(2, p.candidate.episode)
    }

    @Test fun noResults() {
        val l = lookup({ ok("[]") })
        assertEquals(LookupResult.Success(CandidateMatcher.Outcome.NoMatch), l.lookup(MediaHint("Zzz", null, 1, 1)))
    }

    @Test fun missingEpisodeStillReturnsCandidate() {
        val l = lookup({ u -> if (u.contains("episodebynumber")) HttpResponse(404, "") else ok(tvmazeBody) })
        val r = (l.lookup(MediaHint("Example Show", null, 1, 99)) as LookupResult.Success).outcome
        assertNull(((r as? CandidateMatcher.Outcome.NeedsSelection)?.candidates?.first() ?: (r as CandidateMatcher.Outcome.Preferred).candidate).episodeTitle)
    }

    @Test fun rateLimitedSurfacesAsFailure() {
        val r = lookup({ HttpResponse(429, "") }).lookup(MediaHint("X", null, 1, 1)) as LookupResult.Failure
        assertEquals(ErrorKind.RATE_LIMITED, r.error.kind)
    }

    @Test fun networkFailure() {
        val r = lookup({ throw IOException() }).lookup(MediaHint("X", null, 1, 1)) as LookupResult.Failure
        assertEquals(ErrorKind.NETWORK, r.error.kind)
    }

    @Test fun movieWithoutKeyExplainsMissingKey() {
        val r = lookup({ ok("[]") }).lookup(MediaHint("Movie", 2024)) as LookupResult.Failure
        assertEquals(ErrorKind.MISSING_KEY, r.error.kind)
    }

    @Test fun movieLookupUsesYear() {
        val l = lookup({ ok("""{"results":[{"id":5,"title":"Movie","release_date":"2024-03-01"}]}""") }, "k")
        val r = (l.lookup(MediaHint("Movie", 2024)) as LookupResult.Success).outcome as CandidateMatcher.Outcome.Preferred
        assertEquals(2024, r.candidate.year); assertTrue(r.candidate.confidence >= 0.75)
    }

    @Test fun ambiguousMoviesRequireSelection() {
        val l = lookup({ ok("""{"results":[{"id":1,"title":"Remake","release_date":"1990-01-01"},{"id":2,"title":"Remake","release_date":"2020-01-01"}]}""") }, "k")
        val r = (l.lookup(MediaHint("Remake")) as LookupResult.Success).outcome
        assertTrue(r is CandidateMatcher.Outcome.NeedsSelection)
    }

    @Test fun cancelledLookup() {
        val tok = CancellationToken().also { it.cancel() }
        val r = lookup({ ok("[]") }).lookup(MediaHint("X", null, 1, 1), tok) as LookupResult.Failure
        assertEquals(ErrorKind.CANCELLED, r.error.kind)
    }
}
