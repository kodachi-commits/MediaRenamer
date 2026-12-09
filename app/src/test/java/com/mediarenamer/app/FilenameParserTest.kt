package com.mediarenamer.app
import org.junit.Assert.assertEquals
import org.junit.Test
class FilenameParserTest {
    @Test fun movie() { assertEquals(MediaHint("Example Movie", 2024), FilenameParser.parse("Example.Movie.2024.1080p.mkv")) }
    @Test fun episode() { assertEquals(MediaHint("Example Show", null, 2, 3), FilenameParser.parse("Example.Show.S02E03.mkv")) }
}
