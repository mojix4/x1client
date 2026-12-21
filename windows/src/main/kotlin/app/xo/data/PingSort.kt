package app.xo.data

/**
 * Sort-by-ping order for one ribbon on one tab. Pure Kotlin, so it is unit-tested.
 */
object PingSort {
    /** Pinger.FAIL: the config gave no answer. */
    private const val FAIL = -1

    /**
     * [ms] gives a config's finished ping on this tab, [FAIL] for no answer, or
     * null when it was never measured here. Measured configs first (best ping
     * first), never-measured ones next in subscription order, no answer last.
     * The sort is stable.
     */
    fun order(configs: List<Cfg>, ms: (Cfg) -> Int?): List<Cfg> =
        configs.sortedWith(
            compareBy(
                { c: Cfg -> ms(c).let { when { it == null -> 1; it == FAIL -> 2; it < 0 -> 1; else -> 0 } } },
                { c: Cfg -> ms(c)?.takeIf { it >= 0 } ?: Int.MAX_VALUE },
            )
        )

    /**
     * The order shown while a test runs: the last order shown ([shown], config
     * ids), so nothing moves under the user's finger. Configs that are gone are
     * dropped; configs that are new (a sub update) go at the end in
     * subscription order. Null [shown]: the subscription order.
     */
    fun keep(configs: List<Cfg>, shown: List<String>?): List<Cfg> {
        if (shown == null) return configs
        val byId = configs.associateBy { it.id }
        val kept = shown.mapNotNull { byId[it] }
        val keptIds = kept.mapTo(HashSet()) { it.id }
        return kept + configs.filter { it.id !in keptIds }
    }
}
