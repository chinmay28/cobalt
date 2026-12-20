package io.cobalt.tv.save

import io.cobalt.stalker.Channel
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.transfers.Kind
import io.cobalt.transfers.Origin
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId

class NamesTest {
    private fun film(name: String, year: String? = null) =
        MediaItem(MediaSection.VOD, "1", name, "cmd", MediaKind.PLAYABLE, MediaQuery(MediaSection.VOD), year = year)

    @Test
    fun `a title becomes a name every file system takes`() {
        assertEquals("AC DC Live", Names.safe("AC/DC: Live"))
        assertEquals("What Now", Names.safe("  What?  Now. "))
        assertEquals("a b c d", Names.safe("a\\b|c\td"))
        assertEquals("Untitled", Names.safe("..."))
        assertEquals("Untitled", Names.safe(" / "))
        assertEquals(120, Names.safe("x".repeat(500)).length)
    }

    @Test
    fun `a film is named with its year, when the year is one`() {
        assertEquals("The Long Harbour (2019)", Names.file(film("The Long Harbour", "2019")))
        assertEquals("The Long Harbour", Names.file(film("The Long Harbour", "n/a")))
        assertEquals("The Long Harbour", Names.file(film("The Long Harbour")))
        // An episode's year is its series'.
        assertEquals("Episode 1", Names.file(film("Episode 1", "2021").copy(kind = MediaKind.EPISODE)))
    }

    @Test
    fun `names that repeat in a folder are numbered`() {
        assertEquals(listOf("Pilot", "Pilot (2)", "Finale", "pilot (3)"), Names.distinct(listOf("Pilot", "Pilot", "Finale", "pilot")))
    }

    @Test
    fun `a recording is named for its channel and when it began`() {
        val channel = Channel("101", 101, "Harbour News 24/7", "ffmpeg http://x/ch/101")
        // 2026-12-20 21:30 UTC.
        val start = 1_797_802_200_000L
        assertEquals("Harbour News 24 7 2026-12-20 21.30.ts", Names.recording(channel, start, ZoneId.of("UTC")))

        val job = recordingJob(channel, "p1", minutes = 90, now = start, zone = ZoneId.of("UTC"), id = "j1")
        assertEquals(Kind.LIVE, job.kind)
        assertEquals(listOf("Recordings", "Harbour News 24 7 2026-12-20 21.30.ts"), job.path)
        assertEquals(start + 90 * 60_000L, job.endsAt)
        assertEquals(Origin.Live("101", 101, "Harbour News 24/7", "ffmpeg http://x/ch/101"), job.origin)
        assertEquals(channel, (job.origin as Origin.Live).toChannel())
    }

    @Test
    fun `what a job keeps of a title asks the portal for the same thing again`() {
        val episode = film("Episode 3").copy(id = "9:3", kind = MediaKind.EPISODE, episode = 3, section = MediaSection.SERIES)
        val back = episode.toOrigin().toItem()
        assertEquals(episode.id, back.id)
        assertEquals(episode.cmd, back.cmd)
        assertEquals(episode.episode, back.episode)
        assertEquals(episode.kind, back.kind)
        assertEquals(episode.section, back.section)
        assertEquals(true, back.playable)
    }
}
