package io.cobalt.transfers

import io.cobalt.webdav.DavError
import io.cobalt.webdav.DavException
import io.cobalt.webdav.DavSink
import io.cobalt.webdav.PartAnswer
import io.cobalt.webdav.Share
import io.cobalt.webdav.ShareInfo
import io.cobalt.webdav.Sink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

/**
 * Where files are saved, as it is set: a WebDAV share (SAND Harbor's, a
 * NAS's, any other) or a folder on the device.
 *
 * Printing one never shows a share's password.
 */
public sealed interface Place {
    /** The place as a person would know it: the share's address, or the folder's path. */
    public val name: String

    /** The place as a [Sink]. [http] carries the requests to a share. */
    public fun open(http: OkHttpClient): Sink

    public class Dav(public val share: Share) : Place {
        override val name: String get() = share.folder
        override fun open(http: OkHttpClient): Sink = DavSink(share, http)
        override fun toString(): String = "Place.Dav($name)"
    }

    public class Folder(public val dir: File) : Place {
        override val name: String get() = dir.path
        override fun open(http: OkHttpClient): Sink = FolderSink(dir)
        override fun toString(): String = "Place.Folder($name)"
    }
}

/**
 * Finds out whether files can be saved to [place], the way saving one goes:
 * it asks the place what it is, makes the folder if it is not there, writes a
 * small file into it in a part, and deletes it again. It returns what the
 * place said of itself: whether it takes a file in parts.
 *
 * Throws the place's [DavException] if any of that fails. The file is
 * removed either way, as far as the place allows.
 */
public suspend fun tryPlace(place: Place, http: OkHttpClient): ShareInfo {
    val sink = place.open(http)
    try {
        val info = sink.probe()
        val random = ByteArray(6).also { SecureRandom().nextBytes(it) }
        val path = listOf(".cobalt-test-" + random.joinToString("") { "%02x".format(it) })
        val data = "Cobalt TV was here: this file can be deleted.\n".toByteArray()
        try {
            var got = sink.putPart(path, 0, data, data.size, data.size.toLong())
            var asked = 0
            while (got != PartAnswer.Stored) {
                if ((got as PartAnswer.At).offset != data.size.toLong() || asked++ >= STORED_ASKS) {
                    throw DavException(DavError.Refused(0, "a test file was taken and not stored"))
                }
                delay(STORED_EVERY)
                got = sink.ask(path, data.size.toLong())
            }
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) {
                try {
                    sink.delete(path)
                } catch (e: IOException) {
                    // It was only being tidied.
                }
            }
        }
        return info
    } finally {
        sink.close()
    }
}

private const val STORED_ASKS = 10
private const val STORED_EVERY = 300L

/**
 * A folder on the device's own storage as somewhere files are saved.
 *
 * It keeps the contract a share that takes a file in parts keeps ([Sink]),
 * so that a file is sent a part at a time and carried on with after an
 * interruption by asking how far it got:
 *
 * - A file on its way is kept beside where it is bound for, as
 *   ".name.part", and takes that name only when every byte is there and on
 *   the disk: a file with a film's name is a whole film.
 * - A part is taken only at the end of what is there, or at 0, which begins
 *   the file again.
 * - A name that would lead out of the folder ("..", or one with a separator
 *   in it) is refused.
 */
public class FolderSink(private val root: File) : Sink {

    override fun close() {}

