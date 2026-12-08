package android.content

import java.io.File

/** Host-only in-memory preferences. Production Android classes are not replaced in the app. */
class Context(val filesDir: File) {
    private val preferences = mutableMapOf<String, SharedPreferences>()
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences = preferences.getOrPut(name) { SharedPreferences() }
}

class SharedPreferences {
    private val values = mutableMapOf<String, Any>()
    private val listeners = mutableListOf<(String) -> Unit>()
    fun getString(key: String, default: String?): String? = values[key] as? String ?: default
    @Suppress("UNCHECKED_CAST") fun getStringSet(key: String, default: Set<String>?): Set<String>? = values[key] as? Set<String> ?: default
    fun observe(listener: (String) -> Unit) { listeners += listener }
    fun edit() = Editor()
    inner class Editor {
        private val pending = mutableMapOf<String, Any>()
        fun putString(key: String, value: String): Editor { pending[key] = value; return this }
        fun putStringSet(key: String, value: Set<String>): Editor { pending[key] = value.toSet(); return this }
        fun apply() { values.putAll(pending); pending.keys.forEach { key -> listeners.forEach { it(key) } } }
    }
}
