package open.pdfreader.ultimate.core

import open.pdfreader.ultimate.i18n.tr
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.tom_roush.pdfbox.contentstream.PDFStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.state.Concatenate
import com.tom_roush.pdfbox.contentstream.operator.state.Restore
import com.tom_roush.pdfbox.contentstream.operator.state.Save
import com.tom_roush.pdfbox.contentstream.operator.state.SetGraphicsStateParameters
import com.tom_roush.pdfbox.contentstream.operator.state.SetMatrix
import com.tom_roush.pdfbox.contentstream.operator.text.BeginText
import com.tom_roush.pdfbox.contentstream.operator.text.EndText
import com.tom_roush.pdfbox.contentstream.operator.text.MoveText
import com.tom_roush.pdfbox.contentstream.operator.text.MoveTextSetLeading
import com.tom_roush.pdfbox.contentstream.operator.text.NextLine
import com.tom_roush.pdfbox.contentstream.operator.text.SetCharSpacing
import com.tom_roush.pdfbox.contentstream.operator.text.SetFontAndSize
import com.tom_roush.pdfbox.contentstream.operator.text.SetTextHorizontalScaling
import com.tom_roush.pdfbox.contentstream.operator.text.SetTextLeading
import com.tom_roush.pdfbox.contentstream.operator.text.SetTextRenderingMode
import com.tom_roush.pdfbox.contentstream.operator.text.SetTextRise
import com.tom_roush.pdfbox.contentstream.operator.text.SetWordSpacing
import com.tom_roush.pdfbox.contentstream.operator.text.ShowText
import com.tom_roush.pdfbox.contentstream.operator.text.ShowTextAdjusted
import com.tom_roush.pdfbox.contentstream.operator.text.ShowTextLine
import com.tom_roush.pdfbox.contentstream.operator.text.ShowTextLineAndSpace
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.util.Vector
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Dauerhaftes Schwärzen: Zeichen unter den Flächen werden aus dem Seiteninhalt entfernt (Abstände bleiben erhalten),
 * Bildpunkte in Bildern werden übermalt, überlappende Anmerkungen/Formularfelder entfernt, dann werden die
 * Flächen gefüllt (optional mit Ersatztext). Auch in eingebetteten Formular-XObjects (verschachtelt).
 */
object Redactor {

    data class Area(val page: Int, val rects: List<FloatArray>, val fill: Int = android.graphics.Color.BLACK,
                    val overlay: String = "", val textColor: Int = android.graphics.Color.WHITE, val fontSize: Float = 0f)

    class Result { var glyphs = 0; var images = 0; var inlineImages = 0; var annots = 0; var forms = 0; var pages = 0
        override fun toString() = tr("{1} Zeichen, {2} Bilder, {3} Inline-Bilder, {4} Anmerkungen, {5} Formular-Objekte auf {6} Seiten", glyphs, images, inlineImages, annots, forms, pages) }

    /** Bearbeitungen eines Inhaltsstroms (Seite oder Form-XObject). */
    private class Edits {
        /** opIndex → (stringIndex → (codeIndex → Ersatz-Abstand für TJ)). */
        val glyphs = HashMap<Int, HashMap<Int, HashMap<Int, Float>>>()
        val glyphFont = HashMap<Int, PDFont>()
        val images = HashMap<Int, Pair<PDImageXObject, MutableList<RectF>>>()
        val inline = HashSet<Int>()
        val forms = HashMap<Int, PDFormXObject>()
        val isEmpty get() = glyphs.isEmpty() && images.isEmpty() && inline.isEmpty() && forms.isEmpty()
    }

    fun apply(doc: PDDocument, areas: List<Area>, log: (String) -> Unit = {}): Result {
        val res = Result()
        for ((page, list) in areas.groupBy { it.page }) {
            if (page !in 0 until doc.numberOfPages) continue
            val p = doc.getPage(page)
            val rects = list.flatMap { a -> a.rects.map { r -> RectF(min(r[0], r[2]), min(r[1], r[3]), max(r[0], r[2]), max(r[1], r[3])) } }
            if (rects.isEmpty()) continue
            redactPage(doc, p, rects, res)
            removeAnnotations(doc, p, rects, res)
            paint(doc, p, list)
            res.pages++
        }
        log("Geschwärzt: $res")
        return res
    }

