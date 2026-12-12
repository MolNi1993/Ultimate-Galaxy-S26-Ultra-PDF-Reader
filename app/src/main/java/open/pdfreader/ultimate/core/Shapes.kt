package open.pdfreader.ultimate.core

import open.pdfreader.ultimate.i18n.tr
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Geometrische Anmerkungen (nicht an Text gebunden). Koordinaten im PDF-Benutzerraum (y nach oben). */
enum class ShapeKind(val subtype: String, val label: String) {
    INK("Ink", tr("Freihand")),
    RECT("Square", tr("Rechteck")),
    ELLIPSE("Circle", tr("Ellipse")),
    LINE("Line", tr("Linie")),
    ARROW("Line", tr("Pfeil")),
    POLYGON("Polygon", "Polygon"),
    POLYLINE("PolyLine", tr("Polylinie")),
    CLOUD("Polygon", tr("Wolke")),
    FREETEXT("FreeText", tr("Textfeld")),
    NOTE("Text", tr("Notiz")),
    CARET("Caret", tr("Einfügehinweis")),
    AREA("Highlight", tr("Bereichsmarkierung")),
    IMAGE("Stamp", tr("Bild")),
    STAMP("Stamp", tr("Stempel")),
    SIGNATURE("Stamp", tr("Unterschrift")),
    REDACT("Redact", tr("Schwärzung")),
    /** V38 (Video 6): Link auf eine Website oder eine Seite dieser PDF (Rechteck mit Rahmen). */
    LINK("Link", "Link"),
    /** V38 (Video 8): Datei als Anhang (Büroklammer); die Datei liegt bis zum Speichern im App-Speicher, danach in der PDF. */
    ATTACH("FileAttachment", tr("Anhang")),
    /** V38 (Video 9): Audioaufnahme (Lautsprecher), in der PDF als Ton-Anmerkung (16 Bit PCM). */
    SOUND("Sound", tr("Audio")),
    /**
     * V39: Link in vorhandenem Text – je Zeile ein Rechteck [x0,y0,x1,y1]; der Text erscheint in der Linkfarbe
     * (Aufhellen: schwarze Schrift wird zur Linkfarbe, weißes Papier bleibt weiß). In der PDF ein Link mit /QuadPoints.
     */
    TEXT_LINK("Link", tr("Text-Link")),
    /**
     * V40 (Punkt 10): Audio-Button – Schaltfläche (abgerundetes Rechteck mit ▶ und Beschriftung), die beim Antippen das
     * verknüpfte Audio abspielt: einen Audio-Anhang der PDF („ref“) oder eine eigene Audiodatei („blob“, in der PDF als
     * eingebettete Datei am Button). In der PDF ein Link mit Darstellung.
     */
    AUDIO_BTN("Link", tr("Audio-Button"));

    /** Wird durch Aufziehen eines Rechtecks erzeugt. */
    val boxed get() = this == RECT || this == ELLIPSE || this == FREETEXT || this == AREA || this == CARET ||
        this == IMAGE || this == STAMP || this == SIGNATURE || this == REDACT || this == LINK || this == ATTACH || this == SOUND || this == AUDIO_BTN
    /** Seitenverhältnis beim Ziehen an Ecken beibehalten. */
    val keepAspect get() = this == IMAGE || this == STAMP || this == SIGNATURE || this == ATTACH || this == SOUND
    val vertexBased get() = this == POLYGON || this == POLYLINE || this == CLOUD
}

/**
 * pts:
 * - INK: je Strich ein Array [x0,y0,x1,y1,…]
 * - RECT/ELLIPSE/FREETEXT/AREA/CARET: [x0,y0,x1,y1] (x0<x1, y0<y1)
 * - LINE/ARROW: [x1,y1,x2,y2]
 * - POLYGON/POLYLINE/CLOUD: [x0,y0,x1,y1,…]
 * - NOTE: [x0,y0,x1,y1] (Symbolrechteck)
 */
