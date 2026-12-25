package io.cobalt.tv.save

import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaLibrary
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalException
import io.cobalt.stalker.Stream
import io.cobalt.stalker.portalError
import io.cobalt.transfers.Kind
import io.cobalt.transfers.Probed
import io.cobalt.transfers.TransferJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** What is to be saved: one title, or everything in a list. */
sealed interface PlanTarget {
    val title: String

    /** A film or episode on its own, or a series, season or album and all it holds. */
    data class Item(val item: MediaItem, val under: List<String> = emptyList()) : PlanTarget {
        override val title: String get() = item.title
    }

    /** A whole list the portal pages out: a category, a season. [under] is the folders it goes in. */
    data class Listing(override val title: String, val query: MediaQuery, val under: List<String>) : PlanTarget

    /** A list already in hand, as an older portal's numbered episodes are. */
    data class Items(override val title: String, val items: List<MediaItem>, val under: List<String>) : PlanTarget
}

/** One file found, where it goes, and what its link said of it once asked. */
data class PlannedFile(
    val item: MediaItem,
    /** Folders below the section's own, as titles. */
    val folders: List<String>,
    val bytes: Long? = null,
    val extension: String? = null,
    /** Whether its link has been asked; [bytes] may still be unknown after. */
    val sized: Boolean = false,
)

/**
 * A folder before it is saved: the files in it and how much they come to, as
 * far as that is known yet. Finding the files and then asking each one's size
 * both take a while on a large folder, so the plan is published as it fills.
 */
data class DownloadPlan(
    val title: String,
    val section: MediaSection,
    val files: List<PlannedFile> = emptyList(),
    /** Still walking the folder: [files] is not all of them yet. */
    val listing: Boolean = true,
    /** The folder holds more than [DownloadPlanner.MAX_FILES]; only that many are planned. */
    val truncated: Boolean = false,
    val error: PortalError? = null,
) {
    val sized: Int get() = files.count { it.sized }

    /** The total of the sizes known so far. */
    val bytes: Long get() = files.sumOf { it.bytes ?: 0L }

    /** Files whose link did not say how long they are (a stream, not a file). */
    val unknown: Int get() = files.count { it.sized && it.bytes == null }

    val measuring: Boolean get() = !listing && sized < files.size

    /** Everything is found; saving can start, sized or not. */
    val ready: Boolean get() = !listing && files.isNotEmpty()

    /**
     * The jobs that save this plan, in the order found. Each goes under the
     * section's folder, then its own; names that would collide in one folder
     * are numbered.
     *
     * A file the share already holds, at the same path and of the same size,
     * is left as it is and its job is done with nothing sent; [replace] has
     * every file sent and put in the old one's place.
     */
    fun jobs(profileId: String, now: Long, replace: Boolean = false, newId: () -> String): List<TransferJob> {
        val names = files.groupBy { it.folders }.flatMap { (_, group) ->
            val distinct = Names.distinct(group.map { Names.file(it.item) })
            group.zip(distinct)
        }.toMap()
        return files.map { file ->
            val folders = file.folders.map(Names::safe)
            val extension = file.extension ?: Names.defaultExtension(section)
            TransferJob(
                id = newId(),
                kind = Kind.FILE,
                title = file.item.title,
                folder = (listOf(section.title) + file.folders).joinToString(" › "),
                profileId = profileId,
                origin = file.item.toOrigin(),
                path = listOf(Names.safe(section.title)) + folders + "${names.getValue(file)}.$extension",
                total = file.bytes,
                createdAt = now,
                replace = replace,
            )
        }
    }
}

/**
 * Works out a [DownloadPlan]: walks what a target holds (a category's pages,
 * a series' seasons and episodes), then asks the portal for each file's link
 * and the link for the file's length. Nothing is saved here.
 */
