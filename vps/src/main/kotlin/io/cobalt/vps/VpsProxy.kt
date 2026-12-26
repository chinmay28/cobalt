package io.cobalt.vps

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.OkHttpClient
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Where what is known of the VPS is kept. The text holds a private key, so
 * it is to be sealed; whether the proxy is on is kept beside it in the open,
 * to be known even when the text can no longer be read.
 */
public interface VpsStore {
    /** What [write] was given last; the text null when there is none or it cannot be read. */
    public fun read(): Pair<Boolean, String?>
    public fun write(on: Boolean, text: String?)
}

@Serializable
internal data class Config(
    val target: Target = Target(),
    val privateKey: String = "",
    val publicKey: String = "",
    /** What goes in authorized_keys. */
    val line: String = "",
    /** What the VPS showed, once a person has agreed to it. */
    val hostKey: String = "",
    /** Who the everyday tunnel signs in as; empty until setup has made one. */
    val tunnelUser: String = "",
    /** The VPS's own Cobalt's. */
    val port: Int = 0,
    val password: String = "",
    val version: String = "",
    val copied: Copied = Copied(),
    /** Who this device is to the VPS's Cobalt; empty until it has been told. */
    val clientId: String = "",
    val clientToken: String = "",
    /** How this client stood when the VPS last said; null if it never has. */
    val standing: Standing? = null,
    /** The Cobalt there is too old to keep clients, policies or what was watched. */
    val none: Boolean = false,
) {
    val ready: Boolean get() = tunnelUser.isNotEmpty() && hostKey.isNotEmpty()
    val known: HostKey? get() = hostKey.takeIf { it.isNotEmpty() }?.let(::HostKey)
    fun key() = Keys.read(privateKey, publicKey)
}

/** The steps of setting up, in order, and how much of the bar each is. */
public enum class Step(public val title: String, internal val share: Int) {
    CONNECT("Sign in to the VPS", 5),
    PROVIDER("Check that your portal answers the VPS", 15),
    INSTALL("Install Cobalt TV on the VPS", 50),
    SETTINGS("Copy your settings to it", 10),
    TUNNEL("Start the tunnel", 10),
    VERIFY("Check that everything goes by the VPS", 10),
}

/** Why setting up stopped. */
public enum class Problem {
    UNREACHABLE, KEY_REFUSED, HOST_CHANGED, NOTHING_IN_COMMON, NO_ROOT, NO_SYSTEMD, NO_CURL, NO_FORWARDING,
    PROVIDER_BLOCKED, PORTAL_FAILED, INSTALL_FAILED, SETTINGS_FAILED, TUNNEL_FAILED, VERIFY_FAILED, CANCELLED,
}

/** How setting up is getting on. */
public data class Setup(
    val phase: Phase,
    val step: Step = Step.CONNECT,
    /** Never goes down, and is 100 only when done. */
    val percent: Int = 0,
    /** What is being done at this moment. */
    val note: String = "",
    /** What to agree to, when [Phase.ASKING]. */
    val fingerprint: String = "",
    val problem: Problem? = null,
    /** The machine's own words, where it had any. */
    val detail: String = "",
    /** The key can still sign in as the user it was added for: it could not be taken out again. */
    val keyLeft: Boolean = false,
) {
    public enum class Phase { RUNNING, ASKING, FAILED, DONE }

    public val running: Boolean get() = phase == Phase.RUNNING || phase == Phase.ASKING
}

/** Everything there is to show of the VPS. */
public data class VpsStatus(
    val target: Target = Target(),
    /** The line for authorized_keys; empty before [VpsProxy.aim]. */
    val publicKey: String = "",
    val fingerprint: String = "",
    /** Setup has been through. */
    val ready: Boolean = false,
    /** Everything goes by the VPS. */
    val on: Boolean = false,
    /** It is on, and how can no longer be read: nothing goes anywhere until it is set up again or forgotten. */
    val lost: Boolean = false,
    val version: String = "",
    val copiedAtMillis: Long = 0,
    val copyFailure: String? = null,
    val tunnel: TunnelState? = null,
    val setup: Setup? = null,
    /** How this device stands among the clients of the VPS. */
    val control: ControlState = ControlState(),
)