data class Shape(
    val id: String,
    val kind: ShapeKind,
    val page: Int,
    val pts: List<FloatArray>,
    val color: Int,
    val fill: Int? = null,
    val opacity: Float = 1f,
    val width: Float = 1.5f,
    val text: String = "",
    val font: String = "Sans",
    val fontSize: Float = 12f,
    val textColor: Int = 0xFF000000.toInt(),
    val author: String = "",
    val created: Long = 0,
    val modified: Long = 0,
    /** Freihand als Textmarker (multiplizierend, halbtransparent). */
    val highlighter: Boolean = false,
    /** Ersetzungshinweis: Kennung der zugehörigen Durchstreichung. */
    val irt: String? = null,
    /** V4: Zusatzdaten (JSON): Bilddatei, Stempel, Unterschrift. */
    val data: String = "",
) {
    fun bounds(): FloatArray {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (a in pts) for (k in 0 until a.size - 1 step 2) {
            x0 = min(x0, a[k]); x1 = max(x1, a[k]); y0 = min(y0, a[k + 1]); y1 = max(y1, a[k + 1])
        }
        if (x0 > x1) return floatArrayOf(0f, 0f, 0f, 0f)
        return floatArrayOf(x0, y0, x1, y1)
    }

    /** Rechteck für /Rect inkl. Linienbreite, Pfeilspitze und Wolkenbögen. */
    fun outerBounds(): FloatArray {
        val b = bounds()
        val pad = when (kind) {
            ShapeKind.ARROW, ShapeKind.LINE, ShapeKind.POLYLINE ->
                if (ShapeData.lineStart(this) != "None" || ShapeData.lineEnd(this) != "None") max(Geo.endSize(width) + width, 8f) else width / 2f + 2f
            ShapeKind.CLOUD -> cloudRadius() + width + 2f
            ShapeKind.RECT, ShapeKind.ELLIPSE -> if (ShapeData.cloudy(this)) cloudRadius() + width + 2f else width / 2f + 2f
            ShapeKind.NOTE, ShapeKind.FREETEXT, ShapeKind.AREA, ShapeKind.CARET, ShapeKind.IMAGE, ShapeKind.STAMP, ShapeKind.SIGNATURE, ShapeKind.REDACT -> 1f
            else -> width / 2f + 2f
        }
        val o = floatArrayOf(b[0] - pad, b[1] - pad, b[2] + pad, b[3] + pad)
        // V16 Legende: Linie und Pfeilspitze gehören mit ins /Rect
        ShapeData.callout(this)?.let { cl ->
            val ap = max(width, 1f) * 4f + 8f
            for (k in 0 until cl.size - 1 step 2) { o[0] = min(o[0], cl[k] - ap); o[1] = min(o[1], cl[k + 1] - ap); o[2] = max(o[2], cl[k] + ap); o[3] = max(o[3], cl[k + 1] + ap) }
        }
        return o
    }

    /** V17: Wolkenbögen wie Xodo (etwa 14 pt bei 5 pt Strich). */
    fun cloudRadius() = max(4f, width * 1.4f)

    fun translate(dx: Float, dy: Float): Shape = copy(pts = pts.map { a -> FloatArray(a.size) { i -> if (i % 2 == 0) a[i] + dx else a[i] + dy } },
        data = ShapeData.callout(this)?.let { cl -> ShapeData.withCallout(data, FloatArray(cl.size) { i -> if (i % 2 == 0) cl[i] + dx else cl[i] + dy }) } ?: data)

    /** Von altem auf neues Hüllrechteck abbilden. */
    fun mapBounds(from: FloatArray, to: FloatArray): Shape {
        val sx = if (from[2] - from[0] > 1e-3f) (to[2] - to[0]) / (from[2] - from[0]) else 1f
        val sy = if (from[3] - from[1] > 1e-3f) (to[3] - to[1]) / (from[3] - from[1]) else 1f
        return copy(pts = pts.map { a -> FloatArray(a.size) { i -> if (i % 2 == 0) to[0] + (a[i] - from[0]) * sx else to[1] + (a[i] - from[1]) * sy } })
    }

    /** Abstand eines Punktes zur Form (0 = innen/auf der Linie). */
    fun distance(x: Float, y: Float): Float {
        val b = bounds()
        return when (kind) {
            ShapeKind.INK, ShapeKind.LINE, ShapeKind.ARROW, ShapeKind.POLYLINE -> {
                var d = Float.MAX_VALUE
                for (a in pts) {
                    if (a.size == 2) d = min(d, hypot(x - a[0], y - a[1]))
                    for (k in 0 until a.size - 3 step 2) d = min(d, Geo.segDist(x, y, a[k], a[k + 1], a[k + 2], a[k + 3]))
                }
                max(0f, d - width / 2f)
            }
            ShapeKind.POLYGON, ShapeKind.CLOUD -> {
                val a = pts.firstOrNull() ?: return Float.MAX_VALUE
                if (Geo.inPolygon(x, y, a)) 0f else {
                    var d = Float.MAX_VALUE
                    val n = a.size / 2
                    for (k in 0 until n) { val j = (k + 1) % n; d = min(d, Geo.segDist(x, y, a[2 * k], a[2 * k + 1], a[2 * j], a[2 * j + 1])) }
                    d
                }
            }
            // V39: Text-Link – Abstand zur nächsten Zeile (nicht zum Hüllrechteck über mehrere Zeilen)
            ShapeKind.TEXT_LINK -> pts.minOfOrNull { r ->
                hypot(max(0f, max(minOf(r[0], r[2]) - x, x - maxOf(r[0], r[2]))), max(0f, max(minOf(r[1], r[3]) - y, y - maxOf(r[1], r[3]))))
            } ?: Float.MAX_VALUE
            else -> {
                val dx = max(0f, max(b[0] - x, x - b[2])); val dy = max(0f, max(b[1] - y, y - b[3]))
                hypot(dx, dy)
            }
        }
    }

    /** Einzelnen Freihandstrich entfernen; null, wenn keiner übrig bleibt. */
    fun withoutStroke(index: Int): Shape? = if (pts.size <= 1) null else copy(pts = pts.filterIndexed { i, _ -> i != index })

    /** Index des getroffenen Freihandstrichs oder -1. */
    fun strokeAt(x: Float, y: Float, tol: Float): Int {
        if (kind != ShapeKind.INK) return -1
        for ((si, a) in pts.withIndex()) {
            if (a.size == 2 && hypot(x - a[0], y - a[1]) <= tol + width / 2) return si
            for (k in 0 until a.size - 3 step 2) if (Geo.segDist(x, y, a[k], a[k + 1], a[k + 2], a[k + 3]) <= tol + width / 2) return si
        }
        return -1
    }

    companion object {
        fun normRect(x0: Float, y0: Float, x1: Float, y1: Float) = floatArrayOf(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))
    }
}