class DownloadPlanner(
    /** A link's length and kind, or null if it could not be asked. */
    private val probe: suspend (Stream) -> Probed?,
    private val scope: CoroutineScope,
) {
    private val _plan = MutableStateFlow<DownloadPlan?>(null)

    /** Null when nothing is being planned. */
    val plan: StateFlow<DownloadPlan?> = _plan.asStateFlow()

    private var job: Job? = null

    /** Plans [target], in [section] of [library], in place of whatever was being planned. */
    fun start(library: MediaLibrary, target: PlanTarget, section: MediaSection) {
        job?.cancel()
        _plan.value = DownloadPlan(target.title, section)
        job = scope.launch {
            try {
                when (target) {
                    is PlanTarget.Item -> library.take(target.item, target.under, depth = 0)
                    is PlanTarget.Listing -> library.walk(target.query, target.under, depth = 0)
                    is PlanTarget.Items -> target.items.forEach { library.take(it, target.under, depth = 0) }
                }
            } catch (e: PortalException) {
                _plan.update { it?.copy(listing = false, error = e.error) }
                return@launch
            }
            _plan.update { it?.copy(listing = false) }
            library.measure()
        }
    }

    /** Stops, and forgets the plan. */
    fun cancel() {
        job?.cancel()
        job = null
        _plan.value = null
    }

    /** One file more than the plan holds has turned up: stop looking. */
    private fun over(): Boolean = _plan.value?.truncated == true

    private fun add(item: MediaItem, folders: List<String>) {
        _plan.update { plan ->
            when {
                plan == null -> null
                plan.files.size >= MAX_FILES -> plan.copy(truncated = true)
                else -> plan.copy(files = plan.files + PlannedFile(item, folders))
            }
        }
    }

    /** Every page of [query], each item taken in turn. */
    private suspend fun MediaLibrary.walk(query: MediaQuery, folders: List<String>, depth: Int) {
        val seen = HashSet<String>()
        for (page in 1..MAX_PAGES) {
            if (over()) return
            val result = items(query, page)
            val got = result.getOrNull() ?: throw PortalException(result.portalError() ?: PortalError.Malformed("list"))
            val fresh = got.items.filter { seen.add(it.id) }
            if (fresh.isEmpty()) return
            for (item in fresh) {
                if (over()) return
                take(item, folders, depth)
            }
            val total = got.total
            if (total != null && seen.size >= total) return
        }
    }

    /** One item: a file to save, or a folder to go into. */
    private suspend fun MediaLibrary.take(item: MediaItem, folders: List<String>, depth: Int) {
        if (item.section.live) return
        when {
            item.playable -> add(item, folders)
            // An older portal's numbered episodes: each plays through its series,
            // and with nothing to play it through there is nothing to ask for.
            item.episodes.isNotEmpty() -> item.episodeItems().filter { it.playable }.forEach { add(it, folders + item.title) }
            depth >= MAX_DEPTH -> Unit
            // An episode that holds files holds the one episode several ways:
            // the first is the one OK would play.
            item.kind == MediaKind.EPISODE -> {
                val query = item.children() ?: return
                val files = items(query, 1).getOrNull()?.items.orEmpty()
                files.firstOrNull { it.playable }?.let { add(it.copy(name = item.name), folders) }
            }
            else -> item.children()?.let { walk(it, folders + item.title, depth + 1) }
        }
    }

    /** Asks each file's link how long it is, a few at a time. */
    private suspend fun MediaLibrary.measure() = coroutineScope {
        val gate = Semaphore(SIZING_AT_ONCE)
        val files = _plan.value?.files.orEmpty()
        files.forEach { file ->
            launch {
                gate.withPermit {
                    val probed = try {
                        mediaStream(file.item).getOrNull()?.let { probe(it) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                    _plan.update { plan ->
                        plan?.copy(
                            files = plan.files.map {
                                if (it.item.id == file.item.id && it.folders == file.folders) {
                                    it.copy(bytes = probed?.bytes, extension = probed?.extension, sized = true)
                                } else {
                                    it
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    companion object {
        /** More than this is a library, not a folder: the plan stops and says so. */
        const val MAX_FILES = 500
        private const val MAX_PAGES = 200
        private const val MAX_DEPTH = 4
        private const val SIZING_AT_ONCE = 2
    }
}
