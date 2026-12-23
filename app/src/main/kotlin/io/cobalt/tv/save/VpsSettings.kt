package io.cobalt.tv.save

import android.content.SharedPreferences
import io.cobalt.vps.VpsStore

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
