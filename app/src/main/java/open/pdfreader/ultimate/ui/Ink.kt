package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeData
import kotlin.math.hypot

/** V16: Pixelradierer für Freihandstriche (Xodo „Tintenradiermodus: Pixel“). */
object Ink {
    /** Entfernt Punkte im Kreis (x, y, r); Striche werden an der Lücke geteilt. null = nichts getroffen. */
    fun erase(sh: Shape, x: Float, y: Float, r: Float): Shape? {
        val pr = ShapeData.pressure(sh)
        val outPts = ArrayList<FloatArray>(); val outPr = ArrayList<FloatArray>()
        var hit = false
        for ((si, st) in sh.pts.withIndex()) {
            val n = st.size / 2
            val keep = BooleanArray(n) { i -> hypot(st[2 * i] - x, st[2 * i + 1] - y) > r }
            // Abschnitte, die den Kreis durchqueren, ebenfalls trennen
            for (i in 0 until n - 1) if (keep[i] && keep[i + 1] && segDist(st[2 * i], st[2 * i + 1], st[2 * i + 2], st[2 * i + 3], x, y) <= r) { keep[i + 1] = false }
            if (keep.all { it }) { outPts.add(st); outPr.add(pr?.getOrNull(si) ?: FloatArray(n) { 0.5f }); continue }
            hit = true
            var i = 0
            while (i < n) {
                if (!keep[i]) { i++; continue }
                var j = i
                while (j < n && keep[j]) j++
                if (j - i >= 2 || (j - i == 1 && n == 1)) {
                    outPts.add(st.copyOfRange(2 * i, 2 * j))
                    outPr.add((pr?.getOrNull(si) ?: FloatArray(n) { 0.5f }).let { p -> if (p.size >= j) p.copyOfRange(i, j) else FloatArray(j - i) { 0.5f } })
                }
                i = j
            }
        }
        if (!hit) return null
        return sh.copy(pts = outPts, data = if (pr != null) ShapeData.withPressure(sh.data, outPr) else sh.data)
    }

    private fun segDist(ax: Float, ay: Float, bx: Float, by: Float, px: Float, py: Float): Float {
        val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
        if (l2 < 1e-6f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }
}