    // ---------------------------------------------------------------- Inhalt analysieren

    private class Engine(val rects: List<RectF>, val all: HashMap<Any, Edits>) : PDFStreamEngine() {
        val stack = ArrayList<Pair<Edits, IntArray>>()   // aktueller Strom: Bearbeitungen + Operatorzähler
        var curOp = -1
        var strIdx = 0
        var codeIdx = 0
        var hits = 0
        /**
         * V44 (5): Zusammengesetzte Operatoren (T*, TD, ', ") rufen intern weitere Operatoren auf (Td, TL, Tj …).
         * Diese inneren Aufrufe dürfen den Operatorzähler nicht erhöhen – sonst verrutschen die Positionen gegenüber dem
         * Inhaltsstrom und die getroffenen Zeichen werden nicht (oder an falscher Stelle) entfernt, die Fläche überdeckt nur.
         */
        private var nested = 0

        init {
            addOperator(BeginText()); addOperator(EndText()); addOperator(SetFontAndSize()); addOperator(ShowText()); addOperator(ShowTextAdjusted())
            addOperator(ShowTextLine()); addOperator(ShowTextLineAndSpace()); addOperator(MoveText()); addOperator(MoveTextSetLeading()); addOperator(NextLine())
            addOperator(SetCharSpacing()); addOperator(SetWordSpacing()); addOperator(SetTextHorizontalScaling()); addOperator(SetTextLeading())
            addOperator(SetTextRenderingMode()); addOperator(SetTextRise()); addOperator(SetMatrix()); addOperator(Concatenate()); addOperator(Save())
            addOperator(Restore()); addOperator(SetGraphicsStateParameters())
        }

        fun run(page: PDPage, root: Edits) { stack.add(root to intArrayOf(0)); processPage(page); stack.clear() }

        // V44 (5): Operanden können null sein (z. B. ruft „'“ intern „T*“ ohne Operanden auf)
        override fun processOperator(operator: Operator, operands: MutableList<COSBase>?) {
            val top = stack.lastOrNull() ?: return super.processOperator(operator, operands)
            if (nested > 0) { super.processOperator(operator, operands); return }
            val idx = top.second[0]++
            curOp = idx; strIdx = 0; codeIdx = 0
            when (operator.name) {
                "Do" -> { doXObject(operands.orEmpty(), top.first, idx); return }
                "BI" -> {
                    // Inline-Bild: Einheitsquadrat × CTM
                    if (hitsUnitSquare(graphicsState.currentTransformationMatrix)) top.first.inline.add(idx)
                    return
                }
            }
            nested++
            try { super.processOperator(operator, operands) } finally { nested-- }
        }

        override fun operatorException(operator: Operator, operands: MutableList<COSBase>, e: java.io.IOException) {
            throw e
        }

        private fun doXObject(operands: List<COSBase>, e: Edits, idx: Int) {
            val name = operands.firstOrNull() as? COSName ?: return
            val x = resources.getXObject(name) ?: throw java.io.IOException(tr("Fehlendes XObject: {1}", name))
            when (x) {
                is PDImageXObject -> {
                    val ctm = graphicsState.currentTransformationMatrix
                    if (!hitsUnitSquare(ctm)) return
                    val px = pixelRects(ctm, x.width, x.height)
                    if (px.isNotEmpty()) e.images.getOrPut(idx) { x to ArrayList() }.second.addAll(px)
                }
                is PDFormXObject -> {
                    val key = x.cosObject
                    val child = all.getOrPut(key) { Edits() }
                    stack.add(child to intArrayOf(0))
                    try { showForm(x) } finally { stack.removeAt(stack.size - 1) }
                    if (!child.isEmpty) e.forms[idx] = x
                }
            }
        }

        override fun showText(string: ByteArray) {
            codeIdx = 0
            super.showText(string)
            strIdx++
        }

