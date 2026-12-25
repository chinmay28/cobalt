package io.cobalt.transfers

import io.cobalt.stalker.Stream
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What is being saved: a file the portal holds, or a channel for as long as was asked. */
@Serializable
public enum class Kind { FILE, LIVE }

/**
 * Where a job has got to. [STORING] is the share's part: every byte is
 * there, and it is putting the file away in the vault. [PAUSED] was set
 * aside by hand, with what the share holds of it kept: it waits there until
 * it is resumed.
 */
@Serializable
public enum class State { QUEUED, RUNNING, STORING, DONE, FAILED, CANCELLED, PAUSED }

/**
 * What to ask the portal for. A link to a stream lasts minutes, so a job
 * keeps what it takes to ask for a new one, and never the link.
 */
@Serializable
public sealed interface Origin {
    /** A film, an episode or a file from a portal's library. */
    @Serializable
    @SerialName("media")
    public data class Media(
        val section: String,
        val id: String,
        val name: String,
        val cmd: String?,
        val kind: String,
        val episode: Int? = null,
    ) : Origin

    /** A channel. */
    @Serializable
    @SerialName("live")
    public data class Live(val channelId: String, val number: Int, val name: String, val cmd: String) : Origin
}

/**
 * One thing to save, and how far it has got.
 *
 * - [path] is where it goes under the share's folder, the file's name last.
 * - [sent] is how many bytes the share has said it holds; [total] is the
 *   whole length, or null while nobody knows (a recording, a stream in
 *   segments).
 * - [cursor] is the source's own note of where [sent] falls in it, for
 *   sources that cannot be found again by a byte count.
 * - [endsAt] is when a recording stops, by the clock.
 * - [retryable] is false once it has failed in a way that trying again
 *   cannot mend ([Unobtainable]): all there is to do with it is remove it.
 */
@Serializable
public data class TransferJob(
    val id: String,
    val kind: Kind,
    val title: String,
    val folder: String,
    val profileId: String,
    val origin: Origin,
    val path: List<String>,
    val state: State = State.QUEUED,
    val sent: Long = 0,
    val total: Long? = null,
    val cursor: String? = null,
    val bytesPerSecond: Long = 0,
    val error: String? = null,
    val createdAt: Long,
    val endsAt: Long? = null,
    val finishedAt: Long? = null,
    val retryable: Boolean = true,
    /**
     * Send the file even though the share already holds one at [path] of the
     * same length, and put it in that one's place. Without it such a file is
     * left as it is, and the job is done with nothing sent.
     */
    val replace: Boolean = false,
    /** Done because the share already held the file, at [path] and of the same length: nothing was sent. */
    val skipped: Boolean = false,
) {
    /** Waiting or under way: something the app must stay alive for. */
    val active: Boolean get() = state == State.QUEUED || state == State.RUNNING || state == State.STORING

    /** Waiting, under way or paused: not over, so there is still something to cancel. */
    val open: Boolean get() = active || state == State.PAUSED
}

/**
 * Asks the portal for a link to what a job saves. Called every time the
 * stream is opened, since the last link may have expired. Throws if the
 * portal gives none: [Unobtainable] if asking again would change nothing,
 * anything else if the next try may fare better.
 */
public fun interface LinkSource {
    public suspend fun link(job: TransferJob): Stream
}

/**
 * What a job saves cannot be asked for at all, and [message] is why, in
 * words for the person who queued it. A [LinkSource] throws it where trying
 * again is no use: the job fails at once, saying this, and is no longer
 * [TransferJob.retryable]; any other failure is taken for the portal's and
 * tried again.
 */
public class Unobtainable(override val message: String) : Exception(message)
