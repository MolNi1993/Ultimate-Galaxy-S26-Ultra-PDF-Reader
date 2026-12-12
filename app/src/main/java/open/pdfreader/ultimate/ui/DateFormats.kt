package open.pdfreader.ultimate.ui

import android.content.Context
import android.graphics.Typeface
import android.text.TextPaint
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.io.Fonts
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/** V17: Datumsformate wie Xodo („Datumsformat“) und Größe einzeiliger Textfelder (Datum, Zeichenabstand). */
object DateFormats {
    /** Xodo-Formate (englische Monatsnamen wie dort) und zwei deutsche Formate. */
    val PATTERNS = listOf("MMMM d, yyyy", "MMM. d, yyyy", "yyyy-MM-dd", "d MMMM yyyy", "dd.MM.yyyy", "d. MMMM yyyy")

    fun locale(pattern: String): Locale = if (pattern.startsWith("d. ")) Locale.GERMANY else Locale.US

    fun format(pattern: String, millis: Long): String = try {
        // „MMM.“: Xodo schreibt „Nov. 16, 2026“ (Punkt auch bei Mai)
        SimpleDateFormat(pattern.replace("MMM.", "MMM'.'"), locale(pattern)).format(Date(millis)).replace("May.", "May")
    } catch (_: Exception) { SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).format(Date(millis)) }

    /** Xodo speichert das Muster in /TrnCustomData („pdftron_freetext_date“) im Java-Stil. */
    fun toXodo(pattern: String) = when (pattern) { "MMMM d, yyyy" -> "MMMM dd, yyyy"; "MMM. d, yyyy" -> "MMM. dd, yyyy"; "d MMMM yyyy" -> "dd MMMM yyyy"; else -> pattern }
    fun fromXodo(p: String) = when (p) { "MMMM dd, yyyy" -> "MMMM d, yyyy"; "MMM. dd, yyyy", "MMM dd, yyyy" -> "MMM. d, yyyy"; "dd MMMM yyyy" -> "d MMMM yyyy"; else -> p }

    /** Einzeiliges Textfeld (Datum, Zeichenabstand) an den Text anpassen; linke obere Ecke bleibt. */
    fun fitBox(ctx: Context, s: Shape): Shape {
        val tp = TextPaint(TextPaint.ANTI_ALIAS_FLAG)
        tp.textSize = s.fontSize
        var tf = Fonts.typeface(ctx, s.font)
        if (ShapeData.bold(s)) tf = Typeface.create(tf, Typeface.BOLD)
        tp.typeface = tf
        val sp = ShapeData.spacing(s) ?: 0f
        tp.letterSpacing = if (s.fontSize > 0f) sp / s.fontSize else 0f
        val lines = s.text.ifEmpty { " " }.split('\n')
        val tw = lines.maxOf { tp.measureText(it) }
        val pad = 3f + s.width
        val w = max(12f, tw + 2 * pad + 2f)
        val h = max(10f, s.fontSize * 1.18f * lines.size + pad * 1.4f + 2f)
        val b = s.pts[0]
        val x0 = minOf(b[0], b[2]); val y1 = maxOf(b[1], b[3])
        return s.copy(pts = listOf(floatArrayOf(x0, y1 - h, x0 + w, y1)))
    }
}
