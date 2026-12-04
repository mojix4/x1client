package app.xo.xray

import android.content.Context
import android.content.Intent
import java.io.File

/**
 * 0.4.5: what the ":vpn" process (XrayVpnService, XrayCtl) and the UI process
 * share. Only files and broadcasts: no in-process singleton is seen by both.
 */
object XrayIpc {
    /** Broadcast (own package only) with the new status as JSON in [EXTRA]. */
    const val ACTION_STATUS = "app.xo.xray.STATUS"
    /** Broadcast: [PENDING_FILE] has newly learned sites for the UI to take in. */
    const val ACTION_LEARNED = "app.xo.xray.LEARNED"
    const val EXTRA = "s"

    /** The ":vpn" process's own preferences (last session, for a restart by the system). */
    const val PREFS = "xray_vpn"
    /** The last status the ":vpn" process published (filesDir). */
    const val STATUS_FILE = "xray-status.json"
    /** Learned Iranian sites of the running session, not yet in xo.json (filesDir). */
    const val PENDING_FILE = "xray-learned.json"
    /** stderr of the ":vpn" process (filesDir): Go writes its panic / fatal error text here. */
    const val STDERR_FILE = "vpn-stderr.txt"
    const val STDERR_PREV = "vpn-stderr.prev.txt"

    /** In the ":vpn" process: remember [s] in the status file and tell the UI. */
    fun publish(ctx: Context, s: XrayStatus) {
        val json = s.toJson()
        try { writeAtomic(File(ctx.filesDir, STATUS_FILE), json) } catch (_: Throwable) {}
        try { ctx.sendBroadcast(Intent(ACTION_STATUS).setPackage(ctx.packageName).putExtra(EXTRA, json)) } catch (_: Throwable) {}
    }

    fun readStatusFile(ctx: Context): XrayStatus? = try {
        File(ctx.filesDir, STATUS_FILE).takeIf { it.exists() }?.readText()?.let { XrayStatus.fromJson(it) }
    } catch (_: Throwable) { null }

    fun writeStatusFile(ctx: Context, s: XrayStatus) {
        try { writeAtomic(File(ctx.filesDir, STATUS_FILE), s.toJson()) } catch (_: Throwable) {}
    }

    /** In the ":vpn" process: the session's whole learned list, then a nudge to the UI. */
    fun writePending(ctx: Context, list: List<LearnedSite>) {
        try { writeAtomic(File(ctx.filesDir, PENDING_FILE), LearnedIr.toJson(list)) } catch (_: Throwable) { return }
        try { ctx.sendBroadcast(Intent(ACTION_LEARNED).setPackage(ctx.packageName)) } catch (_: Throwable) {}
    }

    /** The pending list without taking it (the ":vpn" process, at connect), or null. */
    fun readPending(ctx: Context): List<LearnedSite>? = try {
        File(ctx.filesDir, PENDING_FILE).takeIf { it.exists() }?.readText()?.let { LearnedIr.fromJson(it) }
    } catch (_: Throwable) { null }

    /**
     * In the UI: takes the pending list (renamed away first, so a newer one the
     * ":vpn" process writes meanwhile is not lost: it is a whole list and is taken next time).
     */
    fun takePending(ctx: Context): List<LearnedSite>? {
        val f = File(ctx.filesDir, PENDING_FILE)
        if (!f.exists()) return null
        val claimed = File(ctx.filesDir, "$PENDING_FILE.taken")
        return try {
            if (!f.renameTo(claimed)) return null
            LearnedIr.fromJson(claimed.readText())
        } catch (_: Throwable) {
            null
        } finally {
            claimed.delete()
        }
    }

    fun dropPending(ctx: Context) { try { File(ctx.filesDir, PENDING_FILE).delete() } catch (_: Throwable) {} }

    private fun writeAtomic(f: File, text: String) {
        val tmp = File(f.path + ".tmp" + android.os.Process.myPid())
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { tmp.delete(); f.writeText(text) }
    }
}
