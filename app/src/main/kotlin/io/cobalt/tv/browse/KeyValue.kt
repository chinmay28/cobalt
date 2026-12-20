package io.cobalt.tv.browse

import android.content.SharedPreferences

/**
 * Short strings kept by name: SharedPreferences on the device, a map in a
 * test. What is kept here is how the user likes their lists set out, which
 * the portal has nowhere to keep.
 */
interface KeyValue {
    fun get(key: String): String?

    /** Keeps [value] under [key]; null forgets the key. */
    fun put(key: String, value: String?)

    fun keys(): Set<String>

    /** Forgets every key that starts with [prefix]. */
    fun forget(prefix: String) {
        keys().filter { it.startsWith(prefix) }.forEach { put(it, null) }
    }
}

/** Kept only for as long as the object is. */
class MemoryKeyValue : KeyValue {
    private val map = HashMap<String, String>()

    override fun get(key: String): String? = synchronized(map) { map[key] }

    override fun put(key: String, value: String?) {
        synchronized(map) { if (value == null) map.remove(key) else map[key] = value }
    }

    override fun keys(): Set<String> = synchronized(map) { map.keys.toSet() }
}

/** Kept on the device, under [prefix] so the names cannot meet another setting's. */
class PrefsKeyValue(private val prefs: SharedPreferences, private val prefix: String = "browse/") : KeyValue {
    override fun get(key: String): String? = prefs.getString(prefix + key, null)

    override fun put(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(prefix + key) else putString(prefix + key, value) }.apply()
    }

    override fun keys(): Set<String> =
        prefs.all.keys.filter { it.startsWith(prefix) }.mapTo(HashSet()) { it.removePrefix(prefix) }
}
