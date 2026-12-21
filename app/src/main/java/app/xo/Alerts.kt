package app.xo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 0.4.9 (issue #1, finding 1): when the VPN drops on its own, a loud
 * notification says so, so nobody keeps browsing on their real address
 * thinking the VPN is still on.
 */
object Alerts {
    private const val CH = "xo-alert"
    private const val ID = 21

    fun vpnDropped(ctx: Context, lockdown: Boolean) = try {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, "هشدار قطع VPN", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CH) else @Suppress("DEPRECATION") Notification.Builder(ctx)
        val text = if (lockdown) "اینترنت تا وصل شدن دوباره بسته است (Block connections without VPN روشن است)."
            else "ترافیک الان بدون VPN و با آی‌پی واقعی شما می‌رود. دوباره وصل شوید."
        nm.notify(ID, b.setSmallIcon(R.drawable.ic_stat).setContentTitle("VPN قطع شد").setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true).build())
    } catch (_: Throwable) {}

    /** Clears the alert once a session is up again. */
    fun clear(ctx: Context) = try { ctx.getSystemService(NotificationManager::class.java).cancel(ID) } catch (_: Throwable) {}
}
