package app.xo.win

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One network adapter's DNS setting. [v4]/[v6] null = automatic (DHCP), else the static list. */
data class AdapterDns(
    val index: Int,
    val alias: String,
    val guid: String,
    val desc: String = "",
    val up: Boolean = true,
    val gateway: Boolean = true,
    val v4: List<String>? = null,
    val v6: List<String>? = null,
)

/** What X1 changed, written to disk BEFORE the change so any later run (or the boot task) can put it back. */
data class DnsBackup(val server: String, val adapters: List<AdapterDns>, val nrpt: Boolean, val time: Long)

/** The few system operations the DNS mode needs; Windows does them with netsh/PowerShell, tests with a fake. */
interface DnsSystem {
    /** Every adapter, up or not, with its current static DNS (or null for automatic). */
    fun adapters(): List<AdapterDns>
    /** Sets the IPv4 DNS of adapter [index] to [servers] (null = back to automatic). */
    fun setV4(index: Int, servers: List<String>?): Boolean
    /** A Name Resolution Policy rule for "." so every lookup goes to [server], whatever adapter or IPv6 DNS Windows would pick. */
    fun addNrpt(server: String): Boolean
    fun removeNrpt(): Boolean
    fun flush()
    /** A boot-time task that puts DNS back if X1 never gets the chance (power cut, killed). */
    fun armBootRestore(): Boolean
    fun disarmBootRestore()
}

/**
 * Points the system DNS at an XRay One entry and puts it back afterwards,
 * even after a crash: the original settings are saved to [file] first,
 * changes are made only after that write succeeds, and the file is deleted
 * only once everything is back. A file left behind is restored at the next
 * start of X1 (or by the boot task).
 */
class DnsGuard(private val file: File, private val sys: DnsSystem) {
    /** True while this process owns the backup (a session it started is on). */
    @Volatile var active = false
        private set

    /** [nrpt] false = the "." rule could not be added (even on a second try); [boot] false = no boot-time restore task. */
    class Applied(val changed: List<AdapterDns>, val failed: List<AdapterDns>, val nrpt: Boolean, val boot: Boolean = true) {
        /** Plain-Persian warnings for the DNS tab and the report; empty when all went well. */
        fun warnings(): List<String> = listOfNotNull(
            if (failed.isNotEmpty()) "DNS این کارت‌ها عوض نشد: " + failed.joinToString("، ") { it.alias } else null,
            if (!nrpt) "قانون DNS ویندوز (NRPT) اضافه نشد؛ بعضی برنامه‌ها شاید از DNS دیگری بپرسند" else null,
            if (!boot) "کار بازگرداندن DNS هنگام روشن شدن ویندوز ساخته نشد؛ اگر ویندوز ناگهان خاموش شود، DNS را با باز کردن دوباره‌ی X1 برگردانید" else null,
        )
    }

    /** 0.1.6: set when a backup file could not be read and was kept aside (as *.bad) instead of used. */
    @Volatile var badBackup: String? = null
        private set

    /** Adapters to change: up, with a default route, and not a tunnel of ours. */
    fun targets(all: List<AdapterDns>): List<AdapterDns> {
        val real = all.filter { it.up && !ours(it) }
        return real.filter { it.gateway }.ifEmpty { real }
    }

    private fun ours(a: AdapterDns): Boolean {
        val d = (a.desc + " " + a.alias).lowercase()
        return a.alias == "X1" || d.contains("wintun") || d.contains("wireguard")
    }

    fun hasBackup() = file.exists()

