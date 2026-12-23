package io.cobalt.vps

import com.hierynomus.sshj.key.KeyAlgorithms
import com.hierynomus.sshj.transport.cipher.BlockCiphers
import com.hierynomus.sshj.transport.cipher.GcmCiphers
import com.hierynomus.sshj.transport.kex.DHGroups
import com.hierynomus.sshj.transport.kex.ExtInfoClientFactory
import com.hierynomus.sshj.transport.mac.Macs
import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.keepalive.KeepAliveRunner
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.common.SecurityUtils
import net.schmizz.sshj.connection.channel.OpenFailException
import net.schmizz.sshj.transport.kex.DHGexSHA256
import net.schmizz.sshj.transport.kex.ECDHNistP
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.keyprovider.KeyPairWrapper
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import java.io.Closeable
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.TimeUnit

/** A machine that answers SSH, and who to be there. */
@kotlinx.serialization.Serializable
public data class Target(val host: String = "", val port: Int = 22, val user: String = "root")

/** The machine turned the key away. */
public class KeyRefused : IOException("The VPS did not take the key")

/** The machine showed another key than the [expected] one, or any when none was. */
public class UnknownHost(public val shown: HostKey, public val expected: HostKey?) :
    IOException(if (expected == null) "The VPS is not known yet" else "The VPS's key has changed: it is ${shown.fingerprint} and was ${expected.fingerprint}")

/** The machine has no kind of key, or way of agreeing on one, that this device knows. */
public class NothingInCommon(detail: String) : IOException(detail)

/** The machine opens no connections for anyone (AllowTcpForwarding no). */
public class ForwardingForbidden : IOException("The VPS opens no connections for anyone")

/** The key a machine is known by, as SSH writes one: base64 of its public key. */
@JvmInline
public value class HostKey(public val base64: String) {
    /** What ssh-keygen -l prints: SHA256:… */
    public val fingerprint: String
        get() = "SHA256:" + bytes(base64).toByteString().sha256().base64().trimEnd('=')

    /** What kind it is: "ecdsa-sha2-nistp256". */
    internal val type: String get() = Buffer.PlainBuffer(bytes(base64)).readString()

    internal companion object {
        fun of(key: PublicKey) = HostKey(blob(key))
    }
}

// Okio's, as java.util's came with Android 8.
private fun bytes(base64: String): ByteArray = requireNotNull(base64.decodeBase64()) { "not base64" }.toByteArray()

private fun blob(key: PublicKey): String = Buffer.PlainBuffer().putPublicKey(key).compactData.toByteString().base64()

/**
 * Our key pair, as text to be kept: ECDSA on P-256, which every Android and
 * every SSH server of the last ten years knows.
 */
internal object Keys {
    fun make(): Pair<String, String> {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        return pair.private.encoded.toByteString().base64() to pair.public.encoded.toByteString().base64()
    }

    fun read(private: String, public: String): KeyPair {
        val factory = KeyFactory.getInstance("EC")
        return KeyPair(factory.generatePublic(X509EncodedKeySpec(bytes(public))), factory.generatePrivate(PKCS8EncodedKeySpec(bytes(private))))
    }

    /** The line for authorized_keys, with [name] at its end. */
    fun line(pair: KeyPair, name: String): String = "${KeyType.fromKey(pair.public)} ${blob(pair.public)} $name"
}

/** Whether this device can check an Ed25519 signature. */
private val ED25519 = runCatching {
    KeyFactory.getInstance("Ed25519")
    java.security.Signature.getInstance("Ed25519")
}.isSuccess

/**
 * Only what every Android's own cryptography can do, so that nothing has to
 * be packed with the app for it: ECDSA and RSA keys, the NIST curves, AES.
 * Any OpenSSH out of the box has all of them.
 */
private class PlainConfig : DefaultConfig() {
    override fun initKeyExchangeFactories() = setKeyExchangeFactories(
        ECDHNistP.Factory256(), ECDHNistP.Factory384(), ECDHNistP.Factory521(), DHGexSHA256.Factory(),
        DHGroups.Group16SHA512(), DHGroups.Group14SHA256(), ExtInfoClientFactory(),
    )

    override fun initKeyAlgorithms() = setKeyAlgorithms(
        listOfNotNull(
            KeyAlgorithms.ECDSASHANistp256(), KeyAlgorithms.ECDSASHANistp384(), KeyAlgorithms.ECDSASHANistp521(),
            KeyAlgorithms.RSASHA512(), KeyAlgorithms.RSASHA256(),
            // Android has had it since version 13. Last, for a VPS that shows nothing else.
            KeyAlgorithms.EdDSA25519().takeIf { ED25519 },
        ),
    )

    override fun initCipherFactories() = setCipherFactories(BlockCiphers.AES128CTR(), BlockCiphers.AES256CTR(), GcmCiphers.AES128GCM(), GcmCiphers.AES256GCM())
    override fun initMACFactories() = setMACFactories(Macs.HMACSHA2256Etm(), Macs.HMACSHA2512Etm(), Macs.HMACSHA2256(), Macs.HMACSHA2512())
    override fun initFileKeyProviderFactories() = setFileKeyProviderFactories(emptyList())
}

