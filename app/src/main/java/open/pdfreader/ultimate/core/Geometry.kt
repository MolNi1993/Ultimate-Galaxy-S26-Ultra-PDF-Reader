package open.pdfreader.ultimate.core

import kotlin.math.max
import kotlin.math.min

/** Umrechnung zwischen Lesemodus-Bereichen und PDF-Koordinaten (QuadPoints). */
object Geometry {
    /** V17: Punkt im Polygon (gerade-ungerade-Regel), v = [x0,y0,x1,y1,…]. */
    fun inPolygon(v: FloatArray, x: Float, y: Float): Boolean {
        var inside = false
        val n = v.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val xi = v[2 * i]; val yi = v[2 * i + 1]; val xj = v[2 * j]; val yj = v[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }


    /** Mittelpunkt eines Zeichens im PDF-Benutzerraum. */
    fun center(rd: ReflowDoc, i: Int): Pair<Float, Float> {
        val g = rd.geoms[rd.charGeom[i]]
        val w = rd.charW[i] / 2f
        val h = (g.asc + g.desc) / 2f
        return Pair(rd.charX[i] + g.dx * w + g.ux * h, rd.charY[i] + g.dy * w + g.uy * h)
    }

    /**
     * QuadPoints je Seite für den Textbereich [start, end): je zusammenhängendem Zeilenstück ein Viereck
     * in der von Acrobat/Xodo verwendeten Reihenfolge (oben links, oben rechts, unten links, unten rechts).
     */
    fun quads(rd: ReflowDoc, start: Int, end: Int): LinkedHashMap<Int, MutableList<FloatArray>> {
        val out = LinkedHashMap<Int, MutableList<FloatArray>>()
        var i = start.coerceAtLeast(0)
        val e = end.coerceAtMost(rd.length)
        while (i < e) {
            if (rd.charPage[i] < 0 || rd.text[i].isWhitespace()) { i++; continue }
            val page = rd.charPage[i]
            val line = rd.charLine[i]
            val f = i
            val g = rd.geoms[rd.charGeom[f]]
            val fx = rd.charX[f]; val fy = rd.charY[f]
            var tMin = Float.MAX_VALUE; var tMax = -Float.MAX_VALUE
            var asc = g.asc; var desc = g.desc
            var j = i
            var lastReal = i
            while (j < e) {
                if (rd.charPage[j] >= 0) {
                    if (rd.charPage[j] != page || rd.charLine[j] != line) break
                    if (!rd.text[j].isWhitespace()) {
                        val t0 = (rd.charX[j] - fx) * g.dx + (rd.charY[j] - fy) * g.dy
                        tMin = min(tMin, t0); tMax = max(tMax, t0 + rd.charW[j])
                        val gj = rd.geoms[rd.charGeom[j]]
                        asc = max(asc, gj.asc); desc = min(desc, gj.desc)
                        lastReal = j
                    }
                } else if (rd.text[j] == '\n') break
                j++
            }
            if (tMin <= tMax) {
                fun px(t: Float, h: Float) = fx + g.dx * t + g.ux * h
                fun py(t: Float, h: Float) = fy + g.dy * t + g.uy * h
                out.getOrPut(page) { ArrayList() }.add(
                    floatArrayOf(
                        px(tMin, asc), py(tMin, asc), px(tMax, asc), py(tMax, asc),
                        px(tMin, desc), py(tMin, desc), px(tMax, desc), py(tMax, desc),
                    )
                )
            }
            i = max(j, lastReal + 1)
        }
        return out
    }

    /** Liegt (px, py) im Viereck q (8 Werte, Reihenfolge wie [quads]), mit Toleranz in pt? */
    fun inQuad(px: Float, py: Float, q: FloatArray, tol: Float = 1f): Boolean {
        // Ecken: UL(0,1) UR(2,3) LL(4,5) LR(6,7); Achsen ab LL
        val ox = q[4]; val oy = q[5]
        val e1x = q[6] - ox; val e1y = q[7] - oy   // LL -> LR (Schreibrichtung)
        val e2x = q[0] - ox; val e2y = q[1] - oy   // LL -> UL (nach oben)
        val l1 = e1x * e1x + e1y * e1y
        val l2 = e2x * e2x + e2y * e2y
        if (l1 < 1e-4f || l2 < 1e-4f) {
            // entartetes Viereck: Hüllrechteck verwenden
            val xs = floatArrayOf(q[0], q[2], q[4], q[6]); val ys = floatArrayOf(q[1], q[3], q[5], q[7])
            return px >= xs.min() - tol && px <= xs.max() + tol && py >= ys.min() - tol && py <= ys.max() + tol
        }
        val vx = px - ox; val vy = py - oy
        val s = (vx * e1x + vy * e1y) / l1
        val t = (vx * e2x + vy * e2y) / l2
        val ts = tol / kotlin.math.sqrt(l1)
        val tt = tol / kotlin.math.sqrt(l2)
        return s >= -ts && s <= 1 + ts && t >= -tt && t <= 1 + tt
    }

    /** Hüllrechteck mehrerer Vierecke: [minX, minY, maxX, maxY]. */
    /** Hüllrechteck mehrerer Rechtecke [x0,y0,x1,y1]. */
    fun boundsOfRects(rs: List<FloatArray>): FloatArray {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (r in rs) { x0 = minOf(x0, r[0], r[2]); x1 = maxOf(x1, r[0], r[2]); y0 = minOf(y0, r[1], r[3]); y1 = maxOf(y1, r[1], r[3]) }
        return floatArrayOf(x0, y0, x1, y1)
    }

    fun bounds(qs: List<FloatArray>): FloatArray {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (q in qs) for (k in 0 until 8 step 2) {
            x0 = min(x0, q[k]); x1 = max(x1, q[k]); y0 = min(y0, q[k + 1]); y1 = max(y1, q[k + 1])
        }
        return floatArrayOf(x0, y0, x1, y1)
    }
}
