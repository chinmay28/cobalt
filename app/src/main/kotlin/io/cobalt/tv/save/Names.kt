package io.cobalt.tv.save

import io.cobalt.stalker.Channel
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.transfers.Kind
import io.cobalt.transfers.Origin
import io.cobalt.transfers.TransferJob
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * What things are called on the share. A title is a portal's to choose, and a
 * file's name is not: no slashes, nothing a Windows mount refuses, no name
 * made only of dots.
 */
object Names {
    private const val MAX = 120
    private val forbidden = Regex("""[\\/:*?"<>|\p{Cntrl}]""")
    private val spaces = Regex("""\s+""")

    /** [text] as one path segment. Never empty. */
    fun safe(text: String): String {
        val cleaned = text.replace(forbidden, " ").replace(spaces, " ").trim().trim('.').trim()
        return cleaned.take(MAX).trim().ifEmpty { "Untitled" }
    }

    /** A film as "Title (2019)"; anything else by its title. */
    fun file(item: MediaItem): String {
        val year = item.year?.trim()?.takeIf { item.kind == MediaKind.PLAYABLE && it.length == 4 && it.all(Char::isDigit) }
        return safe(if (year != null) "${item.title} ($year)" else item.title)
    }

    /** What a file is taken to be when its link does not say. */
    fun defaultExtension(section: MediaSection): String = if (section == MediaSection.AUDIO_CLUB) "mp3" else "mp4"

    /** [names] with a number put after any that repeats: "Episode 1", "Episode 1 (2)". */
    fun distinct(names: List<String>): List<String> {
        val seen = HashMap<String, Int>()
        return names.map { name ->
            val n = seen.merge(name.lowercase(), 1, Int::plus)!!
            if (n == 1) name else "$name ($n)"
        }
    }

    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm")

    /** A recording: "World Report 2026-12-20 21.30.ts". */
    fun recording(channel: Channel, startMillis: Long, zone: ZoneId): String =
        safe("${channel.name} ${stamp.format(Instant.ofEpochMilli(startMillis).atZone(zone))}") + ".ts"
}

/** What the portal is asked for again, each time a transfer needs a fresh link. */
fun MediaItem.toOrigin(): Origin.Media = Origin.Media(section.name, id, name, cmd, kind.name, episode)

fun Origin.Media.toItem(): MediaItem {
    val section = MediaSection.valueOf(section)
    return MediaItem(section, id, name, cmd, MediaKind.valueOf(kind), MediaQuery(section), episode = episode)
}

fun Channel.toOrigin(): Origin.Live = Origin.Live(id, number, name, cmd)

fun Origin.Live.toChannel(): Channel = Channel(channelId, number, name, cmd)

/** Recording [channel] from [now] for [minutes], into Recordings on the share. */
fun recordingJob(channel: Channel, profileId: String, minutes: Int, now: Long, zone: ZoneId, id: String): TransferJob = TransferJob(
    id = id,
    kind = Kind.LIVE,
    title = channel.name,
    folder = "Live TV",
    profileId = profileId,
    origin = channel.toOrigin(),
    path = listOf("Recordings", Names.recording(channel, now, zone)),
    createdAt = now,
    endsAt = now + minutes * 60_000L,
)