/**
 * A connection to a machine, signed in to. It opens connections there
 * ([dial]) and runs scripts ([run]); any number of each at once, none of
 * which holds up another. [close] ends all of it.
 */
internal class Ssh private constructor(private val client: SSHClient) : Dialer, Closeable {

    val up: Boolean get() = client.isConnected && client.isAuthenticated

    override fun dial(host: String, port: Int): Far = opened { client.newDirectConnection(host, port) }.let { c ->
        object : Far {
            override val input = c.inputStream
            override val output = c.outputStream
            override fun close() {
                runCatching { c.close() }
            }
        }
    }

    private fun <T> opened(open: () -> T): T = try {
        open()
    } catch (e: OpenFailException) {
        if (e.reason == OpenFailException.Reason.ADMINISTRATIVELY_PROHIBITED) throw ForwardingForbidden()
        throw IOException("The VPS could not connect: ${e.message}")
    }

    /** Whether the machine answers, asked now and not when the next keepalive is due. */
    fun answers(): Boolean = try {
        client.connection.sendGlobalRequest("keepalive@openssh.com", true, ByteArray(0)).let { promise ->
            try {
                promise.tryRetrieve(4, TimeUnit.SECONDS) != null
            } catch (e: IOException) {
                // "No such request" is an answer too, so long as there is a machine to give it.
                up
            }
        }
    } catch (e: IOException) {
        false
    }

    /**
     * Has the machine run [command] with [input], calling [line] with each
     * line it says, and returns how it ended (0 for well).
     */
    fun exec(command: String, input: (java.io.OutputStream) -> Unit = {}, line: (String) -> Unit): Int = client.startSession().use { session ->
        val c = session.exec(command)
        val writer = kotlin.concurrent.thread(isDaemon = true, name = "vps-stdin") {
            runCatching { c.outputStream.use(input) }
        }
        c.inputStream.bufferedReader().forEachLine(line)
        writer.join(1_000)
        c.join(10, TimeUnit.SECONDS)
        c.exitStatus ?: throw IOException("The VPS hung up")
    }

    override fun close() {
        // Closing the socket is enough, and does not wait on a machine that has gone.
        runCatching { client.socket?.close() }
        runCatching { client.disconnect() }
    }

    companion object {
        private const val CONNECT_MILLIS = 15_000
        private const val KEEPALIVE_SECONDS = 15

        init {
            // The device's own cryptography, whatever it is.
            SecurityUtils.setRegisterBouncyCastle(false)
            Curves.offer()
        }

        /**
         * Signs in to [to] with [key]. [known] is the key the machine must
         * show: it throws [UnknownHost] when it shows another, or when known
         * is null; [KeyRefused] when it does not take ours; and otherwise an
         * [IOException].
         */
        fun open(to: Target, key: KeyPair, known: HostKey?): Ssh {
            val client = SSHClient(PlainConfig().apply { keepAliveProvider = KeepAliveProvider.KEEP_ALIVE })
            var stranger: UnknownHost? = null
            client.addHostKeyVerifier(object : HostKeyVerifier {
                override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
                    val shown = HostKey.of(key)
                    if (shown == known) return true
                    stranger = UnknownHost(shown, known)
                    return false
                }

                // The kind that is known: a machine has several, and is not to show another of its own.
                override fun findExistingAlgorithms(hostname: String, port: Int): List<String> =
                    when (val type = known?.type) {
                        null -> emptyList()
                        "ssh-rsa" -> listOf("rsa-sha2-512", "rsa-sha2-256")
                        else -> listOf(type)
                    }
            })
            client.connectTimeout = CONNECT_MILLIS
            client.timeout = CONNECT_MILLIS
            try {
                client.connect(to.host, to.port)
                client.auth(to.user, net.schmizz.sshj.userauth.method.AuthPublickey(KeyPairWrapper(key)))
                client.connection.timeoutMs = 20_000
                (client.connection.keepAlive as? KeepAliveRunner)?.maxAliveCount = 2
                client.connection.keepAlive.keepAliveInterval = KEEPALIVE_SECONDS
                if (!client.connection.keepAlive.isAlive) client.connection.keepAlive.start()
                // The socket's own timeout would hang up on a quiet line; the keepalive is what watches it.
                client.socket.soTimeout = 0
                return Ssh(client)
            } catch (e: Exception) {
                runCatching { client.close() }
                stranger?.let { throw it }
                if (e is UserAuthException) throw KeyRefused()
                if (e.message.orEmpty().startsWith("Unable to reach a settlement")) throw NothingInCommon(e.message!!)
                throw e as? IOException ?: IOException(e.message ?: e.javaClass.simpleName, e)
            }
        }
    }
}
