package io.cobalt.tv.save

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.cobalt.webdav.Share
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where films and recordings are saved: SAND's WebDAV share, and the password that opens it. */
data class SaveTo(val url: String = "", val password: String = "") {
    /** The share to save to, or null until a usable address is set. */
    val share: Share? get() = ShareUrl.normalize(url)?.let { Share(it, password) }
}

/** A share's address as typed, made into one a request can be sent to. */
object ShareUrl {
    /**
     * [text] as an http(s) address ending in a slash; "192.168.1.20:8123/dav"
     * gets http:// put before it. Null if it is not an address.
     */
    fun normalize(text: String): String? {
        val typed = text.trim()
        if (typed.isEmpty()) return null
        val withScheme = if (typed.contains("://")) typed else "http://$typed"
        val url = withScheme.toHttpUrlOrNull() ?: return null
        if (url.host.isEmpty()) return null
        return url.newBuilder().query(null).fragment(null).build().toString().trimEnd('/') + "/"
    }
}

/** Seals a secret for keeping, and opens it again. */
interface Secrets {
    fun seal(plain: String): String

    /** Null if [sealed] cannot be opened: another device's, or a key since lost. */
    fun open(sealed: String): String?
}

/**
 * Sealed with a key the Android Keystore holds and never gives out, so the
 * password is not readable from the app's files alone. Where the Keystore
 * will not make a key (it has none on some old boxes) the password is kept
 * as the app's other settings are: in its private storage, unsealed.
 */
class KeystoreSecrets(private val alias: String = "cobalt.save-to") : Secrets {
    override fun seal(plain: String): String = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        SEALED + encode(cipher.iv + cipher.doFinal(plain.toByteArray()))
    } catch (e: Exception) {
        PLAIN + encode(plain.toByteArray())
    }

    override fun open(sealed: String): String? = try {
        when {
            sealed.startsWith(PLAIN) -> String(decode(sealed.removePrefix(PLAIN)))
            sealed.startsWith(SEALED) -> {
                val bytes = decode(sealed.removePrefix(SEALED))
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV))
                String(cipher.doFinal(bytes, IV, bytes.size - IV))
            }
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV = 12
        const val SEALED = "k1:"
        const val PLAIN = "p1:"
    }
}

/** The save-to setting, kept across starts. */
class SaveToSettings(private val prefs: SharedPreferences, private val secrets: Secrets) {
    private val _current = MutableStateFlow(read())
    val current: StateFlow<SaveTo> = _current.asStateFlow()

    /** The share to save to now, or null if none is set. */
    fun share(): Share? = _current.value.share

    fun set(url: String, password: String) {
        val saved = SaveTo(url.trim(), password)
        prefs.edit()
            .putString(URL, saved.url)
            .putString(PASSWORD, if (password.isEmpty()) "" else secrets.seal(password))
            .apply()
        _current.value = saved
    }

    private fun read(): SaveTo = SaveTo(
        url = prefs.getString(URL, "").orEmpty(),
        password = prefs.getString(PASSWORD, "").orEmpty().takeIf { it.isNotEmpty() }?.let(secrets::open).orEmpty(),
    )

    private companion object {
        const val URL = "save_to_url"
        const val PASSWORD = "save_to_password"
    }
}
