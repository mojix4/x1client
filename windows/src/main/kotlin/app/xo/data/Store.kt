package app.xo.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.UUID

data class Cfg(
    val id: String,
    val name: String,
    val kind: String,
    val host: String,
    val port: Int,
    val key: String,      // activation key for this config
    val raw: String,
)

data class Ribbon(
    val id: String,
    val name: String,
    val sub: String = "",           // subscription link, empty for a hand-made ribbon
    val configs: List<Cfg> = emptyList(),
    val entries: List<String> = emptyList(), // XO-Unblock: addresses with the unblocker on
    val hours: Int = 0,
    val wgLinks: List<String> = emptyList(),
    val updated: Long = 0,
    val usage: Usage = Usage(),     // 0.5.3: subscription-userinfo + daily readings
)

data class WgTun(val id: String, val name: String, val conf: String, val ribbon: String = "") {
    /** Same peer and same key = the same tunnel, even after a rename. */
    val ident: String get() = wgIdent(conf)
}

fun wgIdent(conf: String): String {
    fun v(k: String) = conf.lines().firstOrNull { it.trim().startsWith(k, true) }?.substringAfter("=")?.trim() ?: ""
    return v("PrivateKey") + "|" + v("Endpoint")
}

data class State(
    val ribbons: List<Ribbon> = emptyList(),
    val tunnels: List<WgTun> = emptyList(),
    val selected: String = "", // Cfg id used by the DNS tab
    val vpnSelected: String = "", // Cfg id used by the VPN tab
    val alwaysVpn: String = "",    // VPN tab overrides, one domain or IP/CIDR per line (Windows 0.1.2 = Android 0.4.3)
    val alwaysDirect: String = "",
    /** 0.5.7: split tunnel by app */
    val split: Split = Split(),
    val learnIr: Boolean = true,   // Windows 0.1.2 = Android 0.4.4: learn Iranian sites automatically
    val learnedIr: List<app.xo.xray.LearnedSite> = emptyList(),
)

/**
 * Ribbons, configs and WireGuard tunnels, kept in [dir]/xo.json (the same
 * format as the Android app). Windows copy of app/.../data/Store.kt: only
 * the storage location and the User-Agent differ.
 */
class Store(dir: File) {
    private val file = File(dir, "xo.json").also { dir.mkdirs() }
    // 0.4.1: old made-up Persian names -> "01", "02", … (only names X1 made up, never typed ones)
    private val _s = MutableStateFlow(load().let { st -> Names.migrate(st).also { if (it !== st) save(it) } })
    val state: StateFlow<State> = _s

    fun cfg(id: String): Pair<Ribbon, Cfg>? {
        for (r in _s.value.ribbons) r.configs.firstOrNull { it.id == id }?.let { return r to it }
        return null
    }

    @Synchronized
    fun edit(f: (State) -> State) {
        _s.value = f(_s.value)
        save(_s.value)
    }

    fun names(): List<String> = _s.value.ribbons.map { it.name } + _s.value.tunnels.map { it.name }

    fun addRibbon(name: String, sub: String): Ribbon {
        val r = Ribbon(newId(), name.trim().ifBlank { Names.pick(names()) }, sub.trim())
        edit { it.copy(ribbons = it.ribbons + r) }
        return r
    }

    fun renameRibbon(id: String, name: String) = edit { s ->
        s.copy(ribbons = s.ribbons.map { if (it.id == id) it.copy(name = name.trim().ifBlank { Names.pick(names()) }) else it })
    }

    /**
     * 0.2.1: changes a ribbon's name and sub link. Returns true when the link
     * changed: the caller fetches the new sub, whose configs then replace the
     * old ones (they stay until that works, so a typo does not empty the ribbon).
     */
    fun editRibbon(id: String, name: String, sub: String): Boolean {
        val old = state.value.ribbons.firstOrNull { it.id == id } ?: return false
        val link = sub.trim()
        edit { s ->
            s.copy(ribbons = s.ribbons.map {
                if (it.id != id) it
                else it.copy(name = name.trim().ifBlank { Names.pick(names()) }, sub = link,
                    // a new sub's unblocker data comes with its first fetch
                    entries = if (link != old.sub) emptyList() else it.entries, hours = if (link != old.sub) 0 else it.hours)
            })
        }
        return link != old.sub && link.isNotEmpty()
    }

