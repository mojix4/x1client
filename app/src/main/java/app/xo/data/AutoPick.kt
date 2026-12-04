package app.xo.data

/**
 * Connect with nothing selected (DNS and VPN tabs): the config with the lowest
 * ping measured on that tab, else the first one. Never asks the user to choose.
 */
object AutoPick {
    /** [tab]: 0 DNS, 1 VPN; [ping]/[pingTab] read the ping table by config id. */
    fun pick(all: List<Cfg>, tab: Int, ping: (String) -> Int?, pingTab: (String) -> Int?): Cfg? =
        all.filter { pingTab(it.id) == tab && (ping(it.id) ?: -1) >= 0 }.minByOrNull { ping(it.id)!! }
            ?: all.firstOrNull()
}
