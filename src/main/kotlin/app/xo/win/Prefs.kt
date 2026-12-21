package app.xo.win

import java.io.File
import java.util.Properties

/** Small settings (the Android app's SharedPreferences): a properties file, written on every change. */
class Prefs(private val file: File) {
    private val p = Properties()

    init {
        try { if (file.exists()) file.inputStream().use { p.load(it) } } catch (_: Exception) {}
    }

    @Synchronized fun getString(k: String, def: String = ""): String = p.getProperty(k) ?: def
    @Synchronized fun getBoolean(k: String, def: Boolean): Boolean = p.getProperty(k)?.toBooleanStrictOrNull() ?: def
    @Synchronized fun getLong(k: String, def: Long): Long = p.getProperty(k)?.toLongOrNull() ?: def
    @Synchronized fun contains(k: String) = p.containsKey(k)

    fun putString(k: String, v: String) = edit { p.setProperty(k, v) }
    fun putBoolean(k: String, v: Boolean) = edit { p.setProperty(k, v.toString()) }
    fun putLong(k: String, v: Long) = edit { p.setProperty(k, v.toString()) }
    fun remove(k: String) = edit { p.remove(k) }

    @Synchronized private fun edit(f: () -> Unit) {
        f()
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.outputStream().use { p.store(it, "X1") }
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {}
    }

    companion object {
        val app: Prefs by lazy { Prefs(File(Paths.data, "settings.properties")) }
    }
}
