package app.xo.dns

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Android's "Private DNS" in hostname mode sends every lookup over TLS to that
 * host and skips the VPN's DNS. With WRITE_SECURE_SETTINGS (granted once by
 * adb) X1 turns it off while DNS is on and puts it back afterwards.
 */
object PrivateDns {
    private const val MODE = "private_dns_mode"
    private const val SPEC = "private_dns_specifier"

    fun mode(ctx: Context): String = Settings.Global.getString(ctx.contentResolver, MODE) ?: "opportunistic"
    fun host(ctx: Context): String = Settings.Global.getString(ctx.contentResolver, SPEC) ?: ""
    fun blocks(ctx: Context) = mode(ctx) == "hostname"
    fun canWrite(ctx: Context) = ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    const val ADB = "adb shell pm grant app.xo.client android.permission.WRITE_SECURE_SETTINGS"

    /** Turns hostname mode off, remembering it. True when nothing blocks DNS any more. */
    fun takeOver(ctx: Context): Boolean {
        if (!blocks(ctx)) return true
        if (!canWrite(ctx)) return false
        val p = Saved.prefs(ctx)
        if (!p.contains("pdns_mode")) p.edit().putString("pdns_mode", mode(ctx)).putString("pdns_host", host(ctx)).apply()
        return try {
            Settings.Global.putString(ctx.contentResolver, MODE, "off"); true
        } catch (_: Exception) {
            false
        }
    }

    /** Puts back what takeOver changed (also after a crash, on the next start). */
    fun restore(ctx: Context) {
        val p = Saved.prefs(ctx)
        val m = p.getString("pdns_mode", null) ?: return
        try {
            if (canWrite(ctx)) {
                Settings.Global.putString(ctx.contentResolver, SPEC, p.getString("pdns_host", "") ?: "")
                Settings.Global.putString(ctx.contentResolver, MODE, m)
            }
        } catch (_: Exception) {
        }
        p.edit().remove("pdns_mode").remove("pdns_host").apply()
    }
}

object Saved {
    fun prefs(ctx: Context) = ctx.getSharedPreferences("xo", Context.MODE_PRIVATE)
}
