package open.pdfreader.ultimate.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import open.pdfreader.ultimate.core.AnnotationFilter
import open.pdfreader.ultimate.core.Geometry
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.core.PageBox
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.io.DocSession

/**
 * V24 (Video 1b): Anmerkungen und alle übrigen Änderungen mit Werkzeugen (Markierungen, Formen, Freihand, Text,
 * Stempel, Unterschriften, Notizen, Formularwerte) in die Vorschaubilder der Seitenübersicht zeichnen – so wie
 * sie auf der Seite selbst erscheinen. Ein Objekt pro geöffneter Übersicht: die Markierungen werden nur einmal
 * Seiten zugeordnet.
 */
class PageOverlay(ctx: Context, private val ses: DocSession) {
    private val draw = ShapeDraw(ctx)
    private val filter = ses.annotationFilter

    private val marksByPage: Map<Int, List<Pair<Mark, List<FloatArray>>>> by lazy {
        val map = HashMap<Int, MutableList<Pair<Mark, List<FloatArray>>>>()
        for (m in ses.marks) {
            if (!filter.inDocument(m.type.label(), m.color)) continue
            val per = HashMap<Int, MutableList<FloatArray>>()
            for (sp in m.spans) for ((p, q) in Geometry.quads(ses.rd, sp.start, sp.end)) per.getOrPut(p) { ArrayList() }.addAll(q)
            for ((p, q) in per) map.getOrPut(p) { ArrayList() }.add(m to q)
        }
        map
    }

    private val shapesByPage: Map<Int, List<Shape>> by lazy {
        ses.shapes.filter { filter.inDocument(AnnotationFilter.kind(it), it.color) }.groupBy { it.page }
    }

    /** Hat die Seite etwas, das gezeichnet werden muss? */
    fun hasContent(page: Int): Boolean =
        marksByPage[page].orEmpty().isNotEmpty() || shapesByPage[page].orEmpty().isNotEmpty() ||
            ses.fields.any { f -> f.widgets.any { it.page == page } }

    /** Zeichnet in [bmp] (Vorschaubild der ganzen Seite in Anzeigelage); gibt das (ggf. kopierte) Bild zurück. */
    fun paint(page: Int, bmp: Bitmap): Bitmap {
        if (page !in ses.pageBoxes.indices || !hasContent(page)) return bmp
        val box = ses.pageBoxes[page]
        val out = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true)
        val sx = out.width / box.dispW
        val sy = out.height / box.dispH
        val m = userToBitmap(box, sx, sy)
        val scale = (sx + sy) / 2f
        val c = Canvas(out)
        c.clipRect(0, 0, out.width, out.height)
        for (f in ses.fields) for (w in f.widgets) if (w.page == page) draw.drawField(c, f, w, ses.fieldValue(f), m, scale, false)
        for ((mk, q) in marksByPage[page].orEmpty()) draw.drawMarkup(c, q, mk.type, mk.color, mk.opacity, m)
        for (sh in shapesByPage[page].orEmpty()) draw.draw(c, sh, m, scale)
        return out
    }

    companion object {
        /** Benutzerkoordinaten (PDF) → Pixel im Vorschaubild (wie PageView.userToScreen, ohne Zoom/Scroll). */
        fun userToBitmap(b: PageBox, sx: Float, sy: Float): Matrix {
            val src = floatArrayOf(b.llx, b.lly, b.urx, b.lly, b.llx, b.ury)
            val dst = FloatArray(6)
            for (k in 0 until 3) {
                val d = b.toDisplay(src[2 * k], src[2 * k + 1])
                dst[2 * k] = d[0] * sx
                dst[2 * k + 1] = d[1] * sy
            }
            return Matrix().apply { setPolyToPoly(src, 0, dst, 0, 3) }
        }
    }
}
