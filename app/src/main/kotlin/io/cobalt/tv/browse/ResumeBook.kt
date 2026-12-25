package io.cobalt.tv.browse

import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A film or episode left part-way, with what is needed to play it again. */
data class Resume(
    val item: MediaItem,
    val positionMs: Long,
    val lengthMs: Long,
    /** What it was opened from, "Harbour Lights · Season 1"; empty for a film. */
    val under: String = "",
    /** When it was left, in epoch milliseconds. */
    val at: Long = 0,
) {
    /** How far through it was left, 0 to 1; 0 where the length is not known. */
    val fraction: Float get() = if (lengthMs <= 0) 0f else (positionMs.toFloat() / lengthMs).coerceIn(0f, 1f)
}

/** What leaving a film at some point means for where it starts next time. */
enum class Left {
    /** Hardly begun: whatever was kept before stands. */
    BARELY_STARTED,

    /** Part-way: next time starts here. */
    PART_WAY,

    /** At the end, or in the credits: next time starts from the top. */
    FINISHED;

    companion object {
        /**
         * Under [START_MS] in is [BARELY_STARTED]. Within a minute of the end,
         * or in the last thirtieth of something long, is [FINISHED]. A
         * [lengthMs] of 0 or less is a length not known, which never finishes.
         */
        fun of(positionMs: Long, lengthMs: Long): Left = when {
            lengthMs > 0 && lengthMs - positionMs < maxOf(END_MS, lengthMs / 30) -> FINISHED
            positionMs > START_MS -> PART_WAY
            else -> BARELY_STARTED
        }

        const val START_MS = 10_000L
        const val END_MS = 60_000L
    }
}

/**
 * The films and episodes left part-way on each portal, newest first, kept on
 * the device so they are still there when the app is opened again.
 *
 * - A title appears once; leaving it again moves it to the front.
 * - Leaving it at its end takes it out ([Left.FINISHED]).
 * - At most [max] are kept for a portal; the oldest falls off.
 * - What cannot be read back (another version's, or damaged) counts as nothing kept.
 * - Safe to call from any thread.
 */
class ResumeBook(private val store: KeyValue, private val max: Int = 30) {
    private val flows = HashMap<String, MutableStateFlow<List<Resume>>>()

    private fun flow(profileId: String): MutableStateFlow<List<Resume>> = synchronized(flows) {
        flows.getOrPut(profileId) { MutableStateFlow(decode(store.get(key(profileId))).take(max)) }
    }

    /** What was left part-way on [profileId], the one left last first. */
    fun entries(profileId: String): StateFlow<List<Resume>> = flow(profileId).asStateFlow()

    /** Where [itemId] was left, or null if it was not, or was finished. */
    fun position(profileId: String, itemId: String): Long? = flow(profileId).value.firstOrNull { it.item.id == itemId }?.positionMs

    /**
     * [item] was left at [positionMs] of [lengthMs]. [under] is what it was
     * opened from; left empty, what was kept for the title before stands.
     *
     * @return what is now kept for it: null if it was finished, or never got going.
     */
    fun left(profileId: String, item: MediaItem, positionMs: Long, lengthMs: Long, under: String = "", now: Long = 0): Resume? =
        synchronized(flows) {
            val flow = flow(profileId)
            val before = flow.value.firstOrNull { it.item.id == item.id }
            val next = when (Left.of(positionMs, lengthMs)) {
                Left.BARELY_STARTED -> return before
                Left.FINISHED -> flow.value.filter { it.item.id != item.id }
                Left.PART_WAY -> {
                    val entry = Resume(item, positionMs, lengthMs, under.ifEmpty { before?.under.orEmpty() }, now)
                    (listOf(entry) + flow.value.filter { it.item.id != item.id }).take(max.coerceAtLeast(1))
                }
            }
            flow.value = next
            store.put(key(profileId), if (next.isEmpty()) null else encode(next))
            next.firstOrNull { it.item.id == item.id }
        }