    override suspend fun probe(): ShareInfo = io {
        if (!root.isAbsolute) fail(DavError.NoFolder)
        if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) fail(DavError.NoFolder)
        val probe = try {
            File.createTempFile(".cobalt-probe-", "", root)
        } catch (e: IOException) {
            fail(DavError.Denied)
        }
        probe.delete()
        ShareInfo(MAX_PART)
    }

    override suspend fun mkdirs(folders: List<String>): Unit = io {
        val dir = folders.filter { it.isNotEmpty() }.fold(root) { at, name -> File(at, safe(name)) }
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) fail(DavError.NoFolder)
    }

    override suspend fun putPart(
        path: List<String>,
        start: Long,
        bytes: ByteArray,
        length: Int,
        total: Long?,
        sent: ((Int) -> Unit)?,
    ): PartAnswer = io {
        require(length in 1..bytes.size) { "a part holds at least one byte" }
        val (final, partial) = file(path)
        if (start != 0L) {
            val have = size(partial)
            if (have != start) return@io PartAnswer.At(have)
        }
        try {
            RandomAccessFile(partial, "rw").use { file ->
                file.setLength(start)
                file.seek(start)
                try {
                    file.write(bytes, 0, length)
                } catch (e: IOException) {
                    // What was written of the part is taken back, so that the
                    // file is where it was: the part is sent again, not half of it.
                    runCatching { file.setLength(start) }
                    throw e
                }
            }
        } catch (e: IOException) {
            fail(failure(e, partial.parentFile))
        }
        sent?.invoke(length)
        val at = start + length
        if (total != null && at == total) store(partial, final) else PartAnswer.At(at)
    }

    override suspend fun ask(path: List<String>, total: Long?): PartAnswer = io {
        val (final, partial) = file(path)
        var have = size(partial)
        if (total == null) return@io PartAnswer.At(have)
        if (have == total && have > 0) return@io store(partial, final)
        if (have > total) {
            // More than the file holds is not this file.
            partial.delete()
            have = 0
        }
        if (have == 0L && final.isFile && final.length() == total) PartAnswer.Stored else PartAnswer.At(have)
    }

    override suspend fun delete(path: List<String>): Unit = io {
        val (final, partial) = file(path)
        for (file in listOf(partial, final)) {
            if (file.exists() && !file.delete() && file.exists()) fail(DavError.Refused(0, "${file.name} could not be removed"))
        }
    }

    /** Gives a file that is all there its name, once it is on the disk. */
    private fun store(partial: File, final: File): PartAnswer {
        try {
            RandomAccessFile(partial, "rw").use { it.fd.sync() }
            Files.move(partial.toPath(), final.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            fail(DavError.StoreFailed(e.message ?: e.javaClass.simpleName))
        }
        return PartAnswer.Stored
    }

    /** Where the file at [path] goes, and where it is kept on its way. */
    private fun file(path: List<String>): Pair<File, File> {
        val names = path.filter { it.isNotEmpty() }.map(::safe)
        require(names.isNotEmpty()) { "a file has a name" }
        val dir = names.dropLast(1).fold(root) { at, name -> File(at, name) }
        return File(dir, names.last()) to File(dir, "." + names.last() + PART)
    }

    private fun size(file: File): Long = if (file.isFile) file.length() else 0

    /** [name] if it is one name that stays in its folder; a refusal otherwise. */
    private fun safe(name: String): String {
        if (name == "." || name == ".." || name.any { it == '/' || it == '\\' || it == '\u0000' }) {
            fail(DavError.Refused(0, "a file cannot be named $name"))
        }
        return name
    }

    /** [e] as a place's failure. [dir] is the folder the file was bound for. */
    private fun failure(e: IOException, dir: File?): DavError = when {
        dir != null && !dir.isDirectory -> DavError.NoFolder
        e is AccessDeniedException || dir != null && !dir.canWrite() -> DavError.Denied
        dir != null && dir.usableSpace < LOW_SPACE || e.message.orEmpty().contains("ENOSPC") ||
            e.message.orEmpty().contains("No space left", ignoreCase = true) -> DavError.Full
        e is FileNotFoundException -> DavError.Denied
        else -> DavError.Refused(0, e.message ?: e.javaClass.simpleName)
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private companion object {
        /** The most one part may hold: what is written in one go. */
        const val MAX_PART = 16L shl 20
        const val PART = ".part"
        /** With less room than this left, a write that failed is taken to have run out of it. */
        const val LOW_SPACE = 1L shl 20

        fun fail(error: DavError): Nothing = throw DavException(error)
    }
}
