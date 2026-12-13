package peak.chao.newapi.data

import org.json.JSONObject

// Status and user settings can be nested objects or serialized JSON on older deployments.
internal fun JSONObject.config(key: String): JSONObject? = when (val raw = opt(key)) {
    is JSONObject -> raw
    is String -> runCatching { JSONObject(raw) }.getOrNull()
    else -> null
}

internal fun flag(raw: Any?, default: Boolean) = when (raw?.toString()?.trim()?.lowercase()) {
    "true", "1" -> true
    "false", "0" -> false
    else -> default
}

class Navigation(data: JSONObject) {
    private val header = data.config("HeaderNavModules")
    private val sidebar = data.config("SidebarModulesAdmin")

    // These screens are only reachable inside the signed-in console. showAll is applied by /monitor/stats.
    fun visible(key: String, user: Account): Boolean {
        val entry = header?.opt(key)
        if (entry !is JSONObject) return flag(entry, true)
        return flag(entry.opt("enabled"), true) && (!flag(entry.opt("adminOnly"), false) || user.root)
    }

    fun menu(user: Account, section: String, module: String): Boolean = listOf(sidebar, user.sidebar).all {
        val group = it?.opt(section)
        if (group is JSONObject) flag(group.opt("enabled"), true) && flag(group.opt(module), true) else flag(group, true)
    }
}
