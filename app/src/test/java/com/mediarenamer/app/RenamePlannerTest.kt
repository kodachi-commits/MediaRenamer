package com.mediarenamer.app

import com.mediarenamer.app.metadata.Candidate
import com.mediarenamer.app.metadata.MediaType
import com.mediarenamer.app.metadata.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RenamePlannerTest {
    private fun movie(t: String = "Example Movie", y: Int? = 2024) =
        Candidate(Provider.TMDB, "1", MediaType.MOVIE, t, y)
    private fun ep(show: String = "Example Show", s: Int? = 1, e: Int? = 2, et: String? = "Pilot") =
        Candidate(Provider.TVMAZE, "2", MediaType.TV, show, season = s, episode = e, episodeTitle = et)
    private fun item(id: String, name: String, c: Candidate?, sel: Boolean = true, p: NamingPreset? = null) =
        PlanItem(id, name, c, sel, p)
    private fun one(name: String, c: Candidate?, sibs: List<String>? = listOf(name), p: NamingPreset? = null) =
        RenamePlanner.plan(listOf(item("a", name, c, p = p)), sibs).single()

    @Test fun moviePreset() {
        val e = one("x.2024.mkv", movie())
        assertEquals(PlanState.READY, e.state); assertEquals("Example Movie (2024).mkv", e.proposedName)
    }
    @Test fun movieWithoutYear() = assertEquals("Example Movie.mkv", one("x.mkv", movie(y = null)).proposedName)
    @Test fun tvPreset() = assertEquals("Example Show - S01E02 - Pilot.mp4", one("x.mp4", ep()).proposedName)
    @Test fun tvSimplePreset() =
        assertEquals("Example Show - S01E02.mp4", one("x.mp4", ep(et = null), p = NamingPreset.TV_SIMPLE).proposedName)
    @Test fun largeNumbersNotTruncated() = assertEquals("S - S100E1000 - T.mkv", one("x.mkv", ep("S", 100, 1000, "T")).proposedName)
    @Test fun extensionCasePreservedAndNoExtension() {
        assertEquals("Example Movie (2024).MKV", one("x.MKV", movie()).proposedName)
        assertEquals("Example Movie (2024)", one("x", movie()).proposedName)
    }
    @Test fun missingMetadata() {
        assertEquals(PlanState.UNMATCHED, one("x.mkv", null).state)
        assertEquals(PlanState.UNMATCHED, one("x.mkv", ep(s = null)).state)
        assertEquals(PlanState.UNMATCHED, one("x.mkv", ep(e = null)).state)
        assertEquals(PlanState.UNMATCHED, one("x.mkv", ep(et = " ")).state)
    }
    @Test fun skippedWhenNotSelected() {
        val e = RenamePlanner.plan(listOf(item("a", "x.mkv", movie(), sel = false)), listOf("x.mkv")).single()
        assertEquals(PlanState.SKIPPED, e.state); assertNull(e.proposedName)
    }
    @Test fun invalidCharsSanitized() {
        val e = one("x.mkv", movie("Mission: Impossible/\\ *?\"<>|\u0007 Now"))
        assertEquals("Mission Impossible Now (2024).mkv", e.proposedName)
    }
    @Test fun emptyAndDotNamesRejected() {
        assertEquals(PlanState.UNMATCHED, one("x.mkv", movie("???", null)).state)
        assertEquals(PlanState.UNMATCHED, one("x.mkv", movie("..", null)).state)
        assertEquals(PlanState.UNMATCHED, one("x.mkv", movie("", null)).state)
    }
    @Test fun trailingDotsTrimmed() = assertEquals("Hi (2024).mkv", one("x.mkv", movie("..Hi.. ")).proposedName)
    @Test fun unsafeExtensionRejected() {
        assertEquals(PlanState.UNMATCHED, one("x.${"a".repeat(40)}", movie()).state)
    }
    @Test fun longNameBoundedKeepingExtension() {
        val e = one("x.mkv", movie("a".repeat(400)))
        assertEquals(PlanState.READY, e.state)
        assertTrue(e.proposedName!!.endsWith(".mkv"))
        assertTrue(e.proposedName!!.toByteArray().size <= 255)
    }
    @Test fun unicodeBoundNeverSplitsCodePoint() {
        val e = one("x.mkv", movie("😀".repeat(100), null))
        val n = e.proposedName!!
        assertTrue(n.toByteArray().size <= 255)
        assertTrue(n.endsWith(".mkv"))
        assertEquals(n, java.text.Normalizer.normalize(n, java.text.Normalizer.Form.NFC))
        assertTrue(n.removeSuffix(".mkv").all { it == '\uD83D' || it == '\uDE00' })
    }
    @Test fun unicodeTitlesKept() =
        assertEquals("Amélie (2001).mkv", one("x.mkv", movie("Amélie", 2001)).proposedName)
    @Test fun unchanged() {
        val e = one("Example Movie (2024).mkv", movie())
        assertEquals(PlanState.UNCHANGED, e.state)
    }
    @Test fun caseOnlyChangeAllowedAndFlagged() {
        val e = one("example movie (2024).mkv", movie())
        assertEquals(PlanState.READY, e.state); assertTrue(e.caseOnly)
    }
    @Test fun caseOnlyBlockedByOtherSibling() {
        val orig = "example movie (2024).mkv"
        val e = one(orig, movie(), listOf(orig, "EXAMPLE MOVIE (2024).MKV"))
        assertEquals(PlanState.CONFLICT, e.state)
    }
    @Test fun existingTargetConflict() {
        val e = one("x.mkv", movie(), listOf("x.mkv", "Example Movie (2024).mkv"))
        assertEquals(PlanState.CONFLICT, e.state)
        assertTrue(e.reasons.isNotEmpty())
    }
    @Test fun existingTargetDifferingOnlyInCaseConflict() {
        assertEquals(PlanState.CONFLICT, one("x.mkv", movie(), listOf("x.mkv", "EXAMPLE MOVIE (2024).MKV")).state)
    }
    @Test fun unselectedSiblingIsProtected() {
        val r = RenamePlanner.plan(
            listOf(item("a", "a.mkv", movie()), item("b", "Example Movie (2024).mkv", movie(), sel = false)),
            listOf("a.mkv", "Example Movie (2024).mkv"),
        )
        assertEquals(PlanState.CONFLICT, r[0].state); assertEquals(PlanState.SKIPPED, r[1].state)
    }
    @Test fun duplicateTargetsConflict() {
        val r = RenamePlanner.plan(
            listOf(item("a", "a.mkv", movie()), item("b", "b.mkv", movie("EXAMPLE MOVIE"))),
            listOf("a.mkv", "b.mkv"),
        )
        assertEquals(listOf(PlanState.CONFLICT, PlanState.CONFLICT), r.map { it.state })
    }
    @Test fun swapRejected() {
        val a = movie("A", null); val b = movie("B", null)
        val r = RenamePlanner.plan(
            listOf(item("1", "B.mkv", a), item("2", "A.mkv", b)), listOf("A.mkv", "B.mkv"),
        )
        assertEquals(listOf(PlanState.CONFLICT, PlanState.CONFLICT), r.map { it.state })
    }
    @Test fun chainRejected() {
        val r = RenamePlanner.plan(
            listOf(item("1", "1.mkv", movie("2", null)), item("2", "2.mkv", movie("3", null))),
            listOf("1.mkv", "2.mkv"),
        )
        assertEquals(PlanState.CONFLICT, r[0].state); assertEquals(PlanState.READY, r[1].state)
    }
    @Test fun missingInventoryBlocks() {
        val e = one("x.mkv", movie(), null)
        assertEquals(PlanState.BLOCKED, e.state)
    }
    @Test fun inventoryMissingTheFileBlocks() =
        assertEquals(PlanState.BLOCKED, one("x.mkv", movie(), listOf("other.mkv")).state)
    @Test fun unmatchedNeedsNoInventory() = assertEquals(PlanState.UNMATCHED, one("x.mkv", null, null).state)
    @Test fun deterministic() {
        val items = listOf(item("a", "a.mkv", movie()), item("b", "b.mkv", ep()), item("c", "c.mkv", null))
        val sibs = listOf("c.mkv", "a.mkv", "b.mkv")
        assertEquals(RenamePlanner.plan(items, sibs), RenamePlanner.plan(items, sibs.reversed()))
        val old = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale("tr", "TR"))
            assertEquals(RenamePlanner.plan(items, sibs), RenamePlanner.plan(items, sibs))
            assertEquals("Iİ (2024).mkv", one("x.mkv", movie("Iİ")).proposedName)
            assertEquals(PlanState.CONFLICT, one("x.mkv", movie("I"), listOf("x.mkv", "i (2024).mkv")).state)
        } finally { java.util.Locale.setDefault(old) }
    }
}
