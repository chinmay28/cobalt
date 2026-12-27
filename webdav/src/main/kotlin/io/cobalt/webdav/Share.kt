package io.cobalt.webdav

import java.io.IOException

/*
 * A WebDAV share, and the contract of anywhere a file is saved a part at a
 * time ([Sink]). SAND Harbor's share takes a file in parts:
 *
 * A PUT is one request for one file, and a device that is only passing a
 * film along has nowhere to keep it for a second try. So the file goes a part
 * at a time: each PUT carries a Content-Range, and the share answers with
 * Upload-Offset, how many bytes of the file it now holds. A part that did not
 * arrive whole is discarded there, so only that part is sent again. When the
 * last has landed the share stores the file.
 */

/**
 * Where files are saved: the address of a folder on the share, and the
 * password that opens it. SAND ignores the user name; it is sent because HTTP
 * Basic has one.
 */
public data class Share(val url: String, val password: String, val user: String = "cobalt") {
    /** The folder's address with one trailing slash, however it was typed. */
    val folder: String get() = url.trim().trimEnd('/') + "/"
}

/** Everything a share can say no with, as a person needs to tell it apart. */
public sealed interface DavError {
    /** Nothing answered: the wrong address, the server off, the network gone. */
    public data class Unreachable(val cause: IOException) : DavError

    public data object WrongPassword : DavError

    /** Something answered, and it is not a WebDAV share. */
    public data object NotWebDav : DavError

    /** A WebDAV share that does not take a file in parts. */
    public data object NoParts : DavError

    /** The folder a file is bound for is not there, and could not be made. */
    public data object NoFolder : DavError

    /** Another program holds a lock on the file. */
    public data object Locked : DavError

    /** The part, or the whole file, is more than the share takes. */
    public data object TooLarge : DavError

    /** The share is taking as many files in parts as it will at once. */
    public data object Busy : DavError

    /** There is no room left for the file. */
    public data object Full : DavError

    /** The place is there, and may not be written to. */
    public data object Denied : DavError

    /** Every byte arrived and the share could not store the file. Asking again tries again. */
    public data class StoreFailed(val message: String) : DavError

    public data class Refused(val code: Int, val message: String) : DavError

    /** Whether trying again later, unchanged, may work. */
    public val passing: Boolean
        get() = when (this) {
            is Unreachable, Busy, is StoreFailed -> true
            is Refused -> code >= 500 || code == 408
            else -> false
        }

    /**
     * One line a person can read on a TV. [url] is where files are saved: the
     * share's address, or the folder's path.
     */
    public fun message(url: String): String = when (this) {
        is Unreachable -> "The share did not answer at $url"
        WrongPassword -> "The share's password was not accepted"
        NotWebDav -> "$url is not a WebDAV share"
        NoParts -> "This server does not take a file in parts"
        NoFolder -> "The folder at $url is not there and could not be made"
        Locked -> "The file is locked by another program"
        TooLarge -> "The share refuses a file this large. On SAND, raise \"Largest upload\" in its machine settings."
        Busy -> "The share is already taking as many files as it will at once"
        Full -> "There is no room left at $url"
        Denied -> "Nothing may be written at $url"
        is StoreFailed -> "The file could not be stored: $message"
        is Refused -> when {
            code == 0 && message.isNotBlank() -> "Saving to $url failed: $message"
            message.isBlank() -> "The share refused the request ($code)"
            else -> "The share refused the request: $message ($code)"
        }
    }
}

/** Carries a [DavError]. Every failure of a [Sink] is one. */
public class DavException(public val error: DavError) :
    IOException(error.toString(), (error as? DavError.Unreachable)?.cause)

/** What a place files are saved to says about itself. */
public data class ShareInfo(
    /** The most bytes one part may hold. */
    val maxPartSize: Long,
    /**
     * The place does not take a file in parts: the file goes in one piece,
     * and begins again if it is interrupted.
     */
    val whole: Boolean = false,
)

/** The share's answer to a part, or to the question of how far a file has got. */
public sealed interface PartAnswer {
    /**
     * [offset] bytes of the file are on the share, which is where the next
     * part starts. Equal to the file's whole length, every byte is there and
     * the file is being stored: ask again.
     */
    public data class At(val offset: Long) : PartAnswer

    /** The file is stored. */
    public data object Stored : PartAnswer
}

/**
 * Somewhere files are saved a part at a time, whatever sort of place it is:
 * SAND Harbor's share ([WebDavClient]), a NAS or any other WebDAV server
 * ([WholeDavClient]), a folder on the device.
 *
 * The contract, which every one keeps:
 *
 * - No method returns for a failure: each throws a [DavException], whose
 *   [DavException.error] says which kind. Every method is main-safe, and
 *   cancelling the coroutine stops what it was doing.
 * - [probe] says what the place takes, and makes its folder if it is not
 *   there. It is asked before a file is begun.
 * - [putPart] is given the bytes of the file at a path from `start` on. The
 *   answer is where the place is: [PartAnswer.Stored], or [PartAnswer.At]
 *   the offset the next part starts at. A part at 0 begins the file again; a
 *   part anywhere but where the place is, is not taken.
 * - [ask] says where the place is without sending anything, and with the
 *   file's whole length has a file that is all there stored. A file of that
 *   length already there answers [PartAnswer.Stored].
 * - [delete] gives up what is there of a file, on its way or stored.
 * - Paths are lists of names under the place's folder, as people would read
 *   them.
 * - [close] lets go of whatever is held for a file under way. It is called
 *   once, when the sink is done with.
 */
public interface Sink {
    public suspend fun probe(): ShareInfo

    public suspend fun mkdirs(folders: List<String>)

    public suspend fun putPart(
        path: List<String>,
        start: Long,
        bytes: ByteArray,
        length: Int,
        total: Long?,
        sent: ((Int) -> Unit)? = null,
    ): PartAnswer

    public suspend fun ask(path: List<String>, total: Long?): PartAnswer

    public suspend fun delete(path: List<String>)

    public fun close()
}
