package io.cobalt.transfers

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** Where the list of jobs is kept between one run of the app and the next. */
public interface TransferStore {
    /** The jobs as last saved; none if nothing was, or it cannot be read. */
    public fun load(): List<TransferJob>

    /** Replaces what is kept. Throws [IOException] if it cannot be written. */
    public fun save(jobs: List<TransferJob>)
}

/**
 * The jobs as JSON in one file. A save writes beside the file and renames
 * over it, so a process killed half-way leaves the old list, not half of a
 * new one. A file that will not read is taken as no jobs: the uploads it
 * knew of are lost, which is better than an app that will not start.
 */
public class FileTransferStore(private val file: File) : TransferStore {
    private val json = Json { ignoreUnknownKeys = true }
    private val list = ListSerializer(TransferJob.serializer())

    @Synchronized
    override fun load(): List<TransferJob> = try {
        if (file.isFile) json.decodeFromString(list, file.readText()) else emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    override fun save(jobs: List<TransferJob>) {
        file.absoluteFile.parentFile?.mkdirs()
        val beside = File(file.absoluteFile.parentFile, file.name + ".tmp")
        beside.writeText(json.encodeToString(list, jobs))
        if (!beside.renameTo(file)) {
            // Where a rename will not replace a file, there is no atomic way.
            file.delete()
            if (!beside.renameTo(file)) throw IOException("could not write ${file.path}")
        }
    }
}

/** Jobs kept only as long as the process: for tests and previews. */
public class MemoryTransferStore(jobs: List<TransferJob> = emptyList()) : TransferStore {
    @Volatile private var kept: List<TransferJob> = jobs

    override fun load(): List<TransferJob> = kept

    override fun save(jobs: List<TransferJob>) {
        kept = jobs
    }
}
