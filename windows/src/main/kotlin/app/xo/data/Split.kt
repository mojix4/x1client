package app.xo.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 0.5.7: split tunnel by app. [Mode.ONLY]: only [apps] go into the tunnel;
 * [Mode.EXCEPT]: every app but [apps]. Android: package names (VpnService
 * allowed/disallowed apps, WireGuard Included/ExcludedApplications).
 * Windows: process names (chrome.exe) or full paths, matched by Xray's
 * routing (`process`); WireGuard on Windows cannot split by app.
 * Pure Kotlin, so it is unit-tested.
 */
data class Split(val mode: Mode = Mode.OFF, val apps: List<String> = emptyList()) {
    enum class Mode { OFF, ONLY, EXCEPT }

    /** Changes anything: a mode and at least one app. */
    val active: Boolean get() = mode != Mode.OFF && apps.isNotEmpty()

    fun toJson(): JSONObject = JSONObject().put("mode", mode.name.lowercase()).put("apps", JSONArray(apps))

    companion object {
        fun fromJson(j: JSONObject?): Split {
            if (j == null) return Split()
            val m = Mode.values().firstOrNull { it.name.equals(j.optString("mode"), true) } ?: Mode.OFF
            val a = j.optJSONArray("apps") ?: JSONArray()
            return Split(m, (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() }.distinct())
        }

        /**
         * A WireGuard .conf with the split as IncludedApplications /
         * ExcludedApplications in [Interface] (the file's own lists are
         * replaced). On ONLY, [self] (X1) is included too, so its live ping
         * still measures WireGuard itself. Unchanged when the split is off.
         */
        fun wgConf(conf: String, s: Split, self: String): String {
            if (!s.active) return conf
            val apps = if (s.mode == Mode.ONLY) (s.apps + self).distinct() else s.apps.filter { it != self }
            if (apps.isEmpty()) return conf
            val line = (if (s.mode == Mode.ONLY) "IncludedApplications = " else "ExcludedApplications = ") + apps.joinToString(", ")
            val out = ArrayList<String>()
            var section = ""
            var placed = false
            for (l in conf.lines()) {
                val t = l.substringBefore('#').trim()
                if (t.startsWith("[")) {
                    if (section == "[interface]" && !placed) { insertBeforeBlank(out, line); placed = true }
                    section = t.lowercase()
                    out.add(l); continue
                }
                val key = t.substringBefore('=').trim().lowercase()
                if (section == "[interface]" && (key == "includedapplications" || key == "excludedapplications")) continue
                out.add(l)
            }
            if (section == "[interface]" && !placed) { insertBeforeBlank(out, line); placed = true }
            return if (placed) out.joinToString("\n") else conf
        }

        private fun insertBeforeBlank(out: MutableList<String>, line: String) {
            var i = out.size
            while (i > 0 && out[i - 1].isBlank()) i--
            out.add(i, line)
        }

        /** Windows: a process as Xray's `process` matcher wants it (forward slashes; a bare name stays a name). */
        fun winProcess(p: String): String = p.trim().trim('"').replace('\\', '/')
    }
}
