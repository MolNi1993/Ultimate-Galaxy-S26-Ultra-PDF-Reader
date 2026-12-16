package open.pdfreader.ultimate.ui

/** V49 (Punkt 10): Beschriftung der Tableiste – Dateiname ohne Endung, bei Platzmangel gekürzt (mindestens 6 Zeichen). */
object TabLabels {
    const val MIN = 6

    /** Dateiname ohne Endung (.pdf, .djvu …). */
    fun stem(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && name.length - dot in 2..6) name.substring(0, dot) else name
    }

    fun cut(name: String, n: Int): String = if (name.length <= n) name else name.substring(0, name.offsetByCodePoints(0, n.coerceAtMost(name.codePointCount(0, name.length))))

    /**
     * Größte Länge (Zeichen), bei der alle Namen nebeneinander in [width] passen; [pad] = Rand je Tab.
     * Höchstens die volle Länge, mindestens [MIN].
     */
    fun fit(names: List<String>, width: Int, pad: Int, measure: (String) -> Float): Int {
        val longest = names.maxOfOrNull { it.length } ?: return MIN
        if (width <= 0) return longest
        var n = longest
        while (n > MIN && names.sumOf { (measure(cut(it, n)) + pad).toDouble() } > width) n--
        return n.coerceAtLeast(MIN)
    }
}
