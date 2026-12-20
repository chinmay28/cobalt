package io.cobalt.stalker

/**
 * Everything that can go wrong talking to a portal, as the UI needs to tell
 * it apart. Each maps to its own message.
 */
public sealed interface PortalError {
    /** No endpoint answered the handshake. */
    public data object PortalNotFound : PortalError

    /** The portal does not know, or has blocked, this MAC. */
    public data object MacNotRegistered : PortalError

    public data object AccountExpired : PortalError

    /**
     * The portal took this box, logged in afresh, and still sent nothing
     * back: it has nothing for the request (a section it does not run, say),
     * which is not the MAC's fault.
     */
    public data object NotOffered : PortalError

    /**
     * The portal knows the MAC but has it tied to another box: the serial
     * number, device IDs or signature sent are not the ones it registered.
     * [message] is the portal's own reason, e.g. "Device conflict - device_id mismatch".
     */
    public data class DeviceMismatch(val message: String) : PortalError

    /**
     * The portal would not give a link for this one channel or title:
     * `nothing_to_play` and the like, its own word in [reason]. Off air, not
     * in the package, or a passing hiccup at the portal.
     */
    public data class NoStream(val reason: String) : PortalError

    /** The account is already streaming on as many devices as it may. */
    public data object TooManyConnections : PortalError

    public data class Http(val code: Int) : PortalError

    public data class Network(val cause: Throwable) : PortalError

    /** The portal answered with something we could not read. */
    public data class Malformed(val detail: String) : PortalError
}

/**
 * Carries a [PortalError] through a [Result]: `Result` failures have to be
 * throwables. Read it back with [portalError].
 */
public class PortalException(public val error: PortalError) :
    Exception(error.toString(), (error as? PortalError.Network)?.cause)

/** The [PortalError] a failed result carries, or null if it succeeded. */
public fun Result<*>.portalError(): PortalError? = when (val e = exceptionOrNull()) {
    null -> null
    is PortalException -> e.error
    else -> PortalError.Malformed(e.message ?: e.toString())
}

internal fun fail(error: PortalError): Nothing = throw PortalException(error)

/**
 * Runs [block], turning a [PortalException] into a failed [Result]. Anything
 * else — cancellation included — propagates, as the contract asks: only
 * programmer errors throw.
 */
internal inline fun <T> portalResult(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: PortalException) {
    Result.failure(e)
}
