package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import open.pdfreader.ultimate.core.Geo
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.core.ShapeData as SD
import open.pdfreader.ultimate.core.StampLook
import open.pdfreader.ultimate.io.Fonts
import open.pdfreader.ultimate.io.Library
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Zeichnet Anmerkungen (Benutzerraum der PDF) über die gerenderte Seite (Bildschirm). */
class ShapeDraw(private val ctx: Context) {
    companion object {
        /** V14: Einstellung „Bildglättung von Freihandstrichen“. */
        @Volatile @JvmStatic var smoothInk = true

        /** V40 (PDF 11): Zeilenhöhe eines Listenfelds (Benutzerraum, pt). */
        fun listRowH(f: open.pdfreader.ultimate.core.FormField, w: open.pdfreader.ultimate.core.FieldWidget): Float {
            val h = abs(w.rect[3] - w.rect[1])
            val fs = if (f.fontSize > 0f) f.fontSize else 11f
            return min(h, max(fs * 1.3f, 8f))
        }
        /** Zeile eines Listenfelds an der Höhe [uy] (Benutzerraum, y nach oben). */
        fun listRowAt(f: open.pdfreader.ultimate.core.FormField, w: open.pdfreader.ultimate.core.FieldWidget, uy: Float): Int {
            val top = max(w.rect[1], w.rect[3])
            return ((top - uy) / listRowH(f, w)).toInt().coerceAtLeast(0)
        }
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val buf = FloatArray(4096)
    private val rect = RectF()

    private fun map(m: Matrix, a: FloatArray): FloatArray {
        val out = if (a.size <= buf.size) buf else FloatArray(a.size)
        m.mapPoints(out, 0, a, 0, a.size / 2)
        return out
    }

    private fun alpha(c: Int, a: Float) = Color.argb((a.coerceIn(0f, 1f) * 255).toInt(), Color.red(c), Color.green(c), Color.blue(c))

    fun draw(c: Canvas, s: Shape, m: Matrix, scale: Float) {
        val mult = s.highlighter || s.kind == ShapeKind.AREA
        stroke.blendMode = if (mult) BlendMode.MULTIPLY else null
        fill.blendMode = if (mult) BlendMode.MULTIPLY else null
        stroke.color = alpha(s.color, s.opacity)
        stroke.strokeWidth = max(1f, s.width * scale)
        // V17 Strichstil „gestrichelt“ (Xodo)
        val dashed = SD.dash(s) == 1 && s.kind != ShapeKind.INK && s.kind != ShapeKind.FREETEXT
        stroke.pathEffect = if (dashed) android.graphics.DashPathEffect(Geo.dashPattern(s.width).map { it * scale }.toFloatArray(), 0f) else null
        when (s.kind) {
            ShapeKind.INK -> {
              val pr = open.pdfreader.ultimate.core.ShapeData.pressure(s)
              for ((si, st) in s.pts.withIndex()) {
                val p = map(m, st)
                val prs = pr?.getOrNull(si)
                if (prs != null && prs.size * 2 >= st.size && st.size >= 4) {
                    // V16 Druck: jeder Abschnitt mit eigener Breite
                    val base = max(0.5f, s.width * scale)
                    var k = 2
                    while (k < st.size - 1) {
                        val q = (prs[k / 2 - 1] + prs[k / 2]) / 2f
                        stroke.strokeWidth = max(0.6f, base * open.pdfreader.ultimate.core.ShapeData.pressureFactor(q))
                        c.drawLine(p[k - 2], p[k - 1], p[k], p[k + 1], stroke)
                        k += 2
                    }
                    stroke.strokeWidth = base
                    continue
                }
                path.reset(); path.moveTo(p[0], p[1])
                if (st.size == 2) path.lineTo(p[0] + 0.1f, p[1])
                var k = 2
                while (k < st.size - 1) {
                    // weich: Mittelpunkte als Stützpunkte
                    if (smoothInk && k + 3 < st.size) path.quadTo(p[k], p[k + 1], (p[k] + p[k + 2]) / 2, (p[k + 1] + p[k + 3]) / 2) else path.lineTo(p[k], p[k + 1])
                    k += 2
                }
                c.drawPath(path, stroke)
              }
            }
            ShapeKind.RECT, ShapeKind.ELLIPSE -> if (SD.cloudy(s)) {
                // V17: Rechteck/Ellipse mit Wolkenrand (PDF /BE /S /C)
                val b = s.pts[0]
                cloudPath(if (s.kind == ShapeKind.ELLIPSE) Geo.ellipsePoly(b, 24) else Geo.rectPoly(b), s.cloudRadius(), m)
                s.fill?.let { f -> fill.color = alpha(f, s.opacity); c.drawPath(path, fill) }
                if (s.width > 0) c.drawPath(path, stroke)
            } else {
                val p = map(m, s.pts[0]); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                s.fill?.let { f -> fill.color = alpha(f, s.opacity); if (s.kind == ShapeKind.ELLIPSE) c.drawOval(rect, fill) else c.drawRect(rect, fill) }
                if (s.width > 0) { if (s.kind == ShapeKind.ELLIPSE) c.drawOval(rect, stroke) else c.drawRect(rect, stroke) }
            }
            ShapeKind.AREA -> {
                val p = map(m, s.pts[0]); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                s.fill?.let { f -> fill.color = alpha(f, s.opacity); if (s.kind == ShapeKind.ELLIPSE) c.drawOval(rect, fill) else c.drawRect(rect, fill) }
                if (s.kind == ShapeKind.AREA) { fill.color = alpha(s.color, s.opacity); c.drawRect(rect, fill) }
                else if (s.width > 0) { if (s.kind == ShapeKind.ELLIPSE) c.drawOval(rect, stroke) else c.drawRect(rect, stroke) }
            }
            ShapeKind.LINE, ShapeKind.ARROW -> {
                val p = map(m, s.pts[0])
                c.drawLine(p[0], p[1], p[2], p[3], stroke)
                // V17: Linienanfang und -ende (PDF /LE)
                endings(c, s, p[0], p[1], p[2], p[3], p[2], p[3], p[0], p[1], scale)
                if (open.pdfreader.ultimate.core.Measure.info(s) != null) {
                    // Maßlinie: kurze Endstriche quer zur Linie
                    val dx = p[2] - p[0]; val dy = p[3] - p[1]; val l = kotlin.math.hypot(dx, dy).coerceAtLeast(1f)
                    val nx = -dy / l * 6f * scale; val ny = dx / l * 6f * scale
                    c.drawLine(p[0] - nx, p[1] - ny, p[0] + nx, p[1] + ny, stroke); c.drawLine(p[2] - nx, p[3] - ny, p[2] + nx, p[3] + ny, stroke)
                    measureLabel(c, s, m, scale)
                }
            }
            ShapeKind.POLYGON, ShapeKind.POLYLINE -> {
                val v = s.pts[0]; val p = map(m, v)
                path.reset(); path.moveTo(p[0], p[1]); for (k in 2 until v.size - 1 step 2) path.lineTo(p[k], p[k + 1])
                if (s.kind == ShapeKind.POLYGON) {
                    path.close()
                    s.fill?.let { f -> fill.color = alpha(f, s.opacity); c.drawPath(path, fill) }
                }
                c.drawPath(path, stroke)
                if (s.kind == ShapeKind.POLYLINE && v.size >= 4) {
                    val n = v.size
                    endings(c, s, p[0], p[1], p[2], p[3], p[n - 2], p[n - 1], p[n - 4], p[n - 3], scale)
                }
                if (open.pdfreader.ultimate.core.Measure.info(s) != null) measureLabel(c, s, m, scale)
            }
            ShapeKind.CLOUD -> {
                val arcs = Geo.cloudArcs(s.pts[0], s.cloudRadius(), false)
                path.reset()
                for ((i, q) in arcs.withIndex()) {
                    val p = map(m, q)
                    if (i == 0) path.moveTo(p[0], p[1]) else path.lineTo(p[0], p[1])
                    path.cubicTo(p[2], p[3], p[4], p[5], p[6], p[7])
                }
                path.close()
                s.fill?.let { f -> fill.color = alpha(f, s.opacity); c.drawPath(path, fill) }
                c.drawPath(path, stroke)
            }
            ShapeKind.FREETEXT -> {
                // V16 Legende: Linie vom Kasten über den Knick zur Pfeilspitze
                open.pdfreader.ultimate.core.ShapeData.callout(s)?.let { cl ->
                    val q = map(m, cl).copyOf(cl.size)
                    val b = map(m, s.pts[0]); val bx0 = min(b[0], b[2]); val bx1 = max(b[0], b[2]); val by0 = min(b[1], b[3]); val by1 = max(b[1], b[3])
                    val kx = if (q.size >= 4) q[2] else q[0]; val ky = if (q.size >= 4) q[3] else q[1]
                    val ex = kx.coerceIn(bx0, bx1); val ey = ky.coerceIn(by0, by1)
                    val ls = Paint(stroke).apply { strokeWidth = max(1f, max(s.width, 1f) * scale); color = alpha(s.color, s.opacity) }
                    c.drawLine(q[0], q[1], kx, ky, ls); c.drawLine(kx, ky, ex, ey, ls)
                    val h = Geo.arrowHead(kx, ky, q[0], q[1], max(max(s.width, 1f) * 4f, 7f) * scale)
                    c.drawLine(h[0], h[1], q[0], q[1], ls); c.drawLine(h[2], h[3], q[0], q[1], ls)
                }
                val p = map(m, s.pts[0]); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                s.fill?.let { f -> fill.color = alpha(f, s.opacity); c.drawRect(rect, fill) }
                if (s.width > 0) c.drawRect(rect, stroke)
                tp.color = alpha(s.textColor, s.opacity)
                tp.textSize = s.fontSize * scale
                textStyle(s)
                val pad = (3f + s.width) * scale
                val w = (rect.width() - 2 * pad).toInt().coerceAtLeast(1)
                val ha = open.pdfreader.ultimate.core.ShapeData.hAlign(s); val va = open.pdfreader.ultimate.core.ShapeData.vAlign(s)
                val align = when (ha) { 1 -> Layout.Alignment.ALIGN_CENTER; 2 -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL }
                val sl = StaticLayout.Builder.obtain(s.text, 0, s.text.length, tp, w).setAlignment(align)
                    .setLineSpacing(0f, 1.05f).setIncludePad(false).build()
                val free = rect.height() - pad * 1.4f - sl.height
                val dy = when (va) { 1 -> max(0f, free / 2f); 2 -> max(0f, free); else -> 0f }
                c.save(); c.clipRect(rect); c.translate(rect.left + pad, rect.top + pad * 0.7f + dy); sl.draw(c); c.restore()
                tp.letterSpacing = 0f; tp.isUnderlineText = false; tp.textSkewX = 0f; tp.isFakeBoldText = false
            }
            ShapeKind.NOTE -> {
                val p = map(m, s.pts[0]); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                val sz = max(rect.width(), 28f)
                rect.set(rect.left, rect.top, rect.left + sz, rect.top + sz)
                val icon = open.pdfreader.ultimate.core.ShapeData.noteIcon(s)
                if (icon != "Comment") NoteIcons.draw(c, icon, RectF(rect), s.color, (max(0.85f, s.opacity) * 255).toInt())
                else {
                fill.color = alpha(s.color, max(0.85f, s.opacity))
                path.reset()
                path.addRoundRect(RectF(rect.left, rect.top, rect.right, rect.top + sz * 0.72f), sz * 0.12f, sz * 0.12f, Path.Direction.CW)
                path.moveTo(rect.left + sz * 0.2f, rect.top + sz * 0.7f); path.lineTo(rect.left + sz * 0.18f, rect.bottom); path.lineTo(rect.left + sz * 0.45f, rect.top + sz * 0.7f); path.close()
                c.drawPath(path, fill)
                stroke.color = Color.WHITE; stroke.strokeWidth = max(1.5f, sz * 0.07f); stroke.blendMode = null
                for (k in 0..2) { val y = rect.top + sz * (0.2f + k * 0.17f); c.drawLine(rect.left + sz * 0.2f, y, rect.right - sz * 0.2f, y, stroke) }
                }
            }
            ShapeKind.CARET -> {
                val p = map(m, s.pts[0]); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                fill.color = alpha(s.color, max(0.8f, s.opacity))
                path.reset(); path.moveTo(rect.left, rect.bottom); path.lineTo(rect.centerX(), rect.top); path.lineTo(rect.right, rect.bottom)
                path.lineTo(rect.centerX(), rect.bottom - rect.height() * 0.35f); path.close(); c.drawPath(path, fill)
            }
            ShapeKind.IMAGE -> {
                val p = map(m, s.pts[0]); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                val name = try { JSONObject(s.data).optString("img") } catch (_: Exception) { "" }
                val bmp = Library.image(ctx, name)
                if (bmp != null) { bmpPaint.alpha = (s.opacity * 255).toInt().coerceIn(0, 255); c.drawBitmap(bmp, null, rect, bmpPaint) }
                else { stroke.color = Color.GRAY; stroke.strokeWidth = 2f; c.drawRect(rect, stroke); c.drawLine(rect.left, rect.top, rect.right, rect.bottom, stroke) }
            }
            ShapeKind.STAMP -> {
                val p = map(m, s.pts[0]); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                val o = try { JSONObject(s.data) } catch (_: Exception) { JSONObject() }
                val fm = o.optString("fill")
                if (fm.isNotEmpty()) drawFillMark(c, RectF(rect), fm, alpha(s.color, s.opacity))
                else drawStamp(c, RectF(rect), o.optString("title"), o.optString("subText"), alpha(s.color, s.opacity),
                    o.optInt("form", 0), if (o.has("bg")) o.optInt("bg") else null, s.opacity)
            }
            ShapeKind.SIGNATURE -> {
                val p = map(m, s.pts[0]); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                val o = try { JSONObject(s.data) } catch (_: Exception) { JSONObject() }
                drawSignature(c, rect, o, alpha(s.color, s.opacity), s.width)
            }
            // V38: Link (Rahmen), Anhang (Büroklammer), Audio (Lautsprecher)
            ShapeKind.LINK -> {
                fill.blendMode = null; stroke.blendMode = null
                val p = map(m, s.pts[0]); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                if (s.width > 0f) c.drawRect(rect, stroke)
                else { stroke.color = Color.argb(120, 78, 125, 233); stroke.strokeWidth = 1f; stroke.pathEffect = android.graphics.DashPathEffect(floatArrayOf(4f, 3f), 0f); c.drawRect(rect, stroke) }
            }
            // V39: Text-Link – Aufhellen: schwarze Schrift nimmt die Linkfarbe an, weißes Papier bleibt weiß
            ShapeKind.TEXT_LINK -> {
                stroke.blendMode = null
                fill.color = s.color or 0xFF000000.toInt(); fill.blendMode = android.graphics.BlendMode.LIGHTEN
                for (r in s.pts) { val p = map(m, r); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3])); c.drawRect(rect, fill) }
                fill.blendMode = null
            }
            ShapeKind.ATTACH, ShapeKind.SOUND -> {
                fill.blendMode = null; stroke.blendMode = null
                val p = map(m, s.pts[0]); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                // V49: eingebettete Videos mit Filmsymbol, Audiodateien und Spracheingaben mit Lautsprecher
                val mime = open.pdfreader.ultimate.core.ShapeData.str(s.data, "mime").orEmpty()
                if (s.kind == ShapeKind.ATTACH && mime.startsWith("video/")) drawVideoIcon(c, RectF(rect), alpha(s.color, s.opacity))
                else drawMediaIcon(c, RectF(rect), s.kind == ShapeKind.SOUND || mime.startsWith("audio/"), alpha(s.color, s.opacity))
            }
            // V40 (Punkt 10): Audio-Button – abgerundete Fläche, weißes ▶ (beim Abspielen ■), Beschriftung
            ShapeKind.AUDIO_BTN -> {
                fill.blendMode = null; stroke.blendMode = null
                val p = map(m, s.pts[0]); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                val h = rect.height(); val w = rect.width()
                fill.color = alpha(s.color, s.opacity)
                c.drawRoundRect(rect, min(h, w) * 0.3f, min(h, w) * 0.3f, fill)
                fill.color = Color.WHITE
                val tri = min(h * 0.46f, w * 0.4f)
                val tx = rect.left + min(h * 0.3f, w * 0.18f); val cy = rect.centerY()
                if (s.id == playingButton) c.drawRect(tx, cy - tri * 0.4f, tx + tri * 0.8f, cy + tri * 0.4f, fill)
                else { path.reset(); path.moveTo(tx, cy - tri / 2f); path.lineTo(tx + tri * 0.87f, cy); path.lineTo(tx, cy + tri / 2f); path.close(); c.drawPath(path, fill) }
                if (s.text.isNotBlank() && w > h * 1.4f) {
                    tp.typeface = android.graphics.Typeface.DEFAULT_BOLD; tp.color = Color.WHITE
                    val x0 = tx + tri * 0.87f + h * 0.22f
                    val avail = rect.right - x0 - h * 0.2f
                    tp.textSize = h * 0.42f
                    val tw = tp.measureText(s.text)
                    if (tw > avail && tw > 0f) tp.textSize = max(4f, tp.textSize * avail / tw)
                    c.drawText(s.text, x0, cy + tp.textSize * 0.35f, tp)
                    tp.typeface = android.graphics.Typeface.DEFAULT
                }
            }
            ShapeKind.REDACT -> {
                fill.blendMode = null; stroke.blendMode = null
                for (r in s.pts) {
                    val p = map(m, r); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                    stroke.color = Color.rgb(229, 30, 30)
                    stroke.strokeWidth = 2f
                    stroke.pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f, 4f), 0f)
                    c.drawRect(rect, stroke)
                    stroke.pathEffect = null
                }
                if (s.text.isNotBlank()) {
                    val p = map(m, Geo.rectsBounds(s.pts)); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
                    tp.color = Color.rgb(200, 0, 0); tp.typeface = android.graphics.Typeface.DEFAULT_BOLD
                    tp.textSize = (rect.height() * 0.6f).coerceIn(8f, 64f)
                    val tw = tp.measureText(s.text); if (tw > rect.width() * 0.95f) tp.textSize *= rect.width() * 0.95f / tw
                    c.drawText(s.text, rect.centerX() - tp.measureText(s.text) / 2, rect.centerY() + tp.textSize * 0.35f, tp)
                }
            }
        }
        stroke.blendMode = null; fill.blendMode = null; stroke.pathEffect = null
    }

    /** V38: Büroklammer (Anhang) bzw. Lautsprecher (Audio) im Rechteck – wie die Symbole in Xodo. */
    /** V49: Filmsymbol (Filmstreifen mit ▶) für eingebettete Videos. */
    fun drawVideoIcon(c: Canvas, r: RectF, color: Int) {
        val u = min(r.width(), r.height()) / 24f
        if (u <= 0f) return
        c.save(); c.translate(r.centerX() - 12f * u, r.centerY() - 12f * u); c.scale(u, u)
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeWidth = 2f; this.color = color }
        val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; this.color = color }
        c.drawRoundRect(RectF(3f, 4f, 21f, 20f), 2f, 2f, sp)
        c.drawLine(7f, 4f, 7f, 20f, sp); c.drawLine(17f, 4f, 17f, 20f, sp)
        val pa = Path(); pa.moveTo(10f, 8.5f); pa.lineTo(15f, 12f); pa.lineTo(10f, 15.5f); pa.close(); c.drawPath(pa, fp)
        c.restore()
    }

    fun drawMediaIcon(c: Canvas, r: RectF, sound: Boolean, color: Int) {
        val u = min(r.width(), r.height()) / 24f
        if (u <= 0f) return
        c.save(); c.translate(r.centerX() - 12f * u, r.centerY() - 12f * u); c.scale(u, u)
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 2f; this.color = color }
        val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; this.color = color }
        val pa = Path()
        if (sound) {
            pa.moveTo(3f, 9f); pa.lineTo(7f, 9f); pa.lineTo(12f, 4.5f); pa.lineTo(12f, 19.5f); pa.lineTo(7f, 15f); pa.lineTo(3f, 15f); pa.close()
            c.drawPath(pa, fp)
            c.drawArc(RectF(10f, 8f, 17f, 16f), -50f, 100f, false, sp)
            c.drawArc(RectF(10f, 4.5f, 21f, 19.5f), -50f, 100f, false, sp)
        } else {
            pa.moveTo(16f, 6f); pa.lineTo(16f, 16.5f); pa.arcTo(RectF(9f, 13f, 16f, 20f), 0f, 180f); pa.lineTo(9f, 5.5f)
            pa.arcTo(RectF(9f, 2f, 14f, 7f), 180f, 180f); pa.lineTo(14f, 15.5f); pa.arcTo(RectF(11f, 14f, 14f, 17f), 0f, 180f); pa.lineTo(11f, 8f)
            c.drawPath(pa, sp)
        }
        c.restore()
    }

    /** V17: Wolkenrand eines Polygons (Benutzerraum) als Pfad in [path] (Bildschirm). */
    private fun cloudPath(v: FloatArray, r: Float, m: Matrix) {
        val arcs = Geo.cloudArcs(v, r, false)
        path.reset()
        for ((i, q) in arcs.withIndex()) {
            val p = map(m, q)
            if (i == 0) path.moveTo(p[0], p[1]) else path.lineTo(p[0], p[1])
            path.cubicTo(p[2], p[3], p[4], p[5], p[6], p[7])
        }
        path.close()
    }

    /** V17: Linienanfang (a an (ax,ay), Nachbar (bx,by)) und Linienende (e an (ex,ey), Nachbar (fx,fy)) in Bildschirmkoordinaten. */
    private fun endings(c: Canvas, s: Shape, ax: Float, ay: Float, bx: Float, by: Float, ex: Float, ey: Float, fx: Float, fy: Float, scale: Float) {
        val size = Geo.endSize(s.width) * scale
        val eff = stroke.pathEffect; stroke.pathEffect = null
        val parts = Geo.lineEnding(SD.lineStart(s), ax, ay, bx, by, size) + Geo.lineEnding(SD.lineEnd(s), ex, ey, fx, fy, size)
        fill.color = stroke.color
        for (pt in parts) {
            val circ = pt.circle
            if (circ != null) { c.drawCircle(circ[0], circ[1], circ[2], stroke); continue }
            val q = pt.pts
            if (q.size < 4) continue
            val ep = Path(); ep.moveTo(q[0], q[1]); for (k in 2 until q.size - 1 step 2) ep.lineTo(q[k], q[k + 1])
            if (pt.closed) ep.close()
            if (pt.filled) c.drawPath(ep, fill)
            c.drawPath(ep, stroke)
        }
        stroke.pathEffect = eff
    }

    /** V17: Schrift einer Textanmerkung (Schriftart, erweitertes Textformat, Zeichenabstand) in [tp] setzen. */
    private fun textStyle(s: Shape) {
        var tf = Fonts.typeface(ctx, s.font)
        val b = SD.bold(s); val it = SD.italic(s)
        if (b || it) tf = android.graphics.Typeface.create(tf, when { b && it -> android.graphics.Typeface.BOLD_ITALIC; b -> android.graphics.Typeface.BOLD; else -> android.graphics.Typeface.ITALIC })
        tp.typeface = tf
        tp.isFakeBoldText = b && !tf.isBold
        tp.textSkewX = if (it && !tf.isItalic) -0.2f else 0f
        tp.isUnderlineText = SD.underline(s)
        tp.letterSpacing = SD.spacing(s)?.let { sp -> if (s.fontSize > 0f) sp / s.fontSize else 0f } ?: 0f
    }

    /** V17: Ausfüllzeichen wie Xodo (✓ Haken, ✗ Kreuz, ● Punkt) im Kasten. */
    fun drawFillMark(c: Canvas, r: RectF, kind: String, color: Int) {
        val w = r.width(); val h = r.height()
        stroke.color = color; stroke.blendMode = null; stroke.pathEffect = null; stroke.strokeWidth = max(1f, min(w, h) * 0.1f)
        when (kind) {
            "check" -> { val p = Path(); p.moveTo(r.left + w * 0.1f, r.top + h * 0.5f); p.lineTo(r.left + w * 0.333f, r.top + h * 0.9f); p.lineTo(r.left + w * 0.9f, r.top + h * 0.1f); c.drawPath(p, stroke) }
            "cross" -> { c.drawLine(r.left + w * 0.15f, r.top + h * 0.15f, r.right - w * 0.15f, r.bottom - h * 0.15f, stroke); c.drawLine(r.right - w * 0.15f, r.top + h * 0.15f, r.left + w * 0.15f, r.bottom - h * 0.15f, stroke) }
            else -> { fill.color = color; fill.blendMode = null; c.drawOval(RectF(r.left + w * 0.1f, r.top + h * 0.1f, r.right - w * 0.1f, r.bottom - h * 0.1f), fill) }
        }
    }

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** Stempel: abgerundeter Rahmen, fetter Titel, kleine zweite Zeile. */
    /** V14: Messwert als Etikett (weißer Grund, Farbe der Form). */
    private fun measureLabel(c: Canvas, s: Shape, m: Matrix, scale: Float) {
        val txt = open.pdfreader.ultimate.core.Measure.label(s) ?: return
        val an = open.pdfreader.ultimate.core.Measure.anchor(s) ?: return
        val p = map(m, an)
        tp.typeface = android.graphics.Typeface.DEFAULT_BOLD
        tp.textSize = max(11.5f * ctx.resources.displayMetrics.density, 10f * scale)
        tp.color = alpha(s.color, 1f)
        val w = tp.measureText(txt); val pad = tp.textSize * 0.3f
        rect.set(p[0] - w / 2 - pad, p[1] - tp.textSize - pad * 2, p[0] + w / 2 + pad, p[1] - pad * 0.5f)
        val oldBlend = fill.blendMode
        fill.blendMode = null; fill.color = Color.argb(235, 255, 255, 255)
        c.drawRoundRect(rect, pad, pad, fill)
        fill.blendMode = oldBlend
        c.drawText(txt, p[0] - w / 2, rect.bottom - pad, tp)
    }

    /**
     * V17: Stempel wie Xodo – abgerundeter Kasten (oder Pfeilform links/rechts) mit Farbverlauf, dünnem Rand und
     * fett-kursivem Text; color = Text-/Randfarbe, bg = Grundfarbe (sonst helle Tönung der Textfarbe).
     */
    fun drawStamp(c: Canvas, r: RectF, title: String, sub: String, color: Int, form: Int = 0, bg: Int? = null, opacity: Float = 1f) {
        val h = r.height(); val w = r.width()
        val a = opacity.coerceIn(0f, 1f)
        val p = StampLook.outline(r.left, r.top, r.right, r.bottom, form)
        val base = bg ?: StampLook.tint(color)
        fill.blendMode = null; fill.style = Paint.Style.FILL
        fill.shader = android.graphics.LinearGradient(r.left, r.top, r.right, r.top, alpha(base, a), alpha(StampLook.lighter(base), a), android.graphics.Shader.TileMode.CLAMP)
        val sp = Path(); sp.moveTo(p[0], p[1]); for (k in 2 until p.size - 1 step 2) sp.lineTo(p[k], p[k + 1]); sp.close()
        val rr = min(h * 0.16f, 18f)
        if (form == 0) c.drawRoundRect(r, rr, rr, fill) else c.drawPath(sp, fill)
        fill.shader = null
        stroke.color = alpha(StampLook.border(color, base), a); stroke.strokeWidth = max(1f, h * 0.03f); stroke.blendMode = null; stroke.pathEffect = null
        if (form == 0) c.drawRoundRect(RectF(r.left + stroke.strokeWidth / 2, r.top + stroke.strokeWidth / 2, r.right - stroke.strokeWidth / 2, r.bottom - stroke.strokeWidth / 2), rr, rr, stroke)
        else c.drawPath(sp, stroke)
        val tip = if (form == 0) 0f else h * StampLook.TIP
        val tx0 = r.left + (if (form == 1) tip else 0f); val tx1 = r.right - (if (form == 2) tip else 0f)
        val cx = (tx0 + tx1) / 2f; val tw0 = (tx1 - tx0) * 0.86f
        tp.color = alpha(color, a); tp.typeface = android.graphics.Typeface.create(Fonts.typeface(ctx, "Sans fett"), android.graphics.Typeface.BOLD_ITALIC)
        tp.letterSpacing = 0f; tp.isUnderlineText = false; tp.textSkewX = 0f; tp.isFakeBoldText = false
        val hasSub = sub.isNotBlank()
        tp.textSize = h * (if (hasSub) 0.42f else 0.56f)
        val tw = tp.measureText(title); if (tw > tw0) tp.textSize *= tw0 / tw
        val ty = if (hasSub) r.top + h * 0.5f else r.top + (h + tp.textSize * 0.72f) / 2f
        c.drawText(title, cx - tp.measureText(title) / 2f, ty, tp)
        if (hasSub) {
            tp.textSize = h * 0.2f
            val sw = tp.measureText(sub); if (sw > tw0) tp.textSize *= tw0 / sw
            c.drawText(sub, cx - tp.measureText(sub) / 2f, r.bottom - h * 0.16f, tp)
        }
    }

    /** Unterschrift: Striche (normiert 0..1, y nach unten) oder getippter Text. */
    fun drawSignature(c: Canvas, r: RectF, o: JSONObject, color: Int, width: Float) {
        val image = o.optString("signatureImage")
        if (image.isNotBlank()) {
            open.pdfreader.ultimate.io.Library.image(ctx, image)?.let { bitmap ->
                bmpPaint.alpha = Color.alpha(color)
                c.drawBitmap(bitmap, null, r, bmpPaint)
                bmpPaint.alpha = 255
            }
            return
        }
        val st = o.optJSONArray("strokes")
        stroke.color = color; stroke.blendMode = null
        if (st != null && st.length() > 0) {
            stroke.strokeWidth = max(1f, width * r.height() / 40f)
            for (i in 0 until st.length()) {
                val a = st.getJSONArray(i)
                if (a.length() < 2) continue
                path.reset()
                path.moveTo(r.left + a.getDouble(0).toFloat() * r.width(), r.top + a.getDouble(1).toFloat() * r.height())
                if (a.length() == 2) path.rLineTo(0.5f, 0f)
                var k = 2
                while (k < a.length() - 1) {
                    val x = r.left + a.getDouble(k).toFloat() * r.width(); val y = r.top + a.getDouble(k + 1).toFloat() * r.height()
                    path.lineTo(x, y); k += 2
                }
                c.drawPath(path, stroke)
            }
        } else {
            val text = o.optString("text")
            tp.color = color; tp.typeface = Fonts.typeface(ctx, o.optString("font", "Serif kursiv"))
            tp.textSize = r.height() * 0.7f
            val tw = tp.measureText(text); if (tw > r.width() * 0.96f) tp.textSize *= r.width() * 0.96f / tw
            c.drawText(text, r.centerX() - tp.measureText(text) / 2f, r.centerY() + tp.textSize * 0.35f, tp)
        }
    }

    /** Formularfeld (App-Darstellung): heller Hintergrund, Rahmen, Wert. */
    /** V40: Audio-Button, dessen Audio gerade spielt (■ statt ▶). */
    var playingButton: String? = null
    /** V38: Feld, dessen Text gerade ein Eingabefeld darüber zeigt (nicht doppelt zeichnen). */
    var hiddenFieldText: String? = null

    fun drawField(c: Canvas, f: open.pdfreader.ultimate.core.FormField, w: open.pdfreader.ultimate.core.FieldWidget, value: String, m: Matrix, scale: Float, active: Boolean) {
        val p = map(m, w.rect); rect.set(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
        fill.blendMode = null; stroke.blendMode = null
        val editable = f.fillable
        fill.color = if (active) Color.argb(70, 255, 193, 7) else if (editable) Color.argb(38, 33, 150, 243) else Color.argb(20, 120, 120, 120)
        when (f.kind) {
            open.pdfreader.ultimate.core.FieldKind.RADIO -> c.drawOval(rect, fill)
            else -> c.drawRect(rect, fill)
        }
        stroke.color = if (active) Color.rgb(255, 160, 0) else Color.argb(150, 33, 150, 243); stroke.strokeWidth = max(1f, scale * 0.6f)
        when (f.kind) {
            open.pdfreader.ultimate.core.FieldKind.RADIO -> c.drawOval(rect, stroke)
            else -> c.drawRect(rect, stroke)
        }
        tp.typeface = android.graphics.Typeface.SANS_SERIF; tp.color = Color.BLACK
        // V38: Textfarbe und Schriftart aus der /DA des Feldes (Formular-Textfeld wie Xodo)
        if (f.kind == open.pdfreader.ultimate.core.FieldKind.TEXT && f.da.isNotBlank()) {
            val (font, _, col) = open.pdfreader.ultimate.core.Forms.styleOfDa(f.da)
            tp.color = col
            tp.typeface = when (font) { "Serif" -> android.graphics.Typeface.SERIF; "Mono" -> android.graphics.Typeface.MONOSPACE; else -> android.graphics.Typeface.SANS_SERIF }
        }
        // V38: während des direkten Ausfüllens zeigt das Eingabefeld den Text
        if (f.name == hiddenFieldText) return
        when (f.kind) {
            open.pdfreader.ultimate.core.FieldKind.CHECK -> if (value != "Off" && value.isNotEmpty()) {
                stroke.color = Color.BLACK; stroke.strokeWidth = max(1.5f, rect.height() * 0.12f)
                path.reset(); path.moveTo(rect.left + rect.width() * 0.2f, rect.top + rect.height() * 0.55f); path.lineTo(rect.left + rect.width() * 0.42f, rect.bottom - rect.height() * 0.2f)
                path.lineTo(rect.right - rect.width() * 0.18f, rect.top + rect.height() * 0.2f); c.drawPath(path, stroke)
            }
            open.pdfreader.ultimate.core.FieldKind.RADIO -> if (value == w.onValue && value != "Off") {
                fill.color = Color.BLACK; c.drawCircle(rect.centerX(), rect.centerY(), min(rect.width(), rect.height()) * 0.25f, fill)
            }
            open.pdfreader.ultimate.core.FieldKind.SIGNATURE -> {
                tp.color = Color.argb(160, 33, 100, 200); tp.textSize = (rect.height() * 0.3f).coerceIn(8f, 40f)
                val t = if (value.isNotEmpty()) tr("✓ signiert") else tr("✍ Unterschrift")
                c.drawText(t, rect.left + 6f, rect.centerY() + tp.textSize * 0.35f, tp)
            }
            open.pdfreader.ultimate.core.FieldKind.BUTTON -> {}
            // V40 (PDF 11): Liste – alle Optionen untereinander, die gewählte hinterlegt (Dropdown: eine Zeile mit ▾)
            open.pdfreader.ultimate.core.FieldKind.LIST -> {
                val rowPx = rect.height() * listRowH(f, w) / max(1e-3f, abs(w.rect[3] - w.rect[1]))
                tp.textSize = (rowPx * 0.72f).coerceIn(5f, 96f)
                c.save(); c.clipRect(rect)
                if (f.options.isEmpty()) {
                    tp.color = Color.GRAY; c.drawText(tr("Liste (keine Optionen)"), rect.left + 3f, rect.top + rowPx * 0.5f + tp.textSize * 0.35f, tp)
                }
                for ((i, o) in f.options.withIndex()) {
                    val top = rect.top + i * rowPx
                    if (top >= rect.bottom) break
                    if (o.first == value) { fill.color = Color.argb(110, 33, 150, 243); c.drawRect(rect.left, top, rect.right, min(rect.bottom, top + rowPx), fill); tp.color = Color.BLACK }
                    else tp.color = Color.rgb(40, 40, 40)
                    c.drawText(o.second, rect.left + 3f, top + rowPx * 0.5f + tp.textSize * 0.35f, tp)
                }
                c.restore()
            }
            else -> {
                // V40: Dropdown ohne Wert – Pfeil (und ohne Optionen ein Hinweis) trotzdem zeigen
                if (f.kind == open.pdfreader.ultimate.core.FieldKind.COMBO && f.display(value).isEmpty()) {
                    tp.textSize = (rect.height() * 0.62f).coerceIn(5f, 96f)
                    tp.color = Color.GRAY
                    if (f.options.isEmpty()) { c.save(); c.clipRect(rect); c.drawText(tr("Dropdown (keine Optionen)"), rect.left + 3f, rect.centerY() + tp.textSize * 0.35f, tp); c.restore() }
                    c.drawText("▾", rect.right - tp.textSize * 0.8f, rect.centerY() + tp.textSize * 0.35f, tp)
                    return
                }
                val text = f.display(value)
                if (text.isEmpty()) return
                val size = if (f.fontSize > 0f) f.fontSize * scale else (if (f.multiline) 11f * scale else rect.height() * 0.65f)
                tp.textSize = size.coerceIn(6f, 96f)
                c.save(); c.clipRect(rect)
                if (f.multiline) {
                    val sl = StaticLayout.Builder.obtain(text, 0, text.length, tp, (rect.width() - 6f).toInt().coerceAtLeast(1)).setIncludePad(false).build()
                    c.translate(rect.left + 3f, rect.top + 2f); sl.draw(c)
                } else {
                    var tw = tp.measureText(text)
                    if (f.fontSize <= 0f && tw > rect.width() - 6f) { tp.textSize *= (rect.width() - 6f) / tw; tw = tp.measureText(text) }
                    c.drawText(text, rect.left + 3f, rect.centerY() + tp.textSize * 0.35f, tp)
                    if (f.kind == open.pdfreader.ultimate.core.FieldKind.COMBO) { tp.color = Color.GRAY; c.drawText("▾", rect.right - tp.textSize * 0.8f, rect.centerY() + tp.textSize * 0.35f, tp) }
                }
                c.restore()
            }
        }
    }

    /** V20: Abdunkeln einer ausgewählten Textmarker-Markierung (wie Xodo, ca. 79 %). */
    private val GLOW = Color.rgb(201, 201, 201)

    /** Textmarkierung (Quads im Benutzerraum, Reihenfolge UL, UR, LL, LR). */
    fun drawMarkup(c: Canvas, quads: List<FloatArray>, type: MarkType, color: Int, opacity: Float, m: Matrix, emphasize: Boolean = false, glow: Boolean = false) {
        for (q in quads) {
            val p = map(m, q)
            // V20 (Video 6, wie Xodo): ausgewählte Markierung leuchtet auf – kräftiger, dunkler Farbton
            if (glow) {
                fill.blendMode = BlendMode.MULTIPLY
                fill.color = if (type == MarkType.HIGHLIGHT) GLOW else alpha(color, 0.3f)
                path.reset(); path.moveTo(p[0], p[1]); path.lineTo(p[2], p[3]); path.lineTo(p[6], p[7]); path.lineTo(p[4], p[5]); path.close()
                c.drawPath(path, fill)
                fill.blendMode = null
            }
            when (type) {
                MarkType.HIGHLIGHT -> {
                    fill.blendMode = BlendMode.MULTIPLY
                    fill.color = alpha(color, max(0.35f, opacity))
                    path.reset(); path.moveTo(p[0], p[1]); path.lineTo(p[2], p[3]); path.lineTo(p[6], p[7]); path.lineTo(p[4], p[5]); path.close()
                    c.drawPath(path, fill)
                    fill.blendMode = null
                }
                else -> {
                    val t = if (type == MarkType.STRIKEOUT) 0.42f else 0.13f
                    val h = hypot(p[0] - p[4], p[1] - p[5])
                    stroke.color = alpha(color, max(0.8f, opacity)); stroke.strokeWidth = max(2f, h * 0.07f); stroke.blendMode = null
                    val sx = p[4] + (p[0] - p[4]) * t; val sy = p[5] + (p[1] - p[5]) * t
                    val ex = p[6] + (p[2] - p[6]) * t; val ey = p[7] + (p[3] - p[7]) * t
                    if (type == MarkType.SQUIGGLY) {
                        val len = hypot(ex - sx, ey - sy).coerceAtLeast(1f)
                        val ux = (ex - sx) / len; val uy = (ey - sy) / len
                        val nx = (p[0] - p[4]) / h; val ny = (p[1] - p[5]) / h
                        val step = max(4f, h * 0.12f); val amp = step * 0.6f
                        path.reset(); path.moveTo(sx, sy); var d = 0f; var up = true
                        while (d < len) { d = min(len, d + step); val o = if (up) amp else 0f; path.lineTo(sx + ux * d + nx * o, sy + uy * d + ny * o); up = !up }
                        c.drawPath(path, stroke)
                    } else c.drawLine(sx, sy, ex, ey, stroke)
                }
            }
            if (emphasize) {
                stroke.color = Color.argb(220, 35, 166, 224); stroke.strokeWidth = 3f
                path.reset(); path.moveTo(p[0], p[1]); path.lineTo(p[2], p[3]); path.lineTo(p[6], p[7]); path.lineTo(p[4], p[5]); path.close()
                c.drawPath(path, stroke)
            }
        }
    }

    /** Suchtreffer/Vorlese-Stelle: Rahmen bzw. Fläche. */
    fun drawHit(c: Canvas, quads: List<FloatArray>, m: Matrix, current: Boolean) {
        for (q in quads) {
            val p = map(m, q)
            path.reset(); path.moveTo(p[0], p[1]); path.lineTo(p[2], p[3]); path.lineTo(p[6], p[7]); path.lineTo(p[4], p[5]); path.close()
            fill.blendMode = BlendMode.MULTIPLY
            fill.color = if (current) Color.argb(170, 255, 140, 0) else Color.argb(110, 255, 200, 0)
            c.drawPath(path, fill)
            fill.blendMode = null
        }
    }

    /** Textauswahl (blau). */
    fun drawSelection(c: Canvas, quads: List<FloatArray>, m: Matrix) {
        for (q in quads) {
            val p = map(m, q)
            path.reset(); path.moveTo(p[0], p[1]); path.lineTo(p[2], p[3]); path.lineTo(p[6], p[7]); path.lineTo(p[4], p[5]); path.close()
            fill.color = Color.argb(90, 35, 140, 230); c.drawPath(path, fill)
        }
    }
}
