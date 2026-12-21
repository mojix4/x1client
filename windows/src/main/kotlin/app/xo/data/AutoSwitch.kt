package app.xo.data

/**
 * 0.4.8 (Windows 0.2.0): which config the timed auto-ping moves the VPN to. Pure Kotlin, so it is unit-tested.
 */
object AutoSwitch {
    /** One config of the connected ribbon: its VPN-tab ping (ms, or < 0 for no answer) and its exit IP if known. */
    data class Cand(val id: String, val ms: Int, val exitIp: String?)

    /**
     * Configs worth trying instead of [current], best ping first. [anyIp] off:
     * only configs that come out on the same IP as [current] ([curIp]); one
     * whose exit IP is not known yet is still a candidate (it is checked right
     * after the switch, and the VPN goes back if it differs). With [curIp]
     * unknown nothing can be checked, so nothing is tried.
     */
    fun candidates(all: List<Cand>, current: String, curIp: String?, anyIp: Boolean): List<Cand> =
        all.filter { c ->
            c.id != current && c.ms >= 0 &&
                (anyIp || (curIp != null && (c.exitIp == null || c.exitIp == curIp)))
        }.sortedBy { it.ms }

    /**
     * Worth leaving the current config (ping [curMs]) for one with [bestMs]:
     * the current one gave no answer, or the other is clearly faster (at least
     * 30 ms and 20 %), so two configs with about the same ping do not swap back
     * and forth every round.
     */
    fun better(curMs: Int?, bestMs: Int): Boolean {
        if (bestMs < 0) return false
        if (curMs == null || curMs < 0) return true
        return curMs - bestMs >= 30 && bestMs * 5 <= curMs * 4
    }
}
