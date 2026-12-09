package com.mediarenamer.app
data class MediaHint(val title: String, val year: Int? = null, val season: Int? = null, val episode: Int? = null)
object FilenameParser {
    private val episode = Regex("""(?i)[ ._-]+S(\d{1,2})E(\d{1,3})(?!\d)""")
    private val year = Regex("""[ ._(\[]((?:19|20)\d{2})(?=$|[ ._)\]-])""")
    fun parse(filename: String): MediaHint {
        val stem = filename.substringBeforeLast('.', filename)
        val e = episode.find(stem)
        val y = year.find(stem)
        val end = listOfNotNull(e?.range?.first, y?.range?.first).minOrNull() ?: stem.length
        val title = stem.take(end).replace(Regex("""[._]+"""), " ").trim()
        return MediaHint(title, y?.groupValues?.get(1)?.toIntOrNull(), e?.groupValues?.get(1)?.toIntOrNull(), e?.groupValues?.get(2)?.toIntOrNull())
    }
}