    /** Takes [itemId] out, wherever it was left. */
    fun drop(profileId: String, itemId: String) {
        synchronized(flows) {
            val flow = flow(profileId)
            val next = flow.value.filter { it.item.id != itemId }
            if (next.size == flow.value.size) return
            flow.value = next
            store.put(key(profileId), if (next.isEmpty()) null else encode(next))
        }
    }

    /** Forgets what was kept for [profileId]: the portal has been removed. */
    fun forget(profileId: String) {
        synchronized(flows) {
            store.put(key(profileId), null)
            flows[profileId]?.value = emptyList()
        }
    }

    companion object {
        /** The made-up category whose list is what was left part-way. */
        const val CATEGORY_ID = "cobalt:continue"
        const val CATEGORY_TITLE = "Continue watching"

        /** The sections whose titles are kept: films and series, not songs or stations. */
        val SECTIONS: Set<MediaSection> = setOf(MediaSection.VOD, MediaSection.SERIES)

        private fun key(profileId: String) = "resume/$profileId"

        private val json = Json { ignoreUnknownKeys = true }

        internal fun encode(entries: List<Resume>): String =
            json.encodeToString(Kept.serializer(), Kept(entries = entries.map { it.kept() }))

        internal fun decode(text: String?): List<Resume> {
            if (text.isNullOrBlank()) return emptyList()
            val kept = runCatching { json.decodeFromString(Kept.serializer(), text) }.getOrNull() ?: return emptyList()
            return kept.entries.mapNotNull { runCatching { it.resume() }.getOrNull() }
        }
    }
}

// --- As kept: the app's own shape, so the portal library's can change without losing what was kept.

@Serializable
private data class Kept(val version: Int = 1, val entries: List<KeptResume> = emptyList())

@Serializable
private data class KeptResume(
    val item: KeptItem,
    val position: Long,
    val length: Long,
    val under: String = "",
    val at: Long = 0,
) {
    fun resume() = Resume(item.item(), position, length, under, at)
}

@Serializable
private data class KeptItem(
    val section: String,
    val id: String,
    val name: String,
    val cmd: String? = null,
    val kind: String,
    val parent: KeptQuery,
    val description: String? = null,
    val year: String? = null,
    val poster: String? = null,
    val rating: String? = null,
    val duration: String? = null,
    val genres: String? = null,
    val people: String? = null,
    val episode: Int? = null,
) {
    fun item() = MediaItem(
        section = MediaSection.valueOf(section),
        id = id,
        name = name,
        cmd = cmd,
        kind = MediaKind.valueOf(kind),
        parent = parent.query(),
        description = description,
        year = year,
        poster = poster,
        rating = rating,
        duration = duration,
        genres = genres,
        people = people,
        episode = episode,
    )
}

@Serializable
private data class KeptQuery(
    val section: String,
    val categoryId: String,
    val search: String? = null,
    val movieId: String? = null,
    val seasonId: String? = null,
    val episodeId: String? = null,
    val albumId: String? = null,
    val episodeNumber: Int? = null,
) {
    fun query() = MediaQuery(MediaSection.valueOf(section), categoryId, search, movieId, seasonId, episodeId, albumId, episodeNumber)
}

private fun Resume.kept() = KeptResume(
    item = KeptItem(
        section = item.section.name,
        id = item.id,
        name = item.name,
        cmd = item.cmd,
        kind = item.kind.name,
        parent = item.parent.let { KeptQuery(it.section.name, it.categoryId, it.search, it.movieId, it.seasonId, it.episodeId, it.albumId, it.episodeNumber) },
        description = item.description,
        year = item.year,
        poster = item.poster,
        rating = item.rating,
        duration = item.duration,
        genres = item.genres,
        people = item.people,
        episode = item.episode,
    ),
    position = positionMs,
    length = lengthMs,
    under = under,
    at = at,
)
