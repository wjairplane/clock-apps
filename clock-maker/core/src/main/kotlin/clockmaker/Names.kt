package clockmaker

/**
 * Maps every identifier that must be unique per device (package, provider authorities,
 * permissions this app defines) to its new value.
 */
class Names(val oldPackage: String, val newPackage: String, authorities: Collection<String>, definedPermissions: Collection<String>) {
    private val map = HashMap<String, String>()

    init {
        for (a in authorities) for (x in a.split(';')) if (x.isNotEmpty()) map[x] = rename(x)
        for (p in definedPermissions) map[p] = rename(p)
        map[oldPackage] = newPackage
    }

    private fun rename(x: String) = if (x.startsWith(oldPackage)) newPackage + x.substring(oldPackage.length) else "$newPackage.$x"

    private val contentRegex: Regex by lazy {
        Regex("content://(" + map.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) } + ")(?![A-Za-z0-9_])")
    }

    val size get() = map.size
    val renamed: Map<String, String> get() = map

    /** New value for [s], or null if it is not one of our identifiers. */
    fun map(s: String): String? {
        if (s.isEmpty()) return null
        map[s]?.let { return it }
        if (s.contains(';')) {
            val parts = s.split(';')
            if (parts.any { map.containsKey(it) }) return parts.joinToString(";") { map[it] ?: it }
        }
        if (s.contains("content://")) {
            val r = contentRegex.replace(s) { "content://" + map[it.groupValues[1]] }
            if (r != s) return r
        }
        if (s.startsWith("$oldPackage:") && s.length > oldPackage.length + 1 && s.substring(oldPackage.length + 1).all { it.isLetterOrDigit() || it == '_' })
            return newPackage + s.substring(oldPackage.length)
        return null
    }
}
