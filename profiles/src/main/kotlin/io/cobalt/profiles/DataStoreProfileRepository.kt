package io.cobalt.profiles

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.dataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream

/** What is on disk: one typed document, written whole. */
@Serializable
public data class ProfileStore(
    val profiles: List<Profile> = emptyList(),
    val lastOpenedId: String? = null,
)

/** JSON on disk, read leniently so a field added later does not lose the file. */
public object ProfileStoreSerializer : Serializer<ProfileStore> {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    override val defaultValue: ProfileStore = ProfileStore()

    override suspend fun readFrom(input: InputStream): ProfileStore = try {
        json.decodeFromString(ProfileStore.serializer(), input.readBytes().decodeToString())
    } catch (e: SerializationException) {
        throw CorruptionException("profiles unreadable", e)
    } catch (e: IllegalArgumentException) {
        throw CorruptionException("profiles unreadable", e)
    }

    override suspend fun writeTo(t: ProfileStore, output: OutputStream) {
        output.write(json.encodeToString(ProfileStore.serializer(), t).encodeToByteArray())
    }
}

/** [ProfileRepository] on a typed DataStore in the app's private files. */
public class DataStoreProfileRepository(private val store: DataStore<ProfileStore>) : ProfileRepository {

    override val profiles: Flow<List<Profile>> = store.data.map { it.profiles }

    override val lastOpenedId: Flow<String?> = store.data.map { s ->
        s.lastOpenedId?.takeIf { id -> s.profiles.any { it.id == id } }
    }

    override suspend fun save(profile: Profile) {
        store.updateData { s ->
            val at = s.profiles.indexOfFirst { it.id == profile.id }
            s.copy(profiles = if (at < 0) s.profiles + profile else s.profiles.toMutableList().also { it[at] = profile })
        }
    }

    override suspend fun delete(id: String) {
        store.updateData { s ->
            s.copy(
                profiles = s.profiles.filterNot { it.id == id },
                lastOpenedId = s.lastOpenedId?.takeIf { it != id },
            )
        }
    }

    override suspend fun get(id: String): Profile? = store.data.first().profiles.firstOrNull { it.id == id }

    override suspend fun setResolvedEndpoint(id: String, endpoint: String): Unit = edit(id) { it.copy(resolvedEndpoint = endpoint) }

    override suspend fun setLastChannel(id: String, channelId: String): Unit = edit(id) { it.copy(lastChannelId = channelId) }

    override suspend fun setLastOpened(id: String) {
        store.updateData { it.copy(lastOpenedId = id) }
    }

    private suspend fun edit(id: String, change: (Profile) -> Profile) {
        store.updateData { s ->
            if (s.profiles.none { it.id == id }) s
            else s.copy(profiles = s.profiles.map { if (it.id == id) change(it) else it })
        }
    }

    public companion object {
        /**
         * The app's repository. One per process: DataStore refuses a second
         * instance on the same file until [scope] is cancelled.
         */
        public fun create(
            context: Context,
            scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
        ): DataStoreProfileRepository = DataStoreProfileRepository(
            DataStoreFactory.create(ProfileStoreSerializer, scope = scope) { context.dataStoreFile("profiles.json") },
        )
    }
}
