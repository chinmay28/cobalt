package io.cobalt.tv.save

import android.content.SharedPreferences
import io.cobalt.vps.PlayedStore
import io.cobalt.vps.VpsStore
import java.io.File

/**
 * What is known of the VPS, in the app's own settings: sealed, for there is
 * a private key in it, but for whether it is on. That is kept in the open, so
 * that a seal which can no longer be opened does not read as "off".
 */
class VpsSettings(private val prefs: SharedPreferences, private val secrets: Secrets) : VpsStore {
    override fun read(): Pair<Boolean, String?> = prefs.getBoolean(ON, false) to prefs.getString(TEXT, null)?.let(secrets::open)

    // commit, not apply: what is said to be on must be on disk before anything relies on it.
    override fun write(on: Boolean, text: String?) {
        prefs.edit().putBoolean(ON, on).putString(TEXT, text?.let(secrets::seal)).commit()
    }

    private companion object {
        const val ON = "vps_on"
        const val TEXT = "vps"
    }
}

/** What was played and is yet to be told to the VPS, in a file of the app's own: titles, and nothing that signs in anywhere. */
class PlayedFile(private val file: File) : PlayedStore {
    override fun read(): String? = runCatching { file.readText() }.getOrNull()

    override fun write(text: String?) {
        runCatching { if (text == null) file.delete() else file.writeText(text) }
    }
}
