package io.cobalt.catalog

import io.cobalt.stalker.Channel
import io.cobalt.stalker.Genre
import io.cobalt.stalker.LiveTv
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalException
import io.cobalt.stalker.Programme
import io.cobalt.stalker.Stream
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** A [CatalogStore] in memory, honouring the same contract as Room's. */
class MemoryCatalogStore : CatalogStore {
    private data class Catalog(val genres: List<Genre>, val channels: List<Channel>, val at: Long)

    private val state = MutableStateFlow(mapOf<String, Catalog>())

    override fun genres(profileId: String): Flow<List<Genre>> = state.map { it[profileId]?.genres.orEmpty() }

    override fun channels(profileId: String, genreId: String?): Flow<List<Channel>> = state.map { all ->
        all[profileId]?.channels.orEmpty().filter { genreId == null || it.genreId == genreId }.sortedBy { it.number }
    }

    override suspend fun lastSync(profileId: String): Long? = state.value[profileId]?.at

    override suspend fun replace(profileId: String, genres: List<Genre>, channels: List<Channel>, at: Long) {
        state.value = state.value + (profileId to Catalog(genres, channels, at))
    }

    override suspend fun clear(profileId: String) {
        state.value = state.value - profileId
    }
}

class FakeLiveTv : LiveTv {
    var genres: Result<List<Genre>> = Result.success(listOf(Genre("*", "All"), Genre("10", "News")))
    var channels: Result<List<Channel>> = Result.success(
        listOf(Channel("1", 1, "One", "c1", genreId = "10"), Channel("2", 2, "Two", "c2", genreId = "20")),
    )
    var epg: (String) -> Result<List<Programme>> = { Result.success(emptyList()) }
    var channelCalls = 0
    val epgCalls = mutableListOf<String>()
    var epgInFlight = 0
    var epgPeak = 0

    override suspend fun genres() = genres
    override suspend fun channels(): Result<List<Channel>> {
        channelCalls++
        return channels
    }
    override suspend fun streamUrl(channel: Channel): Result<Stream> = error("not used")
    override suspend fun shortEpg(channelId: String): Result<List<Programme>> {
        epgCalls += channelId
        epgInFlight++
        epgPeak = maxOf(epgPeak, epgInFlight)
        try {
            kotlinx.coroutines.delay(1_000)
            return epg(channelId)
        } finally {
            epgInFlight--
        }
    }
}

fun failure(error: PortalError): Result<Nothing> = Result.failure(PortalException(error))
