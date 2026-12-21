package app.xo.data

import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 0.5.0 / Windows 0.2.1: "check for updates" from the repo's GitHub
 * releases. Android takes tags v<x.y.z> and their .apk; Windows takes
 * win-v<x.y.z> and their .msi. The parsing and the version compare are pure
 * Kotlin, so they are unit-tested.
 */
object Update {
    const val REPO = "sahand363/x1client"
    const val API = "https://api.github.com/repos/$REPO/releases?per_page=30"

    data class Rel(val version: String, val tag: String, val url: String, val page: String, val notes: String, val size: Long)

    /** x.y.z numbers of [v] ("v0.4.9", "win-v0.2.0", "0.5.0-beta" all work). */
    fun parts(v: String): List<Int> = Regex("""\d+(\.\d+)*""").find(v)?.value?.split('.')?.map { it.toIntOrNull() ?: 0 } ?: emptyList()

    /** [a] is a newer version than [b]. */
    fun newer(a: String, b: String): Boolean {
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0)
            if (d != 0) return d > 0
        }
        return false
    }

    /**
     * The newest release in [json] whose tag matches [tag] (e.g. ^v\d for
     * Android, ^win-v\d for Windows) and that has an asset ending in [ext];
     * drafts and pre-releases are skipped. Null when there is none.
     */
    fun pick(json: String, tag: Regex, ext: String): Rel? {
        val arr = try { JSONArray(json) } catch (_: Exception) { return null }
        var best: Rel? = null
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue
            val t = r.optString("tag_name")
            if (!tag.containsMatchIn(t)) continue
            val assets = r.optJSONArray("assets") ?: continue
            var url = ""; var size = 0L
            for (j in 0 until assets.length()) {
                val a = assets.optJSONObject(j) ?: continue
                if (a.optString("name").endsWith(ext, ignoreCase = true)) { url = a.optString("browser_download_url"); size = a.optLong("size"); break }
            }
            if (url.isEmpty()) continue
            val v = parts(t).joinToString(".")
            val rel = Rel(v, t, url, r.optString("html_url"), r.optString("body").take(1500), size)
            if (best == null || newer(v, best.version)) best = rel
        }
        return best
    }

    private fun open(url: String, proxy: java.net.Proxy?): HttpURLConnection {
        val c = (if (proxy != null) URL(url).openConnection(proxy) else URL(url).openConnection()) as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "X1")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        return c
    }

    /** The newest release for this platform, or null; throws when GitHub cannot be reached. Blocking. */
    /**
     * 0.5.4: through the VPN when one is on ([proxy] = its SOCKS), else
     * straight; if the VPN way fails, once more straight.
     */
    fun <T> viaVpn(proxy: java.net.Proxy?, block: (java.net.Proxy?) -> T): T =
        if (proxy == null) block(null) else try { block(proxy) } catch (e: Exception) { block(null) }

    fun latest(tag: Regex, ext: String, proxy: java.net.Proxy? = null): Rel? {
        val c = open(API, proxy)
        try {
            if (c.responseCode != 200) throw Exception("GitHub پاسخ ${c.responseCode} داد")
            return pick(c.inputStream.bufferedReader().readText(), tag, ext)
        } finally { c.disconnect() }
    }

    /** Downloads [rel] into [to] (redirects followed), calling [progress] with 0..100. Blocking. */
    fun download(rel: Rel, to: File, proxy: java.net.Proxy? = null, progress: (Int) -> Unit = {}) {
        var url = rel.url
        var c = open(url, proxy)
        // GitHub sends the file from another host: follow by hand (https -> https)
        repeat(5) {
            c.instanceFollowRedirects = false
            val code = c.responseCode
            if (code !in 300..399) return@repeat
            url = c.getHeaderField("Location") ?: throw Exception("دانلود نشد")
            c.disconnect(); c = open(url, proxy)
        }
        try {
            if (c.responseCode != 200) throw Exception("دانلود نشد (${c.responseCode})")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: rel.size
            val tmp = File(to.path + ".part")
            tmp.parentFile?.mkdirs()
            c.inputStream.use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var got = 0L; var last = -1
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); got += n
                        if (total > 0) { val p = (got * 100 / total).toInt(); if (p != last) { last = p; progress(p) } }
                    }
                }
            }
            if (total > 0 && tmp.length() != total) { tmp.delete(); throw Exception("دانلود ناقص ماند") }
            to.delete(); if (!tmp.renameTo(to)) { tmp.copyTo(to, true); tmp.delete() }
        } finally { c.disconnect() }
    }
}
