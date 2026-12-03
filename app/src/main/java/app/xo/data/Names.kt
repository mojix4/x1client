package app.xo.data

/**
 * Names for ribbons and tunnels the user leaves unnamed: plain two-digit
 * numbers, "01", "02", … (the lowest one not taken yet).
 */
object Names {
    /** The random names 0.4.0 and older gave unnamed ribbons; kept only to rename them on upgrade. */
    private val LEGACY = setOf(
        "شاهین شب", "تیغ سایه", "گرگ تنها", "ببر سیاه", "طوفان خاموش", "آذرخش", "سیمرغ", "ققنوس",
        "پلنگ پارسی", "شیر زاگرس", "آرش کمانگیر", "گرز رستم", "خنجر شب", "اژدهای خفته", "شمشیر زرین",
        "نیزه‌ی طلایی", "سپر آهنین", "تندر", "بهمن", "آتشفشان", "مه‌شکن", "عقاب دماوند", "افعی",
        "کلاغ سیاه", "باد شمال", "شبح سرخ", "سایه‌ی تیز", "سوار تنها", "قلعه‌ی الموت", "تیر شهاب",
    )
    private val LEGACY_NUMBERED = Regex("""^(.+) ([2-9]|[1-9][0-9])$""")

    /** The next free number name. */
    fun pick(taken: Collection<String>): String {
        val t = taken.map { it.trim() }.toSet()
        var n = 1
        while (n.toString().padStart(2, '0') in t) n++
        return n.toString().padStart(2, '0')
    }

    /** True for a name an older version made up (exact, or with the " 2".." 99" suffix it used when all were taken). */
    fun isLegacy(name: String): Boolean {
        val s = name.trim()
        if (s in LEGACY) return true
        val m = LEGACY_NUMBERED.matchEntire(s) ?: return false
        return m.groupValues[1] in LEGACY
    }

    /**
     * Renames ribbons and tunnels that still carry an old made-up name to
     * the number scheme. A tunnel named "<old ribbon name> · x" follows its
     * ribbon's new name. Names the user typed are never touched. Returns the
     * same state object when nothing changed.
     */
    fun migrate(s: State): State {
        if (s.ribbons.none { isLegacy(it.name) } && s.tunnels.none { legacyTunnel(it.name) }) return s
        val taken = (s.ribbons.map { it.name } + s.tunnels.map { it.name }).filterNot { isLegacy(it) }.toMutableList()
        val renamed = HashMap<String, String>() // old ribbon name -> new
        val ribbons = s.ribbons.map { r ->
            if (!isLegacy(r.name)) r else {
                val n = pick(taken); taken += n; renamed[r.name.trim()] = n; r.copy(name = n)
            }
        }
        val tunnels = s.tunnels.map { t ->
            val name = t.name.trim()
            when {
                isLegacy(name) -> { val n = pick(taken); taken += n; t.copy(name = n) }
                name.contains(" · ") && isLegacy(name.substringBefore(" · ")) -> {
                    val old = name.substringBefore(" · ")
                    val owner = s.ribbons.firstOrNull { it.id == t.ribbon }
                    val newPrefix = renamed[old]
                        ?: owner?.let { o -> ribbons.firstOrNull { it.id == o.id }?.name }?.takeIf { owner.name.trim() == old }
                        ?: run { val n = pick(taken); taken += n; n }
                    t.copy(name = newPrefix + " · " + name.substringAfter(" · "))
                }
                else -> t
            }
        }
        return s.copy(ribbons = ribbons, tunnels = tunnels)
    }

    private fun legacyTunnel(name: String) = isLegacy(name) || (name.contains(" · ") && isLegacy(name.substringBefore(" · ")))
}
