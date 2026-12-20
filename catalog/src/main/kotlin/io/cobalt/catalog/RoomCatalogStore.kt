package io.cobalt.catalog

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import io.cobalt.stalker.Channel
import io.cobalt.stalker.Genre
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(tableName = "genres", primaryKeys = ["profileId", "id"])
internal data class GenreRow(
    val profileId: String,
    val id: String,
    val title: String,
    val number: Int?,
    /** The portal's order. */
    val position: Int,
)

@Entity(tableName = "channels", primaryKeys = ["profileId", "id"])
internal data class ChannelRow(
    val profileId: String,
    val id: String,
    val number: Int,
    val name: String,
    val cmd: String,
    val logo: String?,
    val genreId: String?,
    @ColumnInfo(defaultValue = "0") val catchupDays: Int,
)

@Entity(tableName = "syncs", primaryKeys = ["profileId"])
internal data class SyncRow(val profileId: String, val at: Long)

@Dao
internal abstract class CatalogDao {
    @Query("SELECT * FROM genres WHERE profileId = :profileId ORDER BY position")
    abstract fun genres(profileId: String): Flow<List<GenreRow>>

    @Query("SELECT * FROM channels WHERE profileId = :profileId ORDER BY number, name")
    abstract fun channels(profileId: String): Flow<List<ChannelRow>>

    @Query("SELECT * FROM channels WHERE profileId = :profileId AND genreId = :genreId ORDER BY number, name")
    abstract fun channelsIn(profileId: String, genreId: String): Flow<List<ChannelRow>>

    @Query("SELECT at FROM syncs WHERE profileId = :profileId")
    abstract suspend fun lastSync(profileId: String): Long?

    @Query("DELETE FROM genres WHERE profileId = :profileId")
    abstract suspend fun deleteGenres(profileId: String)

    @Query("DELETE FROM channels WHERE profileId = :profileId")
    abstract suspend fun deleteChannels(profileId: String)

    @Query("DELETE FROM syncs WHERE profileId = :profileId")
    abstract suspend fun deleteSync(profileId: String)

    @Insert
    abstract suspend fun insertGenres(rows: List<GenreRow>)

    @Insert
    abstract suspend fun insertChannels(rows: List<ChannelRow>)

    @Insert
    abstract suspend fun insertSync(row: SyncRow)

    @Transaction
    open suspend fun replace(profileId: String, genres: List<GenreRow>, channels: List<ChannelRow>, at: Long) {
        clear(profileId)
        insertGenres(genres)
        insertChannels(channels)
        insertSync(SyncRow(profileId, at))
    }

    @Transaction
    open suspend fun clear(profileId: String) {
        deleteGenres(profileId)
        deleteChannels(profileId)
        deleteSync(profileId)
    }
}

@Database(entities = [GenreRow::class, ChannelRow::class, SyncRow::class], version = 2, exportSchema = true)
internal abstract class CatalogDatabase : RoomDatabase() {
    abstract fun dao(): CatalogDao
}

/** [CatalogStore] on Room, in the app's private database. */
public class RoomCatalogStore private constructor(private val db: CatalogDatabase) : CatalogStore {

    private val dao = db.dao()

    override fun genres(profileId: String): Flow<List<Genre>> =
        dao.genres(profileId).map { rows -> rows.map { Genre(it.id, it.title, it.number) } }

    override fun channels(profileId: String, genreId: String?): Flow<List<Channel>> =
        (if (genreId == null) dao.channels(profileId) else dao.channelsIn(profileId, genreId))
            .map { rows -> rows.map { Channel(it.id, it.number, it.name, it.cmd, it.logo, it.genreId, it.catchupDays) } }

    override suspend fun lastSync(profileId: String): Long? = dao.lastSync(profileId)

    override suspend fun replace(profileId: String, genres: List<Genre>, channels: List<Channel>, at: Long) {
        // A portal can list one id twice; the first wins, as in the portal's own UI.
        val genreRows = genres.distinctBy { it.id }.mapIndexed { i, g -> GenreRow(profileId, g.id, g.title, g.number, i) }
        val channelRows = channels.distinctBy { it.id }.map {
            ChannelRow(profileId, it.id, it.number, it.name, it.cmd, it.logo, it.genreId, it.catchupDays)
        }
        dao.replace(profileId, genreRows, channelRows, at)
    }

    override suspend fun clear(profileId: String): Unit = dao.clear(profileId)

    public companion object {
        public fun create(context: Context): RoomCatalogStore = RoomCatalogStore(
            Room.databaseBuilder(context, CatalogDatabase::class.java, "catalog.db")
                // The catalog is a cache of the portal: on a schema change, fetch it again.
                .fallbackToDestructiveMigration()
                .build(),
        )
    }
}