        override fun showGlyph(trm: Matrix, font: PDFont, code: Int, unicode: String?, displacement: Vector) {
            val ci = codeIdx++
            val fd = font.fontDescriptor
            val asc = ((fd?.ascent ?: 800f).takeIf { it > 0 } ?: 800f) / 1000f
            val desc = ((fd?.descent ?: -200f).takeIf { it < 0 } ?: -200f) / 1000f
            val w = displacement.x
            val c = trm.transformPoint(w / 2f, (asc + desc) / 2f)
            // V44 (5): nicht nur die Zeichenmitte – auch Zeichen, die zu mindestens einem Viertel unter der Fläche liegen
            if (rects.none { it.contains(c.x, c.y) } && !overlaps(trm, w, asc, desc)) return
            val ts = graphicsState.textState
            val tfs = ts.fontSize
            if (tfs == 0f) return
            val single = try { font.readCode(ByteArrayInputStream(byteArrayOf(32))) == 32 && code == 32 } catch (_: Exception) { false }
            val tw = if (single) ts.wordSpacing else 0f
            val adj = -(w * 1000f + (ts.characterSpacing + tw) * 1000f / tfs)
            val e = stack.last().first
            e.glyphs.getOrPut(curOp) { HashMap() }.getOrPut(strIdx) { HashMap() }[ci] = adj
            e.glyphFont[curOp] = font
            hits++
        }

