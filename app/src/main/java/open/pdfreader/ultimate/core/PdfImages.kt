package open.pdfreader.ultimate.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.PointF
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import kotlin.math.max
import kotlin.math.min

/**
 * V39 (Punkt 7): eingebettete Bilder einer Seite mit ihrer Lage (Benutzerraum) – für „Ausschnitt als JPEG“ im Modus
 * „Bilder“ und für die Bilder beim Konvertieren (Word, HTML). Text wird übersprungen.
 */
object PdfImages {
    data class Placed(val page: Int, val index: Int, val rect: FloatArray, val pixelW: Int, val pixelH: Int)

    private class Finder(private val pageIndex: Int, page: PDPage, private val keep: Int = -1) : PDFGraphicsStreamEngine(page) {
        val found = ArrayList<Placed>()
        var picked: Bitmap? = null
        private val cur = PointF()
        override fun drawImage(pdImage: PDImage) {
            val m = graphicsState.currentTransformationMatrix
            val pts = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
            val xs = FloatArray(4); val ys = FloatArray(4)
            for (k in 0 until 4) {
                val x = pts[2 * k]; val y = pts[2 * k + 1]
                xs[k] = m.scaleX * x + m.shearX * y + m.translateX
                ys[k] = m.shearY * x + m.scaleY * y + m.translateY
            }
            val r = floatArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
            // winzige Bilder (Linien, Punkte, Masken-Reste) auslassen
            if (r[2] - r[0] < 12f || r[3] - r[1] < 12f) return
            val idx = found.size
            found.add(Placed(pageIndex, idx, r, pdImage.width, pdImage.height))
            if (idx == keep) picked = try { pdImage.image } catch (_: Throwable) { null }
        }
        override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) { cur.set(p0.x, p0.y) }
        override fun clip(windingRule: Path.FillType) {}
        override fun moveTo(x: Float, y: Float) { cur.set(x, y) }
        override fun lineTo(x: Float, y: Float) { cur.set(x, y) }
        override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) { cur.set(x3, y3) }
        override fun getCurrentPoint(): PointF = PointF(cur.x, cur.y)
        override fun closePath() {}
        override fun endPath() {}
        override fun strokePath() {}
        override fun fillPath(windingRule: Path.FillType) {}
        override fun fillAndStrokePath(windingRule: Path.FillType) {}
        override fun shadingFill(shadingName: COSName) {}
        override fun showText(string: ByteArray) {}
    }

    /** Lage aller Bilder einer Seite. */
    fun find(page: PDPage, pageIndex: Int): List<Placed> = try {
        Finder(pageIndex, page).also { it.processPage(page) }.found
    } catch (_: Throwable) { emptyList() }

    /** Bild Nr. [index] der Seite in Originalauflösung (Transparenz auf Weiß). */
    fun bitmap(page: PDPage, pageIndex: Int, index: Int): Bitmap? = try {
        val f = Finder(pageIndex, page, index); f.processPage(page)
        f.picked?.let { opaque(it) }
    } catch (_: Throwable) { null }

    /** JPEG kennt keine Transparenz: auf weißen Grund legen. */
    fun opaque(b: Bitmap): Bitmap {
        if (!b.hasAlpha() && b.config == Bitmap.Config.ARGB_8888) return b
        val out = Bitmap.createBitmap(max(1, b.width), max(1, b.height), Bitmap.Config.ARGB_8888)
        Canvas(out).apply { drawColor(Color.WHITE); drawBitmap(b, 0f, 0f, null) }
        return out
    }

}
