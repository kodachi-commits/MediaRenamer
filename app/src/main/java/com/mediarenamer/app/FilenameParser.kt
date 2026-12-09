package com.mediarenamer.app
data class MediaHint(val title: String, val year: Int? = null, val season: Int? = null, val episode: Int? = null)
object FilenameParser {
    private val episode = Regex("""(?i)[ ._-]+S(\d{1,2})E(\d{1,3})(?!\d)""")
    // NxNN style (1x02, 10x05). Season is 1-2 digits and must follow a separator, so
    // resolutions such as 1920x1080 or 720x480 are not mistaken for episodes.
    private val altEpisode = Regex("""(?i)[ ._-]+(\d{1,2})x(\d{2,3})(?![\dx])""")
    private val resolution = Regex("""(?i)[ ._-]+\d{3,4}x\d{3,4}(?=$|[ ._)\]-])""")
    private val year = Regex("""[ ._(\[]((?:19|20)\d{2})(?=$|[ ._)\]-])""")
    fun parse(filename: String): MediaHint {
        val stem = filename.substringBeforeLast('.', filename)
        val e = episode.find(stem) ?: altEpisode.find(stem)
        val y = year.find(stem)
        val r = resolution.find(stem)
        val end = listOfNotNull(e?.range?.first, y?.range?.first, r?.range?.first).minOrNull() ?: stem.length
        val title = stem.take(end).replace(Regex("""[._]+"""), " ").trim()
        return MediaHint(title, y?.groupValues?.get(1)?.toIntOrNull(), e?.groupValues?.get(1)?.toIntOrNull(), e?.groupValues?.get(2)?.toIntOrNull())
    }
}