object Geo {
    fun rectsBounds(rs: List<FloatArray>): FloatArray = Geometry.boundsOfRects(rs)

    fun segDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val vx = bx - ax; val vy = by - ay
        val l2 = vx * vx + vy * vy
        if (l2 < 1e-6f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * vx + (py - ay) * vy) / l2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * vx), py - (ay + t * vy))
    }

    fun inPolygon(x: Float, y: Float, a: FloatArray): Boolean {
        val n = a.size / 2
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = a[2 * i]; val yi = a[2 * i + 1]; val xj = a[2 * j]; val yj = a[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi + 1e-9f) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** Winkel auf 15°-Schritte einrasten, wenn er höchstens tolDeg davon abweicht. */
    fun snapAngle(x1: Float, y1: Float, x2: Float, y2: Float, tolDeg: Float = 4f): FloatArray {
        val len = hypot(x2 - x1, y2 - y1)
        if (len < 1f) return floatArrayOf(x2, y2)
        val ang = Math.toDegrees(atan2((y2 - y1).toDouble(), (x2 - x1).toDouble()))
        val snapped = (ang / 15.0).roundToInt() * 15.0
        if (abs(snapped - ang) > tolDeg) return floatArrayOf(x2, y2)
        val r = Math.toRadians(snapped)
        return floatArrayOf(x1 + (len * cos(r)).toFloat(), y1 + (len * sin(r)).toFloat())
    }

    /** Wolkenbögen entlang eines geschlossenen Polygons: je Bogen (Start, Kontrollpunkte, Ende) für kubische Bézierkurven. */
    fun cloudArcs(v: FloatArray, r: Float, clockwiseOut: Boolean): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        val n = v.size / 2
        if (n < 2) return out
        // Umlaufsinn bestimmen, damit die Bögen nach außen zeigen
        var area = 0f
        for (i in 0 until n) { val j = (i + 1) % n; area += v[2 * i] * v[2 * j + 1] - v[2 * j] * v[2 * i + 1] }
        val sign = if ((area > 0) xor clockwiseOut) 1f else -1f
        for (i in 0 until n) {
            val j = (i + 1) % n
            val ax = v[2 * i]; val ay = v[2 * i + 1]; val bx = v[2 * j]; val by = v[2 * j + 1]
            val len = hypot(bx - ax, by - ay)
            if (len < 0.5f) continue
            val cnt = max(1, (len / (2 * r)).roundToInt())
            val ux = (bx - ax) / len; val uy = (by - ay) / len
            // äußere Normale
            val nx = uy * sign; val ny = -ux * sign
            val seg = len / cnt
            for (k in 0 until cnt) {
                val sx = ax + ux * seg * k; val sy = ay + uy * seg * k
                val ex = ax + ux * seg * (k + 1); val ey = ay + uy * seg * (k + 1)
                val rr = seg / 2f
                val mx = (sx + ex) / 2; val my = (sy + ey) / 2
                val topx = mx + nx * rr; val topy = my + ny * rr
                val kk = 0.5523f * rr
                // zwei Viertelbögen: s → top → e
                out.add(floatArrayOf(sx, sy, sx + nx * kk, sy + ny * kk, topx - ux * kk, topy - uy * kk, topx, topy))
                out.add(floatArrayOf(topx, topy, topx + ux * kk, topy + uy * kk, ex + nx * kk, ey + ny * kk, ex, ey))
            }
        }
        return out
    }

    /** Ellipse als 4 kubische Bézierkurven im Rechteck. */
    fun ellipse(x0: Float, y0: Float, x1: Float, y1: Float): List<FloatArray> {
        val cx = (x0 + x1) / 2; val cy = (y0 + y1) / 2; val rx = (x1 - x0) / 2; val ry = (y1 - y0) / 2
        val kx = 0.5523f * rx; val ky = 0.5523f * ry
        return listOf(
            floatArrayOf(cx + rx, cy, cx + rx, cy + ky, cx + kx, cy + ry, cx, cy + ry),
            floatArrayOf(cx, cy + ry, cx - kx, cy + ry, cx - rx, cy + ky, cx - rx, cy),
            floatArrayOf(cx - rx, cy, cx - rx, cy - ky, cx - kx, cy - ry, cx, cy - ry),
            floatArrayOf(cx, cy - ry, cx + kx, cy - ry, cx + rx, cy - ky, cx + rx, cy),
        )
    }

    /** Pfeilspitze (offen) am Ende (x2,y2): zwei Schenkelpunkte. */
    fun arrowHead(x1: Float, y1: Float, x2: Float, y2: Float, size: Float): FloatArray {
        val ang = atan2(y2 - y1, x2 - x1)
        val a1 = ang + Math.PI.toFloat() * 5 / 6; val a2 = ang - Math.PI.toFloat() * 5 / 6
        return floatArrayOf(x2 + size * cos(a1), y2 + size * sin(a1), x2 + size * cos(a2), y2 + size * sin(a2))
    }

    fun dist(ax: Float, ay: Float, bx: Float, by: Float) = sqrt((ax - bx) * (ax - bx) + (ay - by) * (ay - by))

    // ------------------------------------------------------------------ V17

    /** Rechteck [x0,y0,x1,y1] als Polygon. */
    fun rectPoly(r: FloatArray) = floatArrayOf(r[0], r[1], r[2], r[1], r[2], r[3], r[0], r[3])

    /** Ellipse im Rechteck als Polygon mit n Ecken (für Wolkenrand). */
    fun ellipsePoly(r: FloatArray, n: Int = 32): FloatArray {
        val cx = (r[0] + r[2]) / 2; val cy = (r[1] + r[3]) / 2; val rx = abs(r[2] - r[0]) / 2; val ry = abs(r[3] - r[1]) / 2
        return FloatArray(n * 2) { i -> val a = (i / 2) * 2.0 * Math.PI / n; if (i % 2 == 0) cx + rx * cos(a).toFloat() else cy + ry * sin(a).toFloat() }
    }

    /** Teil eines Linienendes: Punktfolge (offen/geschlossen, gefüllt) oder Kreis (cx, cy, r). */
    class EndPart(val pts: FloatArray, val closed: Boolean, val filled: Boolean, val circle: FloatArray? = null)

    /** Größe der Linienenden zur Strichbreite (wie Xodo: deutlich größer als die Linie). */
    fun endSize(w: Float) = max(6f, w * 4.5f)

    /**
     * PDF-Linienende (/LE) am Punkt (tx, ty); (fx, fy) ist der Nachbarpunkt auf der Linie.
     * Liefert Grundformen im selben Koordinatensystem.
     */
    fun lineEnding(type: String, tx: Float, ty: Float, fx: Float, fy: Float, size: Float): List<EndPart> {
        val len = hypot(tx - fx, ty - fy)
        if (len < 1e-4f || type == "None") return emptyList()
        val ux = (tx - fx) / len; val uy = (ty - fy) / len      // Richtung nach außen
        val nx = -uy; val ny = ux
        val l = size; val hw = size * 0.5f
        return when (type) {
            "OpenArrow" -> listOf(EndPart(floatArrayOf(tx - ux * l + nx * hw, ty - uy * l + ny * hw, tx, ty, tx - ux * l - nx * hw, ty - uy * l - ny * hw), false, false))
            "ClosedArrow" -> listOf(EndPart(floatArrayOf(tx - ux * l + nx * hw, ty - uy * l + ny * hw, tx, ty, tx - ux * l - nx * hw, ty - uy * l - ny * hw), true, true))
            "ROpenArrow" -> listOf(EndPart(floatArrayOf(tx + ux * l + nx * hw, ty + uy * l + ny * hw, tx, ty, tx + ux * l - nx * hw, ty + uy * l - ny * hw), false, false))
            "RClosedArrow" -> listOf(EndPart(floatArrayOf(tx + ux * l + nx * hw, ty + uy * l + ny * hw, tx, ty, tx + ux * l - nx * hw, ty + uy * l - ny * hw), true, true))
            "Butt" -> listOf(EndPart(floatArrayOf(tx + nx * hw, ty + ny * hw, tx - nx * hw, ty - ny * hw), false, false))
            "Slash" -> {
                // 30° gegen die Senkrechte geneigt
                val c30 = 0.866f; val s30 = 0.5f
                val dx = nx * c30 + ux * s30; val dy = ny * c30 + uy * s30
                listOf(EndPart(floatArrayOf(tx + dx * hw, ty + dy * hw, tx - dx * hw, ty - dy * hw), false, false))
            }
            "Circle" -> listOf(EndPart(FloatArray(0), true, false, floatArrayOf(tx, ty, hw * 0.75f)))
            "Square" -> { val q = hw * 0.7f
                listOf(EndPart(floatArrayOf(tx + (ux + nx) * q, ty + (uy + ny) * q, tx + (-ux + nx) * q, ty + (-uy + ny) * q,
                    tx + (-ux - nx) * q, ty + (-uy - ny) * q, tx + (ux - nx) * q, ty + (uy - ny) * q), true, false)) }
            "Diamond" -> { val q = hw * 0.9f
                listOf(EndPart(floatArrayOf(tx + ux * q, ty + uy * q, tx + nx * q, ty + ny * q, tx - ux * q, ty - uy * q, tx - nx * q, ty - ny * q), true, false)) }
            else -> emptyList()
        }
    }

    /** Strichmuster für „gestrichelt“ (Xodo: Striche ≈ 3× Strichbreite). */
    fun dashPattern(w: Float) = floatArrayOf(max(2f, w * 3f), max(2f, w * 3f))
}

/** Seitenrahmen: Umrechnung PDF-Benutzerraum ↔ Anzeige (pt, Ursprung oben links, Drehung berücksichtigt). */
data class PageBox(val llx: Float, val lly: Float, val urx: Float, val ury: Float, val rot: Int) {
    val w get() = urx - llx
    val h get() = ury - lly
    val dispW get() = if (rot % 180 == 0) w else h
    val dispH get() = if (rot % 180 == 0) h else w

    fun toDisplay(x: Float, y: Float): FloatArray = when (((rot % 360) + 360) % 360) {
        90 -> floatArrayOf(y - lly, x - llx)
        180 -> floatArrayOf(urx - x, y - lly)
        270 -> floatArrayOf(ury - y, urx - x)
        else -> floatArrayOf(x - llx, ury - y)
    }

    fun toUser(u: Float, v: Float): FloatArray = when (((rot % 360) + 360) % 360) {
        90 -> floatArrayOf(v + llx, u + lly)
        180 -> floatArrayOf(urx - u, v + lly)
        270 -> floatArrayOf(urx - v, ury - u)
        else -> floatArrayOf(u + llx, ury - v)
    }
}

data class Bookmark(val page: Int, val title: String, val created: Long)
