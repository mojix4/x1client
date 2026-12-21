package app.xo.xray

import org.json.JSONObject

/** What the VPN tab's Xray service is doing. Lives in the ":vpn" process; the UI gets copies of it (0.4.5). */
data class XrayStatus(
    val on: Boolean = false,
    val starting: Boolean = false,
    val cfgId: String = "",
    val cfgName: String = "",
    val server: String = "",
    val socksPort: Int = 0,
    val iranDirect: Boolean = true,
    val note: String = "",
    /** 0.4.9: Android's "Block connections without VPN" is on for X1 (known only while a session is up). */
    val lockdown: Boolean = false,
) {
    val active: Boolean get() = on || starting

    /** The form that crosses processes (broadcast extra, Messenger reply, status file). */
    fun toJson(): String = JSONObject()
        .put("on", on).put("starting", starting).put("cfgId", cfgId).put("cfgName", cfgName)
        .put("server", server).put("socksPort", socksPort).put("iranDirect", iranDirect).put("note", note)
        .put("lockdown", lockdown)
        .toString()

    companion object {
        /** Never throws: anything unreadable is "off". */
        fun fromJson(s: String?): XrayStatus = try {
            val j = JSONObject(s ?: "")
            XrayStatus(
                j.optBoolean("on"), j.optBoolean("starting"), j.optString("cfgId"), j.optString("cfgName"),
                j.optString("server"), j.optInt("socksPort"), j.optBoolean("iranDirect", true), j.optString("note"),
                j.optBoolean("lockdown"),
            )
        } catch (_: Exception) {
            XrayStatus()
        }

        /**
         * The UI's view after the ":vpn" process went away without saying so
         * (a native crash in the Go core, or the system killing it): a session
         * that was up or starting is shown off with a short note; anything else stays as it was.
         */
        fun afterProcessDeath(cur: XrayStatus): XrayStatus =
            if (cur.active) XrayStatus(iranDirect = cur.iranDirect, note = PROCESS_DIED, lockdown = cur.lockdown) else cur

        const val PROCESS_DIED = "VPN ناگهان قطع شد (موتور Xray بسته شد). دوباره وصل شوید."
    }
}
