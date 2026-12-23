package io.cobalt.vps

import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** How a [Tunnel] stands: up or down since when, and why it is down. */
public data class TunnelState(val up: Boolean, val sinceMillis: Long, val failure: String? = null)

/**
 * An SSH connection that is made again whenever it is lost.
 *
 * - Nothing happens before [start], or after [close].
 * - [dial] while it is down waits a little for it to come up, and then throws.
 * - One that has died without saying so is noticed within half a minute, or
 *   at once when [nudge]d.
 * - [changed] is told, on a thread of the tunnel's own, whenever [state] is
 *   another. It is safe for use by many threads at once.
 */
internal class Tunnel(
    private val open: () -> Ssh,
    private val log: (String) -> Unit = {},
    private val changed: () -> Unit = {},
    private val patienceMillis: Long = 8_000,
    private val waitMillis: (Int) -> Long = { 1_000L shl it.coerceAtMost(5) },
) : Dialer, AutoCloseable {
    private val lock = ReentrantLock()
    private val change = lock.newCondition()
    private var ssh: Ssh? = null
    private var closed = false
    private var hurry = false

    @Volatile
    var state: TunnelState = TunnelState(up = false, sinceMillis = System.currentTimeMillis())
        private set

    fun start() {
        thread(isDaemon = true, name = "vps-tunnel") { run() }
    }

    private fun run() {
        var tries = 0
        while (!lock.withLock { closed }) {
            val failure = try {
                val made = open()
                if (lock.withLock { closed }) {
                    made.close()
                    return
                }
                tries = 0
                set(made, null)
                hold(made)
                made.close()
                "The VPS hung up"
            } catch (e: IOException) {
                e.message ?: e.javaClass.simpleName
            }
            set(null, failure)
            lock.withLock {
                var left = TimeUnit.MILLISECONDS.toNanos(waitMillis(tries++))
                while (left > 0 && !closed && !hurry) left = change.awaitNanos(left)
                if (hurry) tries = 0
                hurry = false
            }
        }
    }

    /** Returns when [made] is lost. */
    private fun hold(made: Ssh) {
        while (made.up) {
            val ask = lock.withLock {
                if (closed) return
                if (!hurry) change.await(1, TimeUnit.SECONDS)
                hurry.also { hurry = false }
            }
            if (ask && !made.answers()) return
        }
    }

    private fun set(made: Ssh?, failure: String?) {
        val was = state
        lock.withLock {
            ssh = made
            state = when {
                made != null -> TunnelState(true, System.currentTimeMillis())
                was.up -> TunnelState(false, System.currentTimeMillis(), failure)
                else -> was.copy(failure = failure)
            }
            change.signalAll()
            if (closed) return
        }
        if (made != null) log("the tunnel to the VPS is up") else if (was.up || was.failure != failure) log("the tunnel to the VPS is down: $failure")
        changed()
    }

    /** The app is back in hand, or the network is another: see now whether the tunnel still is. */
    fun nudge() = lock.withLock {
        hurry = true
        change.signalAll()
    }

    /** Waits up to [millis] for it to be up. */
    fun ready(millis: Long): Boolean = wait(millis) != null

    private fun wait(millis: Long): Ssh? = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(millis)
        while (ssh == null && !closed && left > 0) left = change.awaitNanos(left)
        ssh
    }

    override fun dial(host: String, port: Int): Far = (wait(patienceMillis) ?: throw IOException("The connection to the VPS is down")).dial(host, port)

    override fun close() {
        val made = lock.withLock {
            closed = true
            change.signalAll()
            ssh.also { ssh = null }
        }
        made?.close()
    }
}
