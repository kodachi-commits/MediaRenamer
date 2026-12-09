package com.mediarenamer.app
import org.junit.Assert.assertEquals
import org.junit.Test
class FilenameParserTest {
    @Test fun movie() { assertEquals(MediaHint("Example Movie", 2024), FilenameParser.parse("Example.Movie.2024.1080p.mkv")) }
    @Test fun episode() { assertEquals(MediaHint("Example Show", null, 2, 3), FilenameParser.parse("Example.Show.S02E03.mkv")) }
    @Test fun altEpisode() { assertEquals(MediaHint("Example Show", null, 1, 2), FilenameParser.parse("Example.Show.1x02.mkv")) }
    @Test fun altEpisodeSpacedTitle() { assertEquals(MediaHint("Example Show", null, 10, 5), FilenameParser.parse("Example Show - 10x05 - Pilot.mkv")) }
    @Test fun resolutionIsNotEpisode() { assertEquals(MediaHint("Movie", 2024), FilenameParser.parse("Movie.1920x1080.2024.mkv")) }
}