private class Stopped(val problem: Problem, detail: String = "") : Exception(detail)

/**
 * The VPS: what is known of it, its setup and its tunnel.
 *
 * - When it was on, it is on from before the constructor returns: nothing
 *   fetched through [router] can have gone straight out first. Kept text that
 *   can no longer be read does not let anything out either ([VpsStatus.lost]).
 * - Only a person switches it off, with [switch] or [forget]. A tunnel that
 *   is down stops what it carries.
 * - What [setUp] changes here is changed only once all of it has worked:
 *   until then, and when it fails, everything goes the way it went before.
 * - While it is on, what [mirrored] gives is copied to the VPS soon after it
 *   changes.
 * - Once the VPS has said how this client stands, [switch] off and [forget]
 *   do nothing unless it is the primary or the primary lets it go straight
 *   ([ControlState.mayLeave]). What was last heard holds while the tunnel is
 *   down, and through a restart. A VPS that has never said, or cannot, holds
 *   nobody.
 * - What is given to [report] reaches the VPS now or when it can next be
 *   reached, in order, so long as the proxy was on when it was played.
 * - Every method returns at once; [status] says what came of it.
 */
public class VpsProxy(
    private val scope: CoroutineScope,
    private val router: Router,
    private val store: VpsStore,
    /** The portals, as they are now, to be copied to the VPS. */
    private val mirrored: suspend () -> List<Mirrored>,
    /** The portals, as they are now, to try the VPS with. */
    private val portals: suspend () -> List<Named>,
    private val version: String,
    private val timezone: () -> String,
    /** Goes at the end of the key's line, for whoever finds it in authorized_keys one day. */
    private val keyName: String,
    /** Called when the way out has changed, for logins made the old way to be let go. */
    private val turned: () -> Unit = {},
    private val log: (String) -> Unit = {},
    /** Writes what is installed on the VPS. */
    private val pack: (java.io.OutputStream) -> Unit = Remote::pack,
    private val mirrorEveryMillis: Long = 15_000,
    /** Where what was played waits to be told to the VPS; null to keep it only while running. */
    private val played: PlayedStore? = null,
    /** How often the VPS is asked how this client stands. */
    private val controlEveryMillis: Long = 30_000,
) {
    private val lock = Any()
    private var config = Config()
    private var on = false
    private var lost = false
    private var tunnel: Tunnel? = null
    private var setup: Setup? = null
    private var setupJob: Job? = null
    private var trust = CompletableDeferred<Boolean>()
    private var installed = false
    private var copyFailure: String? = null
    private var controlFailure: String? = null
    private val asking = Mutex()
    private val flushing = Mutex()
    private var outbox: ArrayDeque<Played>? = null
    private val outLock = Any()
    private val _status = MutableStateFlow(VpsStatus())
    public val status: StateFlow<VpsStatus> = _status.asStateFlow()

    init {
        val (wasOn, text) = store.read()
        on = wasOn
        text?.let { t -> runCatching { json.decodeFromString<Config>(t).also { if (it.privateKey.isNotEmpty()) it.key() } }.getOrNull() }?.let { config = it }
        if (on) {
            if (config.ready) turnTo(begin(config)) else {
                lost = true
                router.through { _, _ -> throw IOException("How to reach the VPS can no longer be read. Set it up again.") }
            }
        }
        publish()
        scope.launch(Dispatchers.IO) {
            while (true) {
                delay(if (mirrorOnce()) mirrorEveryMillis else mirrorEveryMillis * 4)
            }
        }
        scope.launch(Dispatchers.IO) {
            delay(controlEveryMillis / 30) // Soon after starting, and then every so often.
            while (true) {
                delay(if (hear()) controlEveryMillis else controlEveryMillis * 2)
            }
        }
    }

    /**
     * Asks the VPS how this client stands, and tells it what was played.
     * False when it was asked and would not answer.
     */
    private suspend fun hear(): Boolean {
        if (synchronized(lock) { !on || setup?.running == true }) return true
        val failure = try {
            ask("GET", "standing")
            flush()
            null
        } catch (e: ControlException) {
            e.takeIf { it.code != UNREACHABLE && it.code != UNSUPPORTED }?.message
        }
        if (failure != controlFailure) {
            controlFailure = failure
            publish()
        }
        return failure == null
    }

    /** Does [hear] now, and not at the next turn. */
    private fun poke() {
        scope.launch(Dispatchers.IO) { hear() }
    }

    private fun publish() = synchronized(lock) {
        _status.value = VpsStatus(
            target = config.target, publicKey = config.line, fingerprint = config.known?.fingerprint.orEmpty(), ready = config.ready,
            on = on, lost = lost, version = config.version, copiedAtMillis = config.copied.atMillis, copyFailure = copyFailure,
            tunnel = tunnel?.state, setup = setup,
            control = ControlState(config.standing, config.none, mayLeave(), controlFailure),
        )
    }

    private fun begin(c: Config): Tunnel {
        val key = c.key()
        val to = c.target.copy(user = c.tunnelUser)
        return Tunnel({ Ssh.open(to, key, c.known) }, log, changed = {
            publish()
            poke() // Up: the VPS can be asked now.
        }).also { it.start() }
    }

    /** Makes [next] the way out, or straight from here when null; and lets the one before go. */
    private fun turnTo(next: Tunnel?) {
        val was = synchronized(lock) { tunnel.also { tunnel = next } }
        router.through(next)
        was?.close()
    }

    private fun keep(next: Config, nowOn: Boolean = on) = synchronized(lock) {
        store.write(nowOn, if (next == Config()) null else json.encodeToString(next))
        config = next
        on = nowOn
    }

    private fun edit(change: (Config) -> Config) {
        synchronized(lock) { keep(change(config)) }
        publish()
    }

    /**
     * Says which machine to set up, and makes the key for it if there is none
     * yet. Does nothing for another machine than the one everything is going
     * by now, or while setting up. [problems] says what is no use in [to].
     */
    public fun aim(to: Target) {
        synchronized(lock) {
            if (setup?.running == true || problems(to).isNotEmpty()) return
            val elsewhere = to.host != config.target.host || to.port != config.target.port
            if (elsewhere && on && !lost) return
            // Another machine: what was known of the last is not of this one. The
            // key goes with it, so that no two machines are told of the same.
            var next = if (elsewhere) Config() else config
            if (next.privateKey.isEmpty()) {
                val (private, public) = Keys.make()
                next = next.copy(privateKey = private, publicKey = public, line = Keys.line(Keys.read(private, public), keyName))
            }
            setup = null
            installed = false
            keep(next.copy(target = to))
        }
        publish()
    }

    /** Whether the proxy may be switched off here. Call with [lock] held. */
    private fun mayLeave() = !on || config.none || config.standing?.direct != false

    /**
     * Switches the proxy on, with the tunnel setup made, or off: everything
     * then goes straight from here. Off is for the primary and those it lets.
     */
    public fun switch(to: Boolean) {
        synchronized(lock) {
            if (setup?.running == true || to == on || (to && !config.ready) || (!to && !mayLeave())) return
            keep(config, to)
        }
        turnTo(if (to) begin(config) else null)
        lost = false
        log(if (to) "everything for the portals now goes by the VPS" else "the VPS proxy was switched off: the portals are reached straight from here")
        publish()
        turned()
    }

    /**
     * Switches the proxy off and forgets the machine, the key with it. What
     * was installed there stays there. For the primary and those it lets.
     */
    public fun forget() {
        val was = synchronized(lock) {
            if (setup?.running == true || !mayLeave()) return
            val was = on
            keep(Config(), false)
            setup = null
            copyFailure = null
            controlFailure = null
            installed = false
            was
        }
        turnTo(null)
        lost = false
        publish()
        if (was) {
            log("the VPS was forgotten: the portals are reached straight from here")
            turned()
        }
    }

    /** The app is in hand again: see now whether the tunnel still stands, and not in half a minute. */
    public fun nudge() {
        synchronized(lock) { tunnel }?.nudge()
    }

    /** Lets the tunnel go for good. [router] is left turned: nothing goes straight out after. */
    public fun close() {
        synchronized(lock) { tunnel }?.close()
    }

    // --- Setting up ---

    private fun show(change: (Setup) -> Setup) {
        synchronized(lock) { setup = setup?.let(change) }
        publish()
    }

    private fun begin(step: Step) = show { it.copy(step = step, note = "", percent = maxOf(it.percent, before(step))) }

    private fun before(step: Step) = Step.entries.filter { it < step }.sumOf { it.share }

    private fun reach(part: Double, note: String) = show {
        it.copy(note = note, percent = maxOf(it.percent, (before(it.step) + part.coerceAtMost(1.0) * it.step.share).toInt()).coerceAtMost(99))
    }

    /** The key has been added: do the rest. */
    public fun setUp() {
        synchronized(lock) {
            if (setup?.running == true || config.privateKey.isEmpty()) return
            // Tried again after a step past the installing failed: it is there.
            installed = installed && setup?.phase == Setup.Phase.FAILED
            setup = Setup(Setup.Phase.RUNNING)
            trust = CompletableDeferred()
        }
        publish()
        setupJob = scope.launch(Dispatchers.IO) {
            val stopped = try {
                withTimeout(45 * 60_000L) { runSetup() }
                null
            } catch (e: CancellationException) {
                Stopped(Problem.CANCELLED)
            } catch (e: Stopped) {
                e
            } catch (e: Exception) {
                Stopped(Problem.UNREACHABLE, e.message ?: e.toString())
            }?.let { if (isActive) it else Stopped(Problem.CANCELLED) }
            show {
                if (stopped == null) it.copy(phase = Setup.Phase.DONE, percent = 100, note = "", fingerprint = "")
                else it.copy(phase = Setup.Phase.FAILED, note = "", fingerprint = "", problem = stopped.problem, detail = stopped.message.orEmpty())
            }
            poke() // Set up: time to ask how this client stands.
            log(if (stopped == null) "the VPS is set up, and everything for the portals goes by it" else "setting up the VPS stopped: ${stopped.problem} ${stopped.message}")
        }
    }

    /** Answers [Setup.Phase.ASKING]: yes, that is my machine. */
    public fun trust() {
        trust.complete(true)
    }

    /** Stops a setup that is under way. What it has done on the VPS so far stays there. */
    public fun cancel() {
        setupJob?.cancel()
    }

    /** Runs [block], which waits on the network, so that cancelling ends it; what fails in it is [problem]. */
    private suspend fun <T> attempt(problem: Problem, block: () -> T): T = try {
        runInterruptible(Dispatchers.IO, block)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Stopped) {
        throw e
    } catch (e: Exception) {
        throw Stopped(problem, e.message ?: e.toString())
    }

    private suspend fun runSetup(): Unit = coroutineScope {
        val admin = connect()
        // A connection being waited on does not hear of being cancelled: it is hung up on.
        val hangUp = launch {
            try {
                awaitCancellation()
            } finally {
                admin.close()
            }
        }
        try {
            reach(0.6, "Looking at what is there")
            val sudo = attempt(Problem.UNREACHABLE) { look(admin) }
            begin(Step.PROVIDER)
            val named = portals()
            tryAll(admin, named)
            begin(Step.INSTALL)
            if (!installed || config.port == 0) attempt(Problem.INSTALL_FAILED) { install(admin, sudo) }
            installed = true
            begin(Step.SETTINGS)
            val portals = mirrored()
            attempt(Problem.SETTINGS_FAILED) {
                Mirror(admin, config.port, config.password).copy(portals, config.copied) { copied -> edit { it.copy(copied = copied) } }
            }
            begin(Step.TUNNEL)
            reach(0.0, "Making a user there that can carry connections and do nothing else")
            val user = attempt(Problem.TUNNEL_FAILED) {
                val user = Remote.run(admin, "tunnel", sudo, mapOf("PUBLIC_KEY" to config.line))["user"].orEmpty()
                reach(0.5, "Signing in as it")
                Ssh.open(config.target.copy(user = user), config.key(), config.known).use { it.dial("127.0.0.1", config.port).close() }
                user
            }
            begin(Step.VERIFY)
            switchOver(admin, config.copy(tunnelUser = user), named)
        } finally {
            hangUp.cancel()
        }
    }

    private suspend fun connect(): Ssh {
        reach(0.0, "Connecting to ${config.target.host}")
        while (true) {
            val stranger = try {
                return runInterruptible(Dispatchers.IO) { Ssh.open(config.target, config.key(), config.known) }
            } catch (e: UnknownHost) {
                if (e.expected != null) throw Stopped(Problem.HOST_CHANGED, e.message.orEmpty())
                e
            } catch (e: KeyRefused) {
                throw Stopped(Problem.KEY_REFUSED, e.message.orEmpty())
            } catch (e: NothingInCommon) {
                throw Stopped(Problem.NOTHING_IN_COMMON, e.message.orEmpty())
            } catch (e: IOException) {
                throw Stopped(Problem.UNREACHABLE, e.message.orEmpty())
            }
            show { it.copy(phase = Setup.Phase.ASKING, fingerprint = stranger.shown.fingerprint, note = "") }
            trust.await()
            edit { it.copy(hostKey = stranger.shown.base64) }
            show { it.copy(phase = Setup.Phase.RUNNING, fingerprint = "", note = "Signing in") }
        }
    }

    private fun look(admin: Ssh): Boolean {
        val (root, sudo) = Remote.root(admin)
        if (!root && !sudo) throw Stopped(Problem.NO_ROOT)
        val said = Remote.run(admin, "check", sudo)
        when {
            said["problem"] == "no-systemd" -> throw Stopped(Problem.NO_SYSTEMD)
            said["problem"] == "no-curl" -> throw Stopped(Problem.NO_CURL)
            said["ready"] != "yes" -> throw IOException("The VPS did not say whether it is ready")
        }
        // Port 9 of its own is the emptiest there is: it is refused, or forbidden.
        try {
            admin.dial("127.0.0.1", 9).close()
        } catch (e: ForwardingForbidden) {
            throw Stopped(Problem.NO_FORWARDING, e.message.orEmpty())
        } catch (e: IOException) {
            // Refused, as it should be.
        }
        return sudo
    }

    /**
     * Finds out whether the portals work from the VPS. One that does not work
     * from here either is no fault of the VPS's, and is passed over so long
     * as another works; here is asked only while it is how they are reached.
     */
    private suspend fun tryAll(admin: Ssh, named: List<Named>) {
        val away = Router().apply { through(admin) }.route(BASE)
        var worked = 0
        var first: String? = null
        for (portal in named) {
            show { it.copy(note = "Trying ${portal.name} from the VPS") }
            val failure = Provider.trial(away, portal, streams = true)
            if (failure == null) {
                worked++
                continue
            }
            if (!on) {
                show { it.copy(note = "Trying ${portal.name} from here, to compare") }
                if (Provider.trial(router.route(BASE), portal, streams = true) == null) throw Stopped(Problem.PROVIDER_BLOCKED, "${portal.name}: $failure")
            }
            first = first ?: "${portal.name}: $failure"
        }
        if (worked == 0 && first != null) throw Stopped(if (on) Problem.PROVIDER_BLOCKED else Problem.PORTAL_FAILED, first)
    }

    private fun install(admin: Ssh, sudo: Boolean) {
        reach(0.02, "Sending Cobalt TV there")
        val dir = Remote.send(admin, sudo, pack)
        val vars = mapOf("DIR" to dir, "VERSION" to version, "NEW_PASSWORD" to config.password.ifEmpty(::newPassword), "ZONE" to timezone())
        val said = Remote.run(admin, "install", sudo, vars) { line ->
            val step = OF_SEVEN.find(line)
            if (step != null) reach(0.1 + step.groupValues[1].toInt() / 8.0, step.groupValues[2])
            else if (line.startsWith("==> ")) show { it.copy(note = line.removePrefix("==> ")) }
        }
        val port = said["port"]?.toIntOrNull()
        val password = said["password"].orEmpty()
        if (port == null || password.isEmpty()) throw IOException("The installer did not say where Cobalt TV answers")
        edit { it.copy(port = port, password = password, version = said["installed"].orEmpty()) }
    }

    /** Sends everything by the VPS, and goes back to how it was unless it can be seen to work. */
    private suspend fun switchOver(admin: Ssh, next: Config, named: List<Named>) {
        val wasOn = on && !lost
        val was = config
        val made = begin(next)
        turnTo(made)
        turned()
        try {
            show { it.copy(note = "Waiting for the tunnel") }
            if (!runInterruptible(Dispatchers.IO) { made.ready(30_000) }) throw Stopped(Problem.TUNNEL_FAILED, "It did not come up: ${made.state.failure}")
            // One portal, through the very Router everything else goes by.
            var failure: String? = null
            for (portal in named) {
                reach(0.3, "Opening ${portal.name} by the VPS")
                failure = Provider.trial(router.route(BASE), portal, streams = false)
                if (failure == null) break
            }
            if (failure != null) throw Stopped(Problem.VERIFY_FAILED, failure)
            val ways = router.ways()
            if (ways.direct > 0 || !ways.viaVps) throw Stopped(Problem.VERIFY_FAILED, "Something still went straight from here")
            reach(0.7, "Taking back the key's right to change the VPS")
            keep(next, true)
            lost = false
        } catch (e: Exception) {
            turnTo(if (wasOn) begin(was) else null)
            if (lost) router.through { _, _ -> throw IOException("How to reach the VPS can no longer be read. Set it up again.") }
            turned()
            throw e
        }
        try {
            runInterruptible(Dispatchers.IO) { Remote.run(admin, "seal", sudo = false, vars = mapOf("PUBLIC_KEY" to next.line)) }
        } catch (e: IOException) {
            log("the key could not be taken out of the VPS's authorized_keys: ${e.message}")
            show { it.copy(keyLeft = true) }
        }
    }

    // --- Keeping the copy up to date ---

    /** False when it failed, to be tried again after a longer wait. */
    private suspend fun mirrorOnce(): Boolean {
        val t = synchronized(lock) { tunnel.takeIf { on && setup?.running != true } } ?: return true
        val now = config
        if (!t.state.up) return true
        val portals = runCatching { mirrored() }.getOrElse { return false }
        if (hashOf(portals) == now.copied.hash) return true
        val failure = try {
            runInterruptible(Dispatchers.IO) {
                Mirror(t, now.port, now.password).copy(portals, now.copied) { copied ->
                    // Switched off or set up again meanwhile: that is what counts.
                    synchronized(lock) { if (tunnel === t && setup?.running != true) keep(config.copy(copied = copied)) }
                }
            }
            null
        } catch (e: IOException) {
            e.message ?: e.toString()
        }
        if (failure != null && failure != copyFailure) log("the settings could not be copied to the VPS: $failure")
        copyFailure = failure
        publish()
        return failure == null
    }

    // --- One client among those that go by the VPS ---

    /** The VPS's Cobalt, asked as this client. It can be asked only while the proxy is on and its tunnel is up. */
    public val control: ControlLink = Link()

    /**
     * Notes that something was played here, to be told to the VPS now or when
     * it can next be reached. Does nothing while the proxy is off: what is
     * watched then goes nowhere near the VPS.
     */
    public fun report(what: Played) {
        synchronized(lock) { if (!on || !config.ready || config.none) return }
        synchronized(outLock) {
            val box = waiting()
            box += if (what.at.isEmpty()) what.copy(at = Control.stamp(System.currentTimeMillis())) else what
            while (box.size > OUTBOX_HOLDS) box.removeFirst()
            save(box)
        }
        poke()
    }

    /** Call with [outLock] held. */
    private fun waiting(): ArrayDeque<Played> = outbox ?: ArrayDeque(
        played?.read()?.let { runCatching { json.decodeFromString(ListSerializer(Played.serializer()), it) }.getOrNull() }.orEmpty(),
    ).also { outbox = it }

    private fun save(box: ArrayDeque<Played>) {
        played?.write(if (box.isEmpty()) null else json.encodeToString(ListSerializer(Played.serializer()), box.toList()))
    }

    /** Tells the VPS what is waiting to be told: one telling at a time, or what two took together would be told twice. */
    private suspend fun flush() = flushing.withLock {
        while (true) {
            val batch = synchronized(outLock) { waiting().take(100) }
            if (batch.isEmpty()) return@withLock
            ask("POST", "audit", """{"entries":${json.encodeToString(ListSerializer(Played.serializer()), batch)}}""")
            synchronized(outLock) {
                val box = waiting()
                repeat(minOf(batch.size, box.size)) { box.removeFirst() }
                save(box)
            }
        }
    }

    /**
     * Puts one request to the VPS's Cobalt as this client, [path] being what
     * follows /api/control/, and returns its JSON. A client the VPS does not
     * know yet, or no longer knows, is made known first. One at a time, so
     * that an answer about how this client stands is never kept after a newer.
     */
    private suspend fun ask(method: String, path: String, body: String? = null): String = asking.withLock {
        val (c, t) = synchronized(lock) { config to tunnel.takeIf { on && !lost } }
        if (t == null || !t.state.up || c.port == 0) throw ControlException(UNREACHABLE, "The VPS cannot be reached just now")
        try {
            runInterruptible(Dispatchers.IO) { askNow(c, t, method, path, body) }
        } catch (e: ControlException) {
            throw e
        } catch (e: IOException) {
            throw ControlException(UNREACHABLE, e.message ?: e.toString())
        }
    }

    private fun askNow(c: Config, t: Tunnel, method: String, path: String, body: String?): String {
        val far = FarCobalt(t, c.port, c.password).apply { signIn() }
        var id = c.clientId
        var token = c.clientToken
        var again = true
        while (true) {
            if (id.isEmpty()) {
                val made = far.ask("POST", "/api/control/clients", """{"name":${json.encodeToString(keyName)}}""")
                if (made.status == 404) {
                    heard(t, null, true)
                    throw ControlException(UNSUPPORTED, "The Cobalt TV on the VPS is too old for this")
                }
                val who = runCatching { json.decodeFromString<Who>(made.text) }.getOrNull()
                if (made.status != 201 || who == null || who.id.isEmpty()) throw ControlException(made.code.ifEmpty { "FAILED" }, "The VPS answered ${made.status}")
                id = who.id
                token = who.token
                synchronized(lock) { if (tunnel === t) keep(config.copy(clientId = id, clientToken = token)) }
            }
            val answer = far.ask(method, "/api/control/$path", body, "$id $token")
            if (answer.status == 401 && answer.code == "NO_SUCH_CLIENT" && again) {
                // The VPS was installed afresh, or the primary removed this client.
                again = false
                id = ""
                continue
            }
            if (answer.status == 404 && path == "standing") {
                heard(t, null, true)
                throw ControlException(UNSUPPORTED, "The Cobalt TV on the VPS is too old for this")
            }
            if (answer.status !in 200..299) throw ControlException(answer.code.ifEmpty { "FAILED" }, "The VPS answered ${answer.status}")
            if (path == "standing" || path == "primary") heard(t, json.decodeFromString<Standing>(answer.text), false)
            return answer.text
        }
    }

    /** Keeps what the VPS said of how this client stands, if [t] is still the tunnel in use. */
    private fun heard(t: Tunnel, standing: Standing?, none: Boolean) {
        synchronized(lock) {
            if (tunnel !== t) return
            if (config.standing != standing || config.none != none) keep(config.copy(standing = standing, none = none))
        }
        publish()
    }

    @Serializable
    private data class Who(val id: String = "", val token: String = "")

    private inner class Link : ControlLink {
        private suspend fun stand(method: String, path: String) = json.decodeFromString<Standing>(ask(method, path))

        /** What the primary changed may be how it stands itself. */
        private suspend fun changed() {
            runCatching { ask("GET", "standing") }
        }

        override suspend fun standing() = stand("GET", "standing")
        override suspend fun claim() = stand("POST", "primary")
        override suspend fun resign() = stand("DELETE", "primary")
        override suspend fun clients() = json.decodeFromString(ListSerializer(ClientView.serializer()), ask("GET", "clients"))

        override suspend fun setClient(id: String, policy: String?, direct: Boolean?) {
            ask("PUT", "clients/$id", buildJsonObject {
                if (policy != null) put("policy", JsonPrimitive(policy))
                if (direct != null) put("direct", JsonPrimitive(direct))
            }.toString())
            changed()
        }

        override suspend fun removeClient(id: String) {
            ask("DELETE", "clients/$id")
        }

        override suspend fun policies() = json.decodeFromString(ListSerializer(Policy.serializer()), ask("GET", "policies"))

        override suspend fun savePolicy(policy: Policy): Policy {
            val text = json.encodeToString(Policy.serializer(), policy)
            val kept = if (policy.id.isEmpty()) ask("POST", "policies", text) else ask("PUT", "policies/${policy.id}", text)
            changed()
            return json.decodeFromString(Policy.serializer(), kept)
        }

        override suspend fun deletePolicy(id: String) {
            ask("DELETE", "policies/$id")
            changed()
        }

        override suspend fun watched(client: String, before: Long, limit: Int) =
            json.decodeFromString(WatchedPage.serializer(), ask("GET", "audit?client=$client&before=$before&limit=$limit"))
    }

    public companion object {
        /** A [ControlException.code]: the proxy is off or its tunnel is down. */
        public const val UNREACHABLE: String = "UNREACHABLE"

        /** A [ControlException.code]: the Cobalt on the VPS is from before there were clients. */
        public const val UNSUPPORTED: String = "UNSUPPORTED"

        /** The most that waits for a VPS that cannot be reached; the oldest go first. */
        private const val OUTBOX_HOLDS = 2000
        private val BASE = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
        private val OF_SEVEN = Regex("""^\[(\d)/7] (.*)""")
        private val HOST = Regex("^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$|^[0-9A-Fa-f:]+$")
        private val USER = Regex("^[A-Za-z_][A-Za-z0-9_.-]{0,31}$")

        private fun newPassword(): String {
            val letters = ('a'..'z') + ('A'..'Z') + ('0'..'9')
            val random = SecureRandom()
            return String(CharArray(24) { letters[random.nextInt(letters.size)] })
        }

        /** What is wrong with a target, by field ("host", "port", "user"); empty when nothing is. */
        public fun problems(to: Target): Map<String, String> = buildMap {
            if (to.host.isEmpty()) put("host", "Required") else if (to.host.length > 253 || !HOST.matches(to.host)) put("host", "An IP address or a name, like 203.0.113.7")
            if (to.port !in 1..65535) put("port", "A number, 22 unless you changed it")
            if (!USER.matches(to.user)) put("user", "A user name, like root")
        }
    }
}