    fun deleteRibbon(id: String) = edit { s ->
        val r = s.ribbons.firstOrNull { it.id == id }
        val sel = if (r?.configs?.any { it.id == s.selected } == true) "" else s.selected
        val vsel = if (r?.configs?.any { it.id == s.vpnSelected } == true) "" else s.vpnSelected
        s.copy(ribbons = s.ribbons.filterNot { it.id == id }, selected = sel, vpnSelected = vsel)
    }

    /** Adds pasted links to a ribbon; WireGuard ones go to the WireGuard tab. Returns (configs, tunnels). */
    fun addManual(ribbonId: String, text: String): Pair<Int, Int> {
        val links = Links.splitBody(text)
        val cfgs = links.filterNot { Links.isWg(it) }.mapNotNull { toCfg(it, null) }
        val wgs = links.filter { Links.isWg(it) }.mapNotNull { Links.wgConf(it) } +
            listOfNotNull(Links.confInBody(text)?.let { "WireGuard" to it })
        if (cfgs.isNotEmpty()) edit { s -> s.copy(ribbons = s.ribbons.map { if (it.id == ribbonId) it.copy(configs = it.configs + cfgs) else it }) }
        return cfgs.size to syncWg(ribbonId, wgs)
    }

    /** Adds or updates a ribbon's WireGuard tunnels. Returns how many are new. */
    private fun syncWg(ribbonId: String, wgs: List<Pair<String, String>>): Int {
        if (wgs.isEmpty()) return 0
        val rname = _s.value.ribbons.firstOrNull { it.id == ribbonId }?.name ?: ""
        var added = 0
        edit { s ->
            val tun = s.tunnels.toMutableList()
            for ((name, conf) in wgs) {
                val id = wgIdent(conf)
                val i = tun.indexOfFirst { it.ident == id }
                if (i >= 0) tun[i] = tun[i].copy(conf = conf.trim() + "\n")
                else {
                    tun += WgTun(newId(), if (rname.isNotEmpty()) "$rname · $name" else name, conf.trim() + "\n", ribbonId); added++
                }
            }
            s.copy(tunnels = tun)
        }
        return added
    }

    fun deleteCfg(ribbonId: String, cfgId: String) = edit { s ->
        s.copy(ribbons = s.ribbons.map { r -> if (r.id == ribbonId) r.copy(configs = r.configs.filterNot { it.id == cfgId }) else r },
            selected = if (s.selected == cfgId) "" else s.selected,
            vpnSelected = if (s.vpnSelected == cfgId) "" else s.vpnSelected)
    }

    /** The VPN tab's "always VPN" / "always direct" lists, as typed. */
    fun setSplit(s: Split) = edit { it.copy(split = s) }

    fun setOverrides(alwaysVpn: String, alwaysDirect: String) =
        edit { it.copy(alwaysVpn = alwaysVpn.trim(), alwaysDirect = alwaysDirect.trim()) }

    /** The learned Iranian sites; [f] gets the current list. */
    fun editLearned(f: (List<app.xo.xray.LearnedSite>) -> List<app.xo.xray.LearnedSite>) = edit { s ->
        val n = f(s.learnedIr); if (n === s.learnedIr) s else s.copy(learnedIr = n)
    }
    fun clearLearned() = edit { it.copy(learnedIr = emptyList()) }
    fun setLearnIr(on: Boolean) = edit { it.copy(learnIr = on) }

    fun select(cfgId: String) = edit { it.copy(selected = cfgId) }
    fun selectVpn(cfgId: String) = edit { it.copy(vpnSelected = cfgId) }

    /** Downloads a ribbon's subscription again; returns how many new WireGuard tunnels it brought. Throws with a readable message. */
    suspend fun refresh(ribbonId: String): Int = withContext(Dispatchers.IO) {
        val r = _s.value.ribbons.firstOrNull { it.id == ribbonId } ?: return@withContext 0
        if (r.sub.isBlank()) return@withContext 0
        val got = fetchAny(r.sub)
        val subKey = Links.subKey(r.sub)
        val old = r.configs.associateBy { it.raw }
        val selRaw = r.configs.firstOrNull { it.id == _s.value.selected }?.raw
        val vselRaw = r.configs.firstOrNull { it.id == _s.value.vpnSelected }?.raw
        val cfgs = got.links.filterNot { Links.isWg(it) }.mapNotNull { l ->
            toCfg(l, subKey)?.let { c -> old[l]?.let { c.copy(id = it.id) } ?: c }
        }
        val wg = got.links.filter { Links.isWg(it) }
        edit { s ->
            val sel = if (selRaw != null) cfgs.firstOrNull { it.raw == selRaw }?.id ?: "" else s.selected
            val vsel = if (vselRaw != null) cfgs.firstOrNull { it.raw == vselRaw }?.id ?: "" else s.vpnSelected
            s.copy(ribbons = s.ribbons.map {
                if (it.id == ribbonId) it.copy(configs = cfgs, entries = got.entries, hours = got.hours, wgLinks = wg,
                    updated = System.currentTimeMillis(), usage = readUsage(it.usage, got.usage)) else it
            }, selected = sel, vpnSelected = vsel)
        }
        syncWg(ribbonId, wg.mapNotNull { Links.wgConf(it) } + listOfNotNull(got.conf?.let { "WireGuard" to it }))
    }

