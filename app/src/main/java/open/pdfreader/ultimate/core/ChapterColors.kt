package open.pdfreader.ultimate.core

/**
 * V23: Farben der Kapitel – im Seitenraster färben sie die Seitenzahlen, in der Gliederung steht dieselbe Farbe als
 * Quadrat vor dem Punkt. Benachbarte Kapitel haben verschiedene Farben.
 *
 * V32 (Punkt 6): alle Ebenen. Ein Gliederungspunkt der obersten Ebene erhält eine Grundfarbe aus der Palette in
 * dunkler Variante; seine Unterpunkte dieselbe Grundfarbe in helleren Varianten – mit jedem weiteren Unterpunkt heller
 * als beim vorherigen, Unter-Unterpunkte nochmals heller als ihr Oberpunkt. Jede Seite gehört zum Gliederungspunkt
 * (gleich welcher Ebene), der zuletzt auf oder vor ihr beginnt. Berechnet wird immer aus der aktuellen Gliederung.
 */
object ChapterColors {
    /** Kräftige, gut unterscheidbare Grundfarben (kein Cyan – das markiert die aktuelle Seite). */
    val PALETTE = intArrayOf(
        0xFFE53935.toInt(), 0xFF1E88E5.toInt(), 0xFF43A047.toInt(), 0xFFFB8C00.toInt(), 0xFF8E24AA.toInt(),
        0xFF00897B.toInt(), 0xFFD81B60.toInt(), 0xFF6D4C41.toInt(), 0xFF3949AB.toInt(), 0xFF7CB342.toInt(),
    )
    /** Abdunkeln der obersten Ebene (Anteil Schwarz). */
    const val DARK = 0.30f
    /** Aufhellen: erster Unterpunkt (Anteil Weiß über dem Oberpunkt) und Obergrenze. */
    const val FIRST_LIGHT = 0.14f
    const val MAX_LIGHT = 0.80f

    fun mix(c: Int, with: Int, t: Float): Int {
        fun ch(sh: Int) = (((c shr sh) and 0xFF) * (1 - t) + ((with shr sh) and 0xFF) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
    fun dark(base: Int) = mix(base, 0xFF000000.toInt(), DARK)
    fun light(base: Int, t: Float) = mix(base, 0xFFFFFFFF.toInt(), t)

    /** Helle Farbe? (dann dunkle Schrift darauf) */
    fun isLight(c: Int): Boolean {
        val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
        return 0.299 * r + 0.587 * g + 0.114 * b > 165
    }

    private fun topLevel(outline: List<OutlineEntry>) = outline.minOfOrNull { it.level } ?: 0

    /** Farbe je Gliederungspunkt (Index in der Gliederung). */
    fun entryColors(outline: List<OutlineEntry>): IntArray {
        val out = IntArray(outline.size)
        if (outline.isEmpty()) return out
        val top = topLevel(outline)
        // Baum aus den Ebenen
        val parent = IntArray(outline.size) { -1 }
        val stack = ArrayList<Int>()
        for (i in outline.indices) {
            val lv = maxOf(outline[i].level, top)
            while (stack.isNotEmpty() && outline[stack.last()].level >= lv) stack.removeAt(stack.size - 1)
            parent[i] = stack.lastOrNull() ?: -1
            stack.add(i)
        }
        val children = HashMap<Int, MutableList<Int>>()
        for (i in outline.indices) children.getOrPut(parent[i]) { ArrayList() }.add(i)
        val base = IntArray(outline.size)
        val lightness = FloatArray(outline.size)
        var k = 0
        for (i in children[-1].orEmpty()) {
            base[i] = PALETTE[k++ % PALETTE.size]; lightness[i] = 0f
            out[i] = dark(base[i])
        }
        // Unterpunkte: in Reihenfolge immer heller (zwischen Oberpunkt + FIRST_LIGHT und MAX_LIGHT)
        val queue = ArrayDeque(children[-1].orEmpty())
        while (queue.isNotEmpty()) {
            val p = queue.removeFirst()
            val kids = children[p] ?: continue
            val lo = (lightness[p] + FIRST_LIGHT).coerceAtMost(MAX_LIGHT)
            val hi = (lightness[p] + 0.62f).coerceAtMost(MAX_LIGHT)
            for ((j, c) in kids.withIndex()) {
                base[c] = base[p]
                lightness[c] = if (kids.size == 1) lo else lo + (hi - lo) * j / (kids.size - 1)
                out[c] = light(base[c], lightness[c])
                queue.addLast(c)
            }
        }
        return out
    }

    /** Farbe je Seite (0 = vor dem ersten Gliederungspunkt bzw. keine Gliederung). */
    fun pageColors(outline: List<OutlineEntry>, pageCount: Int): IntArray {
        val out = IntArray(pageCount)
        if (outline.isEmpty() || pageCount <= 0) return out
        val colors = entryColors(outline)
        val starts = outline.indices.filter { outline[it].page in 0 until pageCount }
            .sortedWith(compareBy<Int> { outline[it].page }.thenBy { it })
        if (starts.isEmpty()) return out
        var j = 0; var cur = 0
        for (p in 0 until pageCount) {
            while (j < starts.size && outline[starts[j]].page <= p) { cur = colors[starts[j]]; j++ }
            out[p] = cur
        }
        return out
    }
}
