package com.mediarenamer.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleMatcherTest {
    private fun assoc(videos: List<String>, others: List<String>) = SubtitleMatcher.associate(
        videos.map { "v:$it" to it }, (videos + others).map { "f:$it" to it },
    )
    private fun suffixes(a: SubtitleAssociations, v: String) = a.matches["v:$v"].orEmpty().map { it.suffix }.sorted()

    @Test fun exactStemAndRecognizedSuffixesMatchCaseInsensitively() {
        val a = assoc(listOf("Movie.mkv"), listOf("Movie.srt", "movie.EN.SRT", "Movie.pt-BR.srt", "Movie.eng.forced.srt", "Movie.en.sdh.srt"))
        assertEquals(listOf("", ".EN", ".en.sdh", ".eng.forced", ".pt-BR"), suffixes(a, "Movie.mkv"))
        assertTrue(a.ambiguous.isEmpty())
    }

    @Test fun unrecognizedOrLooseNamesAreNotMatched() {
        val a = assoc(listOf("Movie.mkv"), listOf("Movie 2.srt", "Movie.extra.srt", "Movie.en.en.srt", "Movie.en.fr.srt", "Other.srt", "Movie.txt", "Movie.srt.bak", "Movie.xx.srt", "Movie.sub"))
        assertTrue(a.matches.isEmpty()); assertTrue(a.ambiguous.isEmpty())
    }

    @Test fun subtitleMatchingTwoVideosIsAmbiguousAndRejected() {
        val a = assoc(listOf("Movie.mkv", "Movie.en.mkv"), listOf("Movie.en.srt", "Movie.srt"))
        assertEquals(listOf("Movie.en.srt"), a.ambiguous.map { it.name })
        assertEquals(listOf(""), suffixes(a, "Movie.mkv"))
        val same = assoc(listOf("Movie.mkv", "Movie.mp4"), listOf("Movie.srt"))
        assertTrue(same.matches.isEmpty()); assertEquals(1, same.ambiguous.size)
    }

    @Test fun duplicateSuffixForOneVideoIsAmbiguous() {
        val a = assoc(listOf("Movie.mkv"), listOf("Movie.en.srt", "Movie.EN.srt", "Movie.fr.srt"))
        assertEquals(listOf(".fr"), suffixes(a, "Movie.mkv"))
        assertEquals(setOf("Movie.en.srt", "Movie.EN.srt"), a.ambiguous.map { it.name }.toSet())
    }

    @Test fun episodesAreIndependent() {
        val a = assoc(listOf("Show S01E01.mkv", "Show S01E02.mkv"), listOf("Show S01E01.en.srt", "Show S01E02.de.srt"))
        assertEquals(listOf(".en"), suffixes(a, "Show S01E01.mkv")); assertEquals(listOf(".de"), suffixes(a, "Show S01E02.mkv"))
    }

    @Test fun recognizedHelper() {
        assertTrue(SubtitleMatcher.recognized("")); assertTrue(SubtitleMatcher.recognized(".fre")); assertTrue(SubtitleMatcher.recognized(".forced"))
        assertFalse(SubtitleMatcher.recognized(".")); assertFalse(SubtitleMatcher.recognized(".forced.forced")); assertFalse(SubtitleMatcher.recognized("x"))
    }
}