    /**
     * 0.5.3: reads only the sub's usage (traffic and days left) and keeps a
     * reading for today; the configs stay as they are. Same two ways as [refresh].
     * Returns false when the server sends no usage.
     */
    suspend fun refreshUsage(ribbonId: String): Boolean = withContext(Dispatchers.IO) {
        val r = _s.value.ribbons.firstOrNull { it.id == ribbonId } ?: return@withContext false
        if (r.sub.isBlank()) return@withContext false
        val m = fetchAny(r.sub).usage ?: return@withContext false
        edit { s -> s.copy(ribbons = s.ribbons.map { if (it.id == ribbonId) it.copy(usage = readUsage(it.usage, m)) else it }) }
        true
    }

    private fun readUsage(u: Usage, m: Map<String, Long>?): Usage {
        if (m == null) return u
        val now = System.currentTimeMillis()
        return u.read(m["upload"] ?: 0, m["download"] ?: 0, m["total"] ?: 0, m["expire"] ?: 0, now, Usage.today(now))
    }

    fun wgCount(ribbonId: String) = _s.value.tunnels.count { it.ribbon == ribbonId }

    // ---- WireGuard ----
    fun addTunnel(name: String, conf: String, ribbon: String = ""): WgTun {
        val t = WgTun(newId(), name.trim().ifBlank { Names.pick(names()) }, conf.trim() + "\n", ribbon)
        edit { it.copy(tunnels = it.tunnels + t) }
        return t
    }

    fun renameTunnel(id: String, name: String) = edit { s ->
        s.copy(tunnels = s.tunnels.map { if (it.id == id) it.copy(name = name.trim().ifBlank { it.name }) else it })
    }

    /** 0.2.0 (Android 0.4.9): replaces a tunnel's .conf (the one-tap leak fix). */
    fun setTunnelConf(id: String, conf: String) = edit { s ->
        s.copy(tunnels = s.tunnels.map { if (it.id == id) it.copy(conf = conf.trim() + "\n") else it })
    }

    fun deleteTunnel(id: String) = edit { s -> s.copy(tunnels = s.tunnels.filterNot { it.id == id }) }

    /** Fetches a ribbon's subscription and syncs its WireGuard configs. Returns how many were added. */
    suspend fun importWg(ribbonId: String): Int = refresh(ribbonId)

    // ---- internals ----
    private fun toCfg(link: String, subKey: String?): Cfg? {
        val p = Links.parse(link) ?: return null
        return Cfg(newId(), p.name, p.kind, p.host, p.port, subKey ?: Links.credKey(p.cred), link)
    }

    class SubResult(val links: List<String>, val entries: List<String>, val hours: Int, val conf: String?, val usage: Map<String, Long>? = null)

    /** 0.5.1: the server answered that this sub does not exist: no use trying another way. */
    class SubNotFound : Exception("این ساب پیدا نشد (۴۰۴)")

    /**
     * 0.5.1: the other way to a sub server when the normal one fails (a
     * filtered server, or one that only answers Iran): Windows: straight out of the real adapter while a tunnel is up (the normal way goes through it).
     * Runs the fetch it is given that way, or returns null when there is no
     * other way right now.
     */
    @Volatile var other: (((java.net.Proxy?) -> SubResult) -> SubResult?)? = null

    /** 0.5.1: whether the last refresh came the other way ([other]). */
    @Volatile var lastOther = false
        private set

    /** The normal way first; if that fails for any reason but a 404, the other way. */
    private fun fetchAny(url: String): SubResult {
        lastOther = false
        val first = try { return fetchSub(url, null) } catch (e: SubNotFound) { throw e } catch (e: Exception) { e }
        val o = other ?: throw first
        val got = try { o { p -> fetchSub(url, p) } } catch (e: SubNotFound) { throw e } catch (e: Exception) {
            throw Exception(OTHER_FAIL.format(first.message ?: "-", e.message ?: "-"))
        } ?: throw first
        lastOther = true
        return got
    }

