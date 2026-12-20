package io.cobalt.webdav

import java.io.IOException

/*
 * A WebDAV share that takes a file in parts, as SAND Harbor's does.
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

    /** One line a person can read on a TV. [url] is the share's address. */
    public fun message(url: String): String = when (this) {
        is Unreachable -> "SAND did not answer at $url"
        WrongPassword -> "The password for SAND was not accepted"
        NotWebDav -> "$url is not a WebDAV share"
        NoParts -> "This server does not take a file in parts. SAND Harbor needs updating."
        NoFolder -> "The folder at $url is not there and could not be made"
        Locked -> "The file is locked on SAND by another program"
        TooLarge -> "SAND refuses a file this large. Raise \"Largest upload\" in its machine settings."
        Busy -> "SAND is already taking as many files as it will at once"
        is StoreFailed -> "SAND could not store the file: $message"
        is Refused -> if (message.isBlank()) "SAND refused the request ($code)" else "SAND refused the request: $message ($code)"
    }
}

/** Carries a [DavError]. Every failure of [WebDavClient] is one. */
public class DavException(public val error: DavError) :
    IOException(error.toString(), (error as? DavError.Unreachable)?.cause)

/** What a share says about itself. */
public data class ShareInfo(
    /** The most bytes one part may hold. */
    val maxPartSize: Long,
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
