package clockmaker

object Versions {
    /** "1.10.2" -> [1, 10, 2]; a leading "v" and any "-suffix" are ignored. */
    fun parse(v: String): List<Int> =
        v.trim().trimStart('v', 'V').substringBefore('-').substringBefore('+').split('.').map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }

    fun compare(a: String, b: String): Int {
        val x = parse(a); val y = parse(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    fun isNewer(candidate: String, current: String) = compare(candidate, current) > 0
}