    private fun fetchSub(url: String, proxy: java.net.Proxy?): SubResult {
        val c = (if (proxy != null) URL(url).openConnection(proxy) else URL(url).openConnection()) as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "xray-one-app/0.4 (X1 Windows)")
        c.setRequestProperty("Accept", "*/*")
        try {
            val code = c.responseCode
            if (code == 404) throw SubNotFound()
            if (code !in 200..299) throw Exception("پاسخ سرور: $code")
            val usage = Usage.parse(c.getHeaderField("subscription-userinfo"))
            val body = c.inputStream.bufferedReader().readText()
            val entries = (c.getHeaderField("XO-Unblock") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val hours = c.getHeaderField("XO-Unblock-Hours")?.toIntOrNull() ?: 0
            val links = Links.splitBody(body)
            val conf = Links.confInBody(body)
            if (links.isEmpty() && conf == null) throw Exception("ساب خالی است یا غیرفعال شده")
            return SubResult(links, entries, hours, conf, usage)
        } finally {
            c.disconnect()
        }
    }

    private fun newId() = UUID.randomUUID().toString().take(12)

    private fun load(): State = try {
        val j = JSONObject(file.readText())
        State(
            ribbons = j.optJSONArray("ribbons").objs().map { r ->
                Ribbon(r.getString("id"), r.getString("name"), r.optString("sub"),
                    r.optJSONArray("configs").objs().map { c ->
                        Cfg(c.getString("id"), c.getString("name"), c.optString("kind"), c.optString("host"), c.optInt("port"),
                            c.optString("key"), c.optString("raw"))
                    },
                    r.optJSONArray("entries").strs(), r.optInt("hours"), r.optJSONArray("wg").strs(), r.optLong("updated"), Usage.fromJson(r.optJSONObject("usage")))
            },
            tunnels = j.optJSONArray("tunnels").objs().map { WgTun(it.getString("id"), it.getString("name"), it.getString("conf"), it.optString("ribbon")) },
            selected = j.optString("selected"),
            vpnSelected = j.optString("vpnSelected"),
            alwaysVpn = j.optString("alwaysVpn"),
            alwaysDirect = j.optString("alwaysDirect"),
                split = Split.fromJson(j.optJSONObject("split")),
            learnIr = j.optBoolean("learnIr", true),
            learnedIr = j.optJSONArray("learnedIr").objs().mapNotNull { o ->
                o.optString("h").takeIf { it.isNotEmpty() }?.let { app.xo.xray.LearnedSite(it, o.optLong("t"), o.optLong("u", o.optLong("t"))) }
            },
        )
    } catch (_: Exception) {
        State()
    }

    private fun save(s: State) {
        val j = JSONObject()
        j.put("ribbons", JSONArray(s.ribbons.map { r ->
            JSONObject().put("id", r.id).put("name", r.name).put("sub", r.sub).put("hours", r.hours).put("updated", r.updated).put("usage", r.usage.toJson())
                .put("entries", JSONArray(r.entries)).put("wg", JSONArray(r.wgLinks))
                .put("configs", JSONArray(r.configs.map { c ->
                    JSONObject().put("id", c.id).put("name", c.name).put("kind", c.kind).put("host", c.host).put("port", c.port)
                        .put("key", c.key).put("raw", c.raw)
                }))
        }))
        j.put("tunnels", JSONArray(s.tunnels.map { JSONObject().put("id", it.id).put("name", it.name).put("conf", it.conf).put("ribbon", it.ribbon) }))
        j.put("selected", s.selected)
        j.put("vpnSelected", s.vpnSelected)
        j.put("alwaysVpn", s.alwaysVpn)
        j.put("alwaysDirect", s.alwaysDirect)
        j.put("split", s.split.toJson())
        j.put("learnIr", s.learnIr)
        j.put("learnedIr", JSONArray(s.learnedIr.map { JSONObject().put("h", it.host).put("t", it.learnedAt).put("u", it.usedAt) }))
        val tmp = File(file.path + ".tmp")
        tmp.writeText(j.toString())
        // Windows: renameTo does not replace an existing file
        try {
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val OTHER_FAIL = "ساب از هیچ راهی دریافت نشد (راه اول: %s · راه دوم: %s)"
        /** Resolves a config host to an IPv4 address (before the DNS mode is on). */
        fun resolve4(host: String): String? = try {
            InetAddress.getAllByName(host).firstOrNull { it.address.size == 4 }?.hostAddress
        } catch (_: Exception) {
            null
        }
    }
}

private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
private fun JSONArray?.strs(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }
