package io.cobalt.tv.save

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.cobalt.transfers.Place
import io.cobalt.webdav.Share
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The kinds of place there are to save to. */
enum class SaveKind(val key: String) {
    /** A WebDAV share on the network: SAND Harbor's, a NAS's, any other. */
    SHARE("share"),

    /** A folder on this device's own storage. */
    FOLDER("folder");

    companion object {
        /** The kind kept as [key]. One that is not known is a share: what there was before there were kinds. */
        fun of(key: String?): SaveKind = entries.firstOrNull { it.key == key } ?: SHARE
    }
}

/**
 * Where films and recordings are saved: a WebDAV share and the password that
 * opens it, or a folder on this device. The share's address and password are
 * kept while a folder is what is saved to, so that going back is one press.
 */
data class SaveTo(
    val url: String = "",
    val password: String = "",
    val kind: SaveKind = SaveKind.SHARE,
    val dir: String = "",
    /** The user name the share is opened as. Empty for the one always sent, which SAND ignores and a NAS does not. */
    val user: String = "",
) {
    /** The share, or null until a usable address is set. */
    val share: Share?
        get() = ShareUrl.normalize(url)?.let { if (user.isBlank()) Share(it, password) else Share(it, password, user.trim()) }

    /** The place to save to, or null until one is set. */
    val place: Place?
        get() = when (kind) {
            SaveKind.SHARE -> share?.let(Place::Dav)
            SaveKind.FOLDER -> dir.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isAbsolute }?.let(Place::Folder)
        }
}

/** A folder on this device that can be saved to, as Settings offers it. */
data class LocalPlace(
    val title: String,
    val dir: File,
    /** What a person is told of it. */
    val note: String,
    /** Android asks the person before an app may write there. */
    val needsPermission: Boolean,
)

/** The folders on this device there are to save to. */
object LocalPlaces {
    /** The folder everything goes under, in a place other apps look in. */
    const val FOLDER = "Cobalt TV"

    /** From this version of Android on, an app writes its own files into Downloads unasked. */
    private const val SCOPED = 30

    /**
     * What Settings offers. [downloads] is the device's shared Downloads
     * folder, where a player or a file manager finds what is saved.
     * [appFolders] are the app's own folders on each storage volume, the
     * device's first (as `getExternalFilesDirs` gives them): on a USB drive or
     * an SD card, that folder is the only one Android lets an app write to.
     * [sdk] is the version of Android.
     */
    fun offered(downloads: File?, appFolders: List<File?>, sdk: Int): List<LocalPlace> = buildList {
        if (downloads != null) {
            add(
                LocalPlace(
                    title = "Downloads on this device",
                    dir = File(downloads, FOLDER),
                    note = "Where other apps look: a player or a file manager opens what is saved.",
                    needsPermission = sdk < SCOPED,
                ),
            )
        }
        appFolders.drop(1).filterNotNull().forEachIndexed { index, dir ->
            add(
                LocalPlace(
                    title = if (index == 0) "A drive plugged into this device" else "Another drive plugged into this device",
                    dir = dir,
                    note = "A USB drive or SD card. Android lets an app write only to its own folder on one, " +
                        "and removes that folder if the app is uninstalled.",
                    needsPermission = false,
                ),
            )
        }
        if (isEmpty()) {
            appFolders.firstOrNull()?.let {
                add(LocalPlace("This device", it, "The app's own folder, removed if the app is uninstalled.", needsPermission = false))
            }
        }
    }
}

/** What is said of a place that has been tried. (The web app's are in place.js.) */
object PlaceText {
    /** [whole] is a share's word that it takes no file in parts. */
    fun saved(place: Place, whole: Boolean): String = when {
        place is Place.Folder -> "✓ A test file was written to ${place.name} and removed."
        whole -> "✓ The share took a test file. It does not take a file in parts, so a download that is interrupted there begins again."
        else -> "✓ The share answered and took a test file."
    }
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

    /** The share, or null if none is set. */
    fun share(): Share? = _current.value.share

    /** The place to save to now, or null if none is set. */
    fun place(): Place? = _current.value.place

    /** Saves to the share at [url] from here on, opened as [user] (empty for the user name SAND is sent). */
    fun set(url: String, password: String, user: String = "") {
        val saved = _current.value.copy(url = url.trim(), password = password, kind = SaveKind.SHARE, user = user.trim())
        prefs.edit()
            .putString(URL, saved.url)
            .putString(USER, saved.user)
            .putString(PASSWORD, if (password.isEmpty()) "" else secrets.seal(password))
            .putString(KIND, saved.kind.key)
            .apply()
        _current.value = saved
    }

    /** Saves to the folder at [dir] on this device from here on. The share's address and password stay kept. */
    fun setFolder(dir: String) {
        val saved = _current.value.copy(kind = SaveKind.FOLDER, dir = dir.trim())
        prefs.edit().putString(KIND, saved.kind.key).putString(DIR, saved.dir).apply()
        _current.value = saved
    }

    private fun read(): SaveTo = SaveTo(
        url = prefs.getString(URL, "").orEmpty(),
        password = prefs.getString(PASSWORD, "").orEmpty().takeIf { it.isNotEmpty() }?.let(secrets::open).orEmpty(),
        // Kept before there were kinds, there is no kind: it was a share.
        kind = SaveKind.of(prefs.getString(KIND, null)),
        dir = prefs.getString(DIR, "").orEmpty(),
        user = prefs.getString(USER, "").orEmpty(),
    )

    private companion object {
        const val URL = "save_to_url"
        const val PASSWORD = "save_to_password"
        const val KIND = "save_to_kind"
        const val DIR = "save_to_dir"
        const val USER = "save_to_user"
    }
}