    /** Points DNS at [server] (an entry IP, or 127.0.0.1 for X1's own forwarder). Throws when no adapter could be changed. */
    @Synchronized
    fun apply(server: String): Applied {
        var base: DnsBackup? = null
        if (file.exists()) {
            if (active) base = read()
            else {
                // left from a run that did not finish: put that back first
                restore()
                // still there = it could not be restored; keep its originals, never snapshot our own entry
                if (file.exists()) base = read()
            }
        }
        val now = sys.adapters()
        val targets = targets(now)
        if (targets.isEmpty()) throw IllegalStateException("هیچ کارت شبکه‌ی فعالی پیدا نشد")
        val backup = if (base == null) DnsBackup(server, targets, nrpt = true, time = System.currentTimeMillis())
        else base.copy(server = server, adapters = base.adapters + targets.filter { t -> base.adapters.none { it.guid == t.guid } })
        write(backup)
        active = true
        val boot = sys.armBootRestore()
        val changed = mutableListOf<AdapterDns>()
        val failed = mutableListOf<AdapterDns>()
        for (a in targets) if (sys.setV4(a.index, listOf(server))) changed += a else failed += a
        sys.removeNrpt()
        // 0.1.6: one more try before giving up on the rule (then it is shown as a warning)
        val nrpt = sys.addNrpt(server) || sys.addNrpt(server)
        sys.flush()
        if (changed.isEmpty()) {
            restore()
            throw IllegalStateException("DNS هیچ کارت شبکه‌ای عوض نشد (دسترسی Administrator؟)")
        }
        return Applied(changed, failed, nrpt, boot)
    }

    /**
     * After a network change: an adapter that came up gets [server] too (its
     * own settings are added to the backup first), and one whose DNS was
     * reset by someone else is pointed back.
     */
    @Synchronized
    fun refresh(server: String): Int {
        if (!active) return 0
        val b = read() ?: return 0
        val now = targets(sys.adapters())
        val fresh = now.filter { t -> b.adapters.none { it.guid == t.guid } }
        if (fresh.isNotEmpty()) write(b.copy(adapters = b.adapters + fresh))
        var n = 0
        for (a in now) if (a.v4 != listOf(server) && sys.setV4(a.index, listOf(server))) n++
        if (n > 0) sys.flush()
        return n
    }

    /** Puts everything in the backup back. True when nothing is left to restore. */
    @Synchronized
    fun restore(): Boolean {
        val b = read()
        if (b == null) {
            // 0.1.6: unreadable (damaged): kept aside for the report, never deleted; it may hold the only copy of the old DNS
            if (file.exists()) {
                val bad = File(file.path + ".bad")
                try {
                    Files.move(file.toPath(), bad.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    badBackup = bad.path
                } catch (_: Exception) {
                    badBackup = file.path
                    return false
                }
            }
            active = false
            sys.disarmBootRestore()
            return true
        }
        val now = sys.adapters()
        var ok = sys.removeNrpt() || !b.nrpt
        for (a in b.adapters) {
            // match by GUID: the interface index can change after a reboot; a removed adapter needs nothing
            val cur = now.firstOrNull { it.guid.equals(a.guid, true) } ?: continue
            if (cur.v4 == a.v4) continue
            if (!sys.setV4(cur.index, a.v4)) ok = false
        }
        sys.flush()
        if (ok) {
            file.delete()
            sys.disarmBootRestore()
        }
        active = false
        return ok
    }

    fun read(): DnsBackup? = try { decode(file.readText()) } catch (_: Exception) { null }

    private fun write(b: DnsBackup) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.outputStream().use { o -> o.write(encode(b).toByteArray()); o.fd.sync() }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        fun encode(b: DnsBackup): String = JSONObject()
            .put("server", b.server).put("nrpt", b.nrpt).put("time", b.time)
            .put("adapters", JSONArray(b.adapters.map { a ->
                JSONObject().put("index", a.index).put("alias", a.alias).put("guid", a.guid).put("desc", a.desc)
                    .put("v4", a.v4?.let { JSONArray(it) } ?: JSONObject.NULL)
                    .put("v6", a.v6?.let { JSONArray(it) } ?: JSONObject.NULL)
            })).toString(2)

        fun decode(s: String): DnsBackup {
            val j = JSONObject(s)
            val arr = j.getJSONArray("adapters")
            fun list(o: JSONObject, k: String): List<String>? =
                if (!o.has(k) || o.isNull(k)) null else o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) } }
            return DnsBackup(
                j.getString("server"),
                (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
                    AdapterDns(o.getInt("index"), o.optString("alias"), o.getString("guid"), o.optString("desc"), v4 = list(o, "v4"), v6 = list(o, "v6"))
                },
                j.optBoolean("nrpt", true), j.optLong("time"),
            )
        }

        /** A registry NameServer value ("1.1.1.1,8.8.8.8" or space separated); empty = automatic. */
        fun servers(v: String?): List<String>? =
            v?.split(',', ' ', ';')?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
    }
}
