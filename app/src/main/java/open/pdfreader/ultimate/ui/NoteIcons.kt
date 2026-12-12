package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.core.graphics.ColorUtils
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** V16 (Xodo „Symbolauswahl“): Symbole für Notizen, als PDF-/Name gespeichert. */
object NoteIcons {
    /** Name in der PDF → Anzeigename. Standardnamen (PDF 1.7) und Xodo-Zusätze. */
    val ALL = linkedMapOf(
        "Comment" to tr("Kommentar"), "Note" to tr("Notiz"), "Help" to tr("Hilfe"), "Insert" to tr("Einfügen"), "Key" to tr("Schlüssel"),
        "Paragraph" to tr("Absatz"), "NewParagraph" to tr("Neuer Absatz"), "Star" to tr("Stern"), "Check" to tr("Häkchen"),
        "Cross" to tr("Kreuz"), "Circle" to tr("Kreis"), "UpArrow" to tr("Pfeil"),
    )

    private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val s = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()

    /** Zeichnet das Symbol in r (Farbe c). Auf hellem Symbol werden die Innenlinien dunkel. */
    fun draw(cv: Canvas, name: String, r: RectF, c: Int, alpha: Int = 255) {
        val w = r.width(); val h = r.height(); val u = min(w, h) / 24f
        f.color = c; f.alpha = alpha
        val inner = if (ColorUtils.calculateLuminance(c or 0xFF000000.toInt()) > 0.6) Color.rgb(60, 60, 60) else Color.WHITE
        s.color = inner; s.alpha = alpha; s.strokeWidth = 1.8f * u
        fun x(v: Float) = r.left + v * u
        fun y(v: Float) = r.top + v * u
        when (name) {
            "Star" -> {
                path.reset()
                for (i in 0 until 10) {
                    val rad = if (i % 2 == 0) 11f else 4.6f
                    val a = Math.toRadians((-90 + i * 36).toDouble())
                    val px = x(12f + rad * cos(a).toFloat()); val py = y(12.5f + rad * sin(a).toFloat())
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close(); cv.drawPath(path, f)
            }
            "Check" -> {
                s.color = c; s.strokeWidth = 4f * u
                path.reset(); path.moveTo(x(3f), y(13f)); path.lineTo(x(9.5f), y(19.5f)); path.lineTo(x(21f), y(5f)); cv.drawPath(path, s)
            }
            "Cross" -> {
                s.color = c; s.strokeWidth = 4f * u
                cv.drawLine(x(5f), y(5f), x(19f), y(19f), s); cv.drawLine(x(19f), y(5f), x(5f), y(19f), s)
            }
            "Circle" -> { s.color = c; s.strokeWidth = 3.5f * u; cv.drawCircle(x(12f), y(12f), 9f * u, s) }
            "UpArrow" -> {
                path.reset(); path.moveTo(x(12f), y(2f)); path.lineTo(x(21f), y(12f)); path.lineTo(x(15f), y(12f)); path.lineTo(x(15f), y(22f))
                path.lineTo(x(9f), y(22f)); path.lineTo(x(9f), y(12f)); path.lineTo(x(3f), y(12f)); path.close(); cv.drawPath(path, f)
            }
            "Help" -> {
                cv.drawCircle(x(12f), y(12f), 11f * u, f)
                path.reset(); path.moveTo(x(8.5f), y(9f)); path.cubicTo(x(8.5f), y(4.5f), x(15.5f), y(4.5f), x(15.5f), y(9f))
                path.cubicTo(x(15.5f), y(12f), x(12f), y(12f), x(12f), y(15f)); cv.drawPath(path, s)
                val fi = Paint(f).apply { color = inner }; cv.drawCircle(x(12f), y(18.6f), 1.4f * u, fi)
            }
            "Key" -> {
                cv.drawCircle(x(7.5f), y(12f), 5.5f * u, f)
                cv.drawRect(x(11f), y(10.3f), x(22f), y(13.7f), f); cv.drawRect(x(17f), y(13f), x(19.5f), y(17f), f); cv.drawRect(x(20f), y(13f), x(22f), y(16f), f)
                val fi = Paint(f).apply { color = inner }; cv.drawCircle(x(6.5f), y(12f), 1.8f * u, fi)
            }
            "Paragraph", "NewParagraph" -> {
                cv.drawRoundRect(RectF(x(2f), y(2f), x(22f), y(22f)), 3f * u, 3f * u, f)
                if (name == "Paragraph") {
                    path.reset(); path.moveTo(x(15f), y(19f)); path.lineTo(x(15f), y(6f)); path.moveTo(x(11.5f), y(19f)); path.lineTo(x(11.5f), y(6f))
                    path.lineTo(x(17f), y(6f)); path.moveTo(x(11.5f), y(6f)); path.cubicTo(x(6f), y(6f), x(6f), y(13f), x(11.5f), y(13f)); cv.drawPath(path, s)
                } else {
                    path.reset(); path.moveTo(x(7f), y(18f)); path.lineTo(x(7f), y(6f)); path.lineTo(x(13f), y(18f)); path.lineTo(x(13f), y(6f))
                    path.moveTo(x(15.5f), y(10f)); path.lineTo(x(18f), y(7f)); path.lineTo(x(18f), y(13f)); cv.drawPath(path, s)
                }
            }
            "Insert" -> {
                path.reset(); path.moveTo(x(2f), y(20f)); path.lineTo(x(12f), y(4f)); path.lineTo(x(22f), y(20f)); path.close(); cv.drawPath(path, f)
            }
            "Note" -> {
                path.reset(); path.moveTo(x(4f), y(2f)); path.lineTo(x(16f), y(2f)); path.lineTo(x(20f), y(6f)); path.lineTo(x(20f), y(22f)); path.lineTo(x(4f), y(22f)); path.close()
                cv.drawPath(path, f)
                for (k in 0..3) cv.drawLine(x(7f), y(8f + k * 3.6f), x(17f), y(8f + k * 3.6f), s)
            }
            else -> { // Comment: Sprechblase
                path.reset(); path.addRoundRect(RectF(x(2f), y(2.5f), x(22f), y(17f)), 3f * u, 3f * u, Path.Direction.CW)
                path.moveTo(x(6.5f), y(16f)); path.lineTo(x(5.5f), y(22f)); path.lineTo(x(12.5f), y(16.5f)); path.close()
                cv.drawPath(path, f)
                s.strokeWidth = 1.6f * u
                cv.drawLine(x(6.5f), y(7.5f), x(17.5f), y(7.5f), s); cv.drawLine(x(6.5f), y(11.5f), x(15f), y(11.5f), s)
            }
        }
    }
}