        /** Zeichenkasten (Breite × Ober-/Unterlänge) liegt zur Hälfte der Breite und zu mindestens 30 % der Höhe unter einer Fläche. */
        private fun overlaps(trm: Matrix, w: Float, asc: Float, desc: Float): Boolean {
            val ww = if (kotlin.math.abs(w) < 1e-4f) 0.5f else w
            val pts = listOf(trm.transformPoint(0f, desc), trm.transformPoint(ww, desc), trm.transformPoint(0f, asc), trm.transformPoint(ww, asc))
            val b = RectF(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
            if (b.width() <= 0f || b.height() <= 0f) return false
            return rects.any { r ->
                val ix = min(r.right, b.right) - max(r.left, b.left)
                val iy = min(r.bottom, b.bottom) - max(r.top, b.top)
                ix >= b.width() * 0.5f && iy >= b.height() * 0.3f
            }
        }

        private fun hitsUnitSquare(ctm: Matrix): Boolean {
            val pts = listOf(ctm.transformPoint(0f, 0f), ctm.transformPoint(1f, 0f), ctm.transformPoint(0f, 1f), ctm.transformPoint(1f, 1f))
            val b = RectF(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
            return rects.any { RectF.intersects(it, b) }
        }

        /** Getroffene Bereiche in Bildpunkten (y nach unten). */
        private fun pixelRects(ctm: Matrix, w: Int, h: Int): List<RectF> {
            val inv = try { ctm.createAffineTransform().createInverse() } catch (_: Exception) { return emptyList() }
            val out = ArrayList<RectF>()
            for (r in rects) {
                val corners = floatArrayOf(r.left, r.top, r.right, r.top, r.left, r.bottom, r.right, r.bottom)
                val dst = FloatArray(8)
                inv.transform(corners, 0, dst, 0, 4)
                var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
                for (k in 0 until 4) { val u = dst[2 * k]; val v = dst[2 * k + 1]; x0 = min(x0, u); x1 = max(x1, u); y0 = min(y0, v); y1 = max(y1, v) }
                val px = RectF((x0 * w).coerceIn(0f, w.toFloat()), ((1f - y1) * h).coerceIn(0f, h.toFloat()), (x1 * w).coerceIn(0f, w.toFloat()), ((1f - y0) * h).coerceIn(0f, h.toFloat()))
                if (px.width() > 0f && px.height() > 0f) out.add(px)
            }
            return out
        }
    }

    // ---------------------------------------------------------------- Umschreiben

    private fun redactPage(doc: PDDocument, page: PDPage, rects: List<RectF>, res: Result) {
        val all = HashMap<Any, Edits>()
        val root = Edits()
        val eng = Engine(rects, all)
        eng.run(page, root)
        if (root.isEmpty) return
        val tokens = PDFStreamParser(page).let { it.parse(); it.tokens }
        // Ressourcen nur für diese Seite kopieren (können mit anderen Seiten geteilt sein)
        val pres = cloneResources(page.resources)
        page.resources = pres
        val out = rewrite(doc, tokens, root, pres, all, res)
        dropUnused(pres, out, root)
        val ps = PDStream(doc)
        ps.createOutputStream(COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(out) }
        page.setContents(ps)
    }

    private fun rewrite(doc: PDDocument, tokens: List<Any>, e: Edits, res: PDResources, all: HashMap<Any, Edits>, r: Result): List<Any> {
        stripActualText(tokens, e)
        val out = ArrayList<Any>(tokens.size)
        val ops = ArrayList<Any>()
        var idx = 0
        for (t in tokens) {
            if (t !is Operator) { ops.add(t); continue }
            val g = e.glyphs[idx]
            when {
                g != null && e.glyphFont[idx] != null -> out.addAll(rewriteText(t, ops, g, e.glyphFont[idx]!!, r))
                idx in e.inline -> r.inlineImages++
                e.images.containsKey(idx) -> {
                    val (img, px) = e.images[idx]!!
                    val name = try { res.add(blackened(doc, img, px)) } catch (ex: Exception) { null }
                    if (name != null) { out.add(name); out.add(t); r.images++ } else { /* Bild nicht bearbeitbar → ganz entfernen */ r.images++ }
                }
                e.forms.containsKey(idx) -> {
                    val f = e.forms[idx]!!
                    val nf = rebuildForm(doc, f, all, r)
                    out.add(res.add(nf)); out.add(t); r.forms++
                }
                else -> { out.addAll(ops); out.add(t) }
            }
            ops.clear(); idx++
        }
        out.addAll(ops)
        return out
    }

    /**
     * V44 (5): Ersatztexte von Marked Content (/ActualText, /Alt, /E in „BDC“) über geschwärzten Stellen entfernen –
     * manche Programme (z. B. Acrobat, Xodo) lesen beim Kopieren diesen Ersatztext statt der Zeichen.
     */
    private fun stripActualText(tokens: List<Any>, e: Edits) {
        val hit = HashSet<Int>().apply { addAll(e.glyphs.keys); addAll(e.images.keys); addAll(e.inline); addAll(e.forms.keys) }
        if (hit.isEmpty()) return
        val open = ArrayList<Pair<COSDictionary?, Int>>()   // Eigenschaften, Operatorindex beim Öffnen
        var idx = 0
        var lastDict: COSDictionary? = null
        val keys = listOf(COSName.getPDFName("ActualText"), COSName.getPDFName("Alt"), COSName.getPDFName("E"))
        for (t in tokens) {
            if (t !is Operator) { if (t is COSDictionary) lastDict = t; continue }
            when (t.name) {
                "BDC" -> open.add(lastDict to idx)
                "BMC" -> open.add(null to idx)
                "EMC" -> open.removeLastOrNull()?.let { (d, from) ->
                    if (d != null && keys.any { d.containsKey(it) } && hit.any { it in from..idx }) keys.forEach { d.removeItem(it) }
                }
            }
            lastDict = null
            idx++
        }
        // nicht geschlossene Abschnitte (bis Stromende)
        for ((d, from) in open) if (d != null && keys.any { d.containsKey(it) } && hit.any { it >= from }) keys.forEach { d.removeItem(it) }
    }

    private fun rebuildForm(doc: PDDocument, f: PDFormXObject, all: HashMap<Any, Edits>, r: Result): PDFormXObject {
        val e = all[f.cosObject] ?: return f
        val tokens = PDFStreamParser(f).let { it.parse(); it.tokens }
        val nres = cloneResources(f.resources)
        val out = rewrite(doc, tokens, e, nres, all, r)
        dropUnused(nres, out, e)
        val ps = PDStream(doc)
        ps.createOutputStream(COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(out) }
        val so: COSStream = ps.cosObject
        for (k in f.cosObject.keySet()) if (k != COSName.LENGTH && k != COSName.FILTER && k != COSName.DECODE_PARMS && k != COSName.RESOURCES) so.setItem(k, f.cosObject.getItem(k))
        so.setItem(COSName.RESOURCES, nres.cosObject)
        return PDFormXObject(ps)
    }

    private fun cloneResources(src: PDResources?): PDResources = PDResources(if (src != null) COSDictionary(src.cosObject).also { d ->
        (d.getDictionaryObject(COSName.XOBJECT) as? COSDictionary)?.let { x -> d.setItem(COSName.XOBJECT, COSDictionary(x)) }
    } else COSDictionary())

    /** Ersetzte Bilder/Formulare, die nicht mehr verwendet werden, aus den (kopierten) Ressourcen entfernen – sonst bliebe der Originalinhalt in der Datei. */
    private fun dropUnused(res: PDResources, tokens: List<Any>, e: Edits) {
        val xo = res.cosObject.getDictionaryObject(COSName.XOBJECT) as? COSDictionary ?: return
        val used = HashSet<COSName>()
        var last: Any? = null
        for (t in tokens) { if (t is Operator && t.name == "Do" && last is COSName) used.add(last); last = t }
        val replaced = e.images.values.map { it.first.cosObject } + e.forms.values.map { it.cosObject }
        for (k in xo.keySet().toList()) if (k !in used) {
            val obj = xo.getDictionaryObject(k)
            if (replaced.any { it === obj }) xo.removeItem(k)
        }
    }

    /** Text-Operator ohne die getroffenen Zeichen; deren Vorschub bleibt als TJ-Abstand erhalten. */
    private fun rewriteText(op: Operator, operands: List<Any>, hits: Map<Int, Map<Int, Float>>, font: PDFont, r: Result): List<Any> {
        val out = ArrayList<Any>()
        fun split(s: COSString, sIdx: Int, arr: COSArray) {
            val h = hits[sIdx]
            if (h == null) { arr.add(s); return }
            val bytes = s.bytes
            val inp = ByteArrayInputStream(bytes)
            val keep = ByteArrayOutputStream()
            var ci = 0
            var pos = 0
            while (inp.available() > 0) {
                val before = inp.available()
                try { font.readCode(inp) } catch (_: Exception) { break }
                val len = before - inp.available()
                val adj = h[ci]
                if (adj != null) {
                    if (keep.size() > 0) { arr.add(COSString(keep.toByteArray())); keep.reset() }
                    arr.add(COSFloat(adj)); r.glyphs++
                } else keep.write(bytes, pos, len)
                pos += len; ci++
            }
            if (keep.size() > 0) arr.add(COSString(keep.toByteArray()))
        }
        when (op.name) {
            "Tj", "'", "\"" -> {
                val s = operands.lastOrNull() as? COSString ?: return operands + op
                val arr = COSArray(); split(s, 0, arr)
                if (op.name == "\"") {
                    out.add(operands[0]); out.add(Operator.getOperator("Tw"))
                    out.add(operands[1]); out.add(Operator.getOperator("Tc"))
                }
                if (op.name != "Tj") out.add(Operator.getOperator("T*"))
                out.add(arr); out.add(Operator.getOperator("TJ"))
            }
            "TJ" -> {
                val src = operands.firstOrNull() as? COSArray ?: return operands + op
                val arr = COSArray()
                var si = 0
                for (i in 0 until src.size()) {
                    when (val el = src.getObject(i)) {
                        is COSString -> { split(el, si, arr); si++ }
                        is COSNumber -> arr.add(el)
                        else -> {}
                    }
                }
                out.add(arr); out.add(op)
            }
            else -> { out.addAll(operands); out.add(op) }
        }
        return out
    }

    /** Kopie des Bildes mit gefüllten Bereichen. */
    private fun blackened(doc: PDDocument, img: PDImageXObject, px: List<RectF>): PDImageXObject {
        val src = img.image
        val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(bmp)
        val p = Paint().apply { color = android.graphics.Color.BLACK; isAntiAlias = false }
        // Bildgröße kann von /Width abweichen (Unterabtastung) → skalieren
        val sx = bmp.width.toFloat() / max(1, img.width); val sy = bmp.height.toFloat() / max(1, img.height)
        for (r in px) c.drawRect(r.left * sx - 1, r.top * sy - 1, r.right * sx + 1, r.bottom * sy + 1, p)
        val jpeg = img.suffix == "jpg" && !bmp.hasAlpha()
        return if (jpeg) JPEGFactory.createFromImage(doc, bmp, 0.9f) else LosslessFactory.createFromImage(doc, bmp)
    }

    // ---------------------------------------------------------------- Anmerkungen, Füllung

    private fun removeAnnotations(doc: PDDocument, page: PDPage, rects: List<RectF>, res: Result) {
        val list = try { page.annotations } catch (_: Exception) { return }
        val removed = HashSet<COSDictionary>()
        val keep = list.filter { a ->
            if (a.subtype == "Popup") return@filter true
            val r = a.rectangle ?: return@filter true
            val ar = RectF(r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.upperRightY)
            val hit = rects.any { RectF.intersects(it, ar) }
            if (hit) {
                removed.add(a.cosObject)
                if (a is PDAnnotationWidget) clearFieldValue(doc, a.cosObject)
            }
            !hit
        }.filter { a -> !(a.subtype == "Popup" && (a.cosObject.getDictionaryObject(COSName.PARENT) as? COSDictionary) in removed) }
        res.annots += removed.count { (it.getCOSName(COSName.SUBTYPE)?.name ?: "") != "Redact" }
        if (keep.size != list.size) page.annotations = keep
    }

    private fun clearFieldValue(doc: PDDocument, widget: COSDictionary) {
        var d: COSDictionary? = widget
        var guard = 0
        while (d != null && guard++ < 20) {
            if (d.containsKey(COSName.V)) { d.removeItem(COSName.V); break }
            d = d.getDictionaryObject(COSName.PARENT) as? COSDictionary
        }
        try { doc.documentCatalog.acroForm?.fields?.forEach { f -> f.widgets.removeAll { it.cosObject === widget } } } catch (_: Exception) {}
    }

    private fun paint(doc: PDDocument, page: PDPage, areas: List<Area>) {
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            for (a in areas) {
                val fc = PdfMarks.rgb(a.fill)
                cs.setNonStrokingColor(fc[0], fc[1], fc[2])
                for (r in a.rects) { cs.addRect(min(r[0], r[2]), min(r[1], r[3]), kotlin.math.abs(r[2] - r[0]), kotlin.math.abs(r[3] - r[1])); cs.fill() }
                if (a.overlay.isNotBlank() && a.rects.isNotEmpty()) {
                    val b = Geometry.boundsOfRects(a.rects)
                    val font = PDType1Font.HELVETICA
                    val text = a.overlay.map { ch -> if (ch.code in 32..255) ch else '?' }.joinToString("")
                    val h = b[3] - b[1]; val w = b[2] - b[0]
                    var size = if (a.fontSize > 0f) a.fontSize else h * 0.72f
                    val tw = font.getStringWidth(text) / 1000f
                    if (tw * size > w * 0.96f) size = w * 0.96f / max(0.01f, tw)
                    // Ersatztext immer kontrastreich zur Füllfarbe
                    val lum = (0.299f * android.graphics.Color.red(a.fill) + 0.587f * android.graphics.Color.green(a.fill) + 0.114f * android.graphics.Color.blue(a.fill)) / 255f
                    if (lum > 0.55f) cs.setNonStrokingColor(0f, 0f, 0f) else cs.setNonStrokingColor(1f, 1f, 1f)
                    cs.beginText(); cs.setFont(font, size); cs.newLineAtOffset(b[0] + (w - tw * size) / 2f, b[1] + (h - size * 0.7f) / 2f); cs.showText(text); cs.endText()
                }
            }
        }
    }
}
