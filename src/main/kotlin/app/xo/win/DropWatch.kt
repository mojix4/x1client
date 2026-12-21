package app.xo.win

/**
 * 0.2.0 (Android 0.4.9, issue #1 finding 1): tells a VPN that dropped on its
 * own (Xray died, a reconnect failed) from one the user turned off, so the
 * tray can warn loudly. Pure Kotlin, so it is unit-tested.
 */
object DropWatch {
    /**
     * [wasUp]: a session was up and has not ended since. Returns the new
     * wasUp and whether to warn now. A reconnect in between ([XrayStatus.starting])
     * keeps it; the user's own stop leaves no note, so it never warns.
     */
    fun next(wasUp: Boolean, s: XrayStatus): Pair<Boolean, Boolean> = when {
        s.on -> true to false
        s.starting -> wasUp to false
        else -> false to (wasUp && s.note.isNotEmpty())
    }

    fun text(s: XrayStatus): String =
        if (s.blocked) "کیل‌سوییچ اینترنت را تا وصل شدن دوباره بسته نگه داشته است."
        else "ترافیک الان بدون VPN و با آی‌پی واقعی شما می‌رود. دوباره وصل شوید."
}
