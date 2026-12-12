package open.pdfreader.ultimate.io

import open.pdfreader.ultimate.i18n.tr
import open.pdfreader.ultimate.i18n.trp
import android.content.Context
import android.graphics.Bitmap
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.filter.FilterFactory
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix
import open.pdfreader.ultimate.core.PageOps
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** V32: DjVuLibre 3.5.30.1 über JNI (app/src/main/cpp). */
object DjVuNative {
    @JvmStatic external fun version(): String
    @JvmStatic external fun lastError(): String
    @JvmStatic external fun open(path: String): Long
    @JvmStatic external fun close(handle: Long)
    @JvmStatic external fun pageCount(handle: Long): Int
    /** [Breite, Höhe, dpi, Drehung (×90° gegen den Uhrzeigersinn), Typ 0 unbekannt/leer, 1 Schwarzweiß, 2 Foto, 3 gemischt] */
    @JvmStatic external fun pageInfo(handle: Long, page: Int): IntArray?
    /** mode 0: 1 Bit (MSB links, 1 = schwarz), 1: RGB, 2: Graustufen */
    @JvmStatic external fun render(handle: Long, page: Int, width: Int, height: Int, mode: Int): ByteArray?
    /** Zeilen „W x0 y0 x1 y1 Wort“ (Pixel, Ursprung unten links), „L“ = Zeilenende, „P“ = Absatzende; UTF-8 */
    @JvmStatic external fun pageText(handle: Long, page: Int): ByteArray?
    /** Zeilen „Tiefe⇥Seite⇥Titel“ (Seite 0-basiert); UTF-8 */
    @JvmStatic external fun outline(handle: Long): ByteArray?

    /** Bibliothek geladen? Auf dem Gerät aus der APK; in den Tests die Linux-Fassung (Systemeigenschaft „djvureader.lib“). */
    val loaded: Boolean by lazy {
        fun works() = try { version().isNotEmpty() } catch (_: Throwable) { false }
        try { System.loadLibrary("djvureader") } catch (_: Throwable) {}
        if (works()) true else {
            (System.getProperty("djvureader.lib") ?: System.getenv("DJVUREADER_LIB"))?.let { p -> try { System.load(p) } catch (_: Throwable) {} }
            works()
        }
    }
}

/**
 * V32: DjVu-Dateien lesen. Beim ersten Öffnen wird die DjVu einmalig in eine PDF im App-Speicher umgewandelt
 * (files/djvu/<Prüfsumme>/<Name>.pdf); danach öffnet die App diese PDF – Anmerkungen und Markierungen bleiben
 * darin gespeichert und sind beim nächsten Öffnen derselben DjVu wieder da. Die DjVu selbst bleibt unverändert.
 *
 * Schwarzweiß-Seiten: verlustfrei in voller Auflösung (CCITT G4). Foto- und gemischte Seiten: JPEG mit höchstens
 * 250 dpi. Vorhandene Textebene → unsichtbarer Text (Lesemodus, Suche, Markieren). Inhaltsverzeichnis → Gliederung.
 * Unlesbare Seiten werden durch eine Hinweisseite ersetzt, damit die Seitennummern stimmen.
 */
object DjVu {
    val MIME = arrayOf("image/vnd.djvu", "image/x-djvu", "image/djvu", "image/x.djvu")
    const val MAX_COLOR_DPI = 250
    /** Schwarzweiß-Seiten bis zu dieser Pixelzahl in voller Auflösung (≈ DIN A3 bei 600 dpi). */
    private const val MAX_BITONAL_PIXELS = 72_000_000L

    data class Result(val pdf: File, val pages: Int, val textPages: Int, val failed: List<Int>, val reused: Boolean)

    fun isDjvuName(name: String) = name.lowercase().let { it.endsWith(".djvu") || it.endsWith(".djv") }

    fun isDjvuHeader(b: ByteArray, n: Int = b.size): Boolean =
        n >= 16 && String(b, 0, 8, Charsets.ISO_8859_1) == "AT&TFORM" && String(b, 12, 4, Charsets.ISO_8859_1).let { it == "DJVU" || it == "DJVM" }

    fun isDjvuFile(f: File): Boolean = try {
        f.inputStream().use { i -> val b = ByteArray(16); isDjvuHeader(b, i.read(b)) }
    } catch (_: Exception) { false }

    /** Name endet auf .djvu/.djv oder die Datei beginnt mit der DjVu-Kennung (auch bei falscher Endung). Blockierend. */
    fun isDjvu(ctx: Context, src: DocSource): Boolean {
        if (isDjvuName(src.name)) return true
        if (src.name.lowercase().endsWith(".pdf")) return false
        return try {
            ctx.contentResolver.openInputStream(src.uri)?.use { i -> val b = ByteArray(16); isDjvuHeader(b, i.read(b)) } ?: false
        } catch (_: Exception) {
            src.path?.let { isDjvuFile(File(it)) } ?: false
        }
    }

    fun baseName(name: String) = if (isDjvuName(name)) name.substringBeforeLast('.') else name.removeSuffix(".pdf")

    /** PDF-Fassung der DjVu (umgewandelt beim ersten Mal, danach wiederverwendet). Blockierend. */
    fun convert(ctx: Context, src: DocSource, progress: (done: Int, total: Int) -> Unit = { _, _ -> }): Result {
        if (!DjVuNative.loaded) throw IOException(tr("DjVu-Unterstützung ist auf diesem Gerät nicht verfügbar."))
        // direkt aus der Datei (mit Zugriff auf alle Dateien) – nötig für mehrteilige DjVu-Dokumente mit Begleitdateien
        val direct = src.path?.let { File(it) }?.takeIf { it.canRead() && isDjvuFile(it) }
        val work = File(ctx.cacheDir, "work").apply { mkdirs() }
        val tmp = if (direct == null) File(work, "djvu_${System.nanoTime()}.djvu").also { src.copyTo(ctx, it) } else null
        try {
            val input = direct ?: tmp!!
            val key = sha1(input).take(20)
            val out = File(File(File(ctx.filesDir, "djvu"), key).apply { mkdirs() }, baseName(src.name).ifBlank { "Dokument" } + ".pdf")
            if (out.length() > 0) {
                DebugLog.i("DjVu: vorhandene PDF-Fassung ${out.path}")
                return Result(out, -1, -1, emptyList(), true)
            }
            return convertFile(ctx, input, out, baseName(src.name), progress)
        } finally {
            tmp?.delete()
        }
    }

    fun convertFile(ctx: Context, input: File, out: File, title: String, progress: (Int, Int) -> Unit = { _, _ -> }): Result {
        if (!DjVuNative.loaded) throw IOException(tr("DjVu-Unterstützung ist auf diesem Gerät nicht verfügbar."))
        val t0 = System.currentTimeMillis()
        val h = DjVuNative.open(input.path)
        if (h == 0L) throw IOException(tr("Keine lesbare DjVu-Datei ({1})", DjVuNative.lastError()))
        val part = File(out.parentFile, out.name + ".teil")
        val failed = ArrayList<Int>()
        var textPages = 0
        val n: Int
        try {
            n = DjVuNative.pageCount(h)
            if (n <= 0) throw IOException(tr("Die DjVu-Datei enthält keine Seiten."))
            val scratch = MemoryUsageSetting.setupMixed(16L * 1024 * 1024).setTempDir(File(ctx.cacheDir, "work").apply { mkdirs() })
            PDDocument(scratch).use { doc ->
                val font = ctx.assets.open("fonts/LiberationSans-Regular.ttf").use { PDType0Font.load(doc, it, true) }
                val glyphs = HashMap<Int, Boolean>()
                var last = PDRectangle.A4
                for (i in 0 until n) {
                    val info = DjVuNative.pageInfo(h, i)
                    if (info == null) {
                        DebugLog.w("DjVu: Seite ${i + 1} nicht lesbar (${DjVuNative.lastError()})")
                        failed.add(i); placeholder(doc, i, last); progress(i + 1, n); continue
                    }
                    val (w, ht, dpi) = Triple(info[0], info[1], info[2].coerceIn(25, 6000))
                    val s = 72f / dpi
                    val box = PDRectangle(w * s, ht * s)
                    val img = try { image(doc, h, i, w, ht, dpi, info[4]) } catch (e: OutOfMemoryError) { System.gc(); null }
                    if (img == null && info[4] != 0) {
                        DebugLog.w("DjVu: Seite ${i + 1} nicht darstellbar (${DjVuNative.lastError()})")
                        failed.add(i); placeholder(doc, i, box); last = box; progress(i + 1, n); continue
                    }
                    val page = PDPage(box)
                    doc.addPage(page)
                    if (info[3] % 4 != 0) page.rotation = ((4 - info[3] % 4) % 4) * 90
                    PDPageContentStream(doc, page).use { cs ->
                        if (img != null) cs.drawImage(img, 0f, 0f, box.width, box.height)
                        if (text(cs, font, DjVuNative.pageText(h, i), s, glyphs)) textPages++
                    }
                    last = box
                    progress(i + 1, n)
                }
                outlineNodes(DjVuNative.outline(h), n).takeIf { it.isNotEmpty() }?.let { PageOps.writeOutline(doc, it) }
                doc.documentInformation.title = title
                doc.documentInformation.creator = open.pdfreader.ultimate.BuildConfig.APP_NAME + " (DjVu)"
                doc.save(part)
            }
        } catch (e: Exception) {
            part.delete(); throw e
        } finally {
            DjVuNative.close(h)
        }
        out.delete()
        if (!part.renameTo(out)) { part.copyTo(out, overwrite = true); part.delete() }
        DebugLog.i("DjVu umgewandelt: $n Seiten, Text auf $textPages, unlesbar ${failed.map { it + 1 }}, ${out.length()} B, ${System.currentTimeMillis() - t0} ms")
        return Result(out, n, textPages, failed, false)
    }

    // ------------------------------------------------------------------ Seitenbild

    private fun image(doc: PDDocument, h: Long, page: Int, w: Int, ht: Int, dpi: Int, type: Int): PDImageXObject? {
        if (type == 0 || type == 1) {
            // Schwarzweiß (oder leer): verlustfrei als CCITT G4, möglichst in voller Auflösung
            val f = if (w.toLong() * ht > MAX_BITONAL_PIXELS) Math.sqrt(MAX_BITONAL_PIXELS.toDouble() / (w.toLong() * ht)) else 1.0
            val rw = (w * f).toInt().coerceAtLeast(1); val rh = (ht * f).toInt().coerceAtLeast(1)
            val bits = DjVuNative.render(h, page, rw, rh, 0) ?: return null
            if (type == 0 && bits.all { it.toInt() == 0 }) return null   // leere Seite: nur weiß
            return g4(doc, bits, rw, rh)
        }
        val f = (MAX_COLOR_DPI.toFloat() / dpi).coerceAtMost(1f)
        val rw = (w * f).toInt().coerceAtLeast(1); val rh = (ht * f).toInt().coerceAtLeast(1)
        val rgb = DjVuNative.render(h, page, rw, rh, 1) ?: return null
        val px = IntArray(rw * rh)
        var j = 0
        for (k in px.indices) { px[k] = (0xFF shl 24) or ((rgb[j].toInt() and 0xFF) shl 16) or ((rgb[j + 1].toInt() and 0xFF) shl 8) or (rgb[j + 2].toInt() and 0xFF); j += 3 }
        val bmp = Bitmap.createBitmap(px, rw, rh, Bitmap.Config.ARGB_8888)
        bmp.setHasAlpha(false)   // sonst legt PdfBox eine überflüssige Alphamaske an
        return try { JPEGFactory.createFromImage(doc, bmp, if (type == 2) 0.85f else 0.8f) } finally { bmp.recycle() }
    }

    /** 1-Bit-Zeilen (1 = schwarz, auf Bytegrenzen) → CCITT-G4-Bild. */
    fun g4(doc: PDDocument, bits: ByteArray, w: Int, h: Int): PDImageXObject {
        val parms = COSDictionary().apply { setInt(COSName.COLUMNS, w); setInt(COSName.ROWS, h) }
        val enc = ByteArrayOutputStream(bits.size / 10 + 1024)
        FilterFactory.INSTANCE.getFilter(COSName.CCITTFAX_DECODE).encode(ByteArrayInputStream(bits), enc, parms, 0)
        val img = PDImageXObject(doc, ByteArrayInputStream(enc.toByteArray()), COSName.CCITTFAX_DECODE, w, h, 1, PDDeviceGray.INSTANCE)
        parms.setInt(COSName.K, -1)
        img.cosObject.setItem(COSName.DECODE_PARMS, parms)
        return img
    }

    private fun placeholder(doc: PDDocument, i: Int, size: PDRectangle) {
        val page = PDPage(PDRectangle(size.width, size.height)); doc.addPage(page)
        PDPageContentStream(doc, page).use { cs ->
            cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f)
            cs.newLineAtOffset(40f, size.height / 2); cs.showText(trp("Seite {1} der DjVu-Datei konnte nicht gelesen werden.", i + 1)); cs.endText()
        }
    }

    // ------------------------------------------------------------------ Textebene

    data class Word(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val text: String)

    /** Textebene in Zeilen von Wörtern (Reihenfolge wie in der DjVu). */
    fun parseText(raw: ByteArray?): List<List<Word>> {
        if (raw == null || raw.isEmpty()) return emptyList()
        val lines = ArrayList<List<Word>>()
        var cur = ArrayList<Word>()
        for (l in String(raw, Charsets.UTF_8).lineSequence()) {
            if (l.startsWith("W ")) {
                val p = l.split(' ', limit = 6)
                if (p.size == 6) {
                    val c = p.subList(1, 5).map { it.toIntOrNull() ?: return@map null }
                    if (c.none { it == null }) Word(c[0]!!, c[1]!!, c[2]!!, c[3]!!, p[5].trim()).takeIf { it.text.isNotEmpty() }?.let { cur.add(it) }
                }
            } else if ((l == "L" || l == "P") && cur.isNotEmpty()) { lines.add(cur); cur = ArrayList() }
        }
        if (cur.isNotEmpty()) lines.add(cur)
        return lines
    }

    /** Unsichtbarer Text über den Wörtern (Liberation Sans: Oberlänge 0,905, Unterlänge 0,212 em). */
    private fun text(cs: PDPageContentStream, font: PDFont, raw: ByteArray?, s: Float, glyphs: HashMap<Int, Boolean>): Boolean {
        val lines = parseText(raw)
        if (lines.isEmpty()) return false
        fun usable(t: String): String {
            val sb = StringBuilder()
            var k = 0
            while (k < t.length) {
                val cp = t.codePointAt(k)
                val ok = glyphs.getOrPut(cp) { try { font.encode(String(Character.toChars(cp))); true } catch (_: Exception) { false } }
                if (ok) sb.appendCodePoint(cp) else if (sb.isEmpty() || sb.last() != '?') sb.append('?')
                k += Character.charCount(cp)
            }
            return sb.toString()
        }
        var any = false
        cs.beginText()
        cs.setRenderingMode(RenderingMode.NEITHER)
        // Grundlinie je Zeile = mittlere Unterkante der Wörter (die meisten Wörter haben keine Unterlänge);
        // Schriftgröße aus der Oberlänge; Zeilen nahe dem Seitenmedian erhalten genau die Fließtextgröße,
        // damit der Lesemodus den Text nicht wegen g/p/l uneinheitlich groß zeigt (Überschriften bleiben größer).
        fun median(v: List<Float>) = v.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }
        val metrics = lines.map { line ->
            val base = median(line.map { it.y0 * s })
            val top = line.maxOf { it.y1 } * s
            base to ((top - base) / 0.905f).coerceIn(1f, 500f)
        }
        val body = median(metrics.map { it.second })
        for ((li, line) in lines.withIndex()) {
            val (base, raw) = metrics[li]
            val fs = if (body > 0f && raw in body * 0.7f..body * 1.35f) body else raw
            for ((idx, wd) in line.withIndex()) {
                val t = usable(wd.text).trim()
                if (t.isEmpty()) continue
                val bw = (wd.x1 - wd.x0) * s
                if (bw <= 0f) continue
                val tw = font.getStringWidth(t) / 1000f * fs
                if (tw <= 0f) continue
                cs.setFont(font, fs)
                cs.setHorizontalScaling((bw / tw * 100f).coerceIn(5f, 2000f))
                cs.setTextMatrix(Matrix.getTranslateInstance(wd.x0 * s, base))
                cs.showText(if (idx < line.size - 1) "$t " else t)
                any = true
            }
        }
        cs.endText()
        return any
    }

    // ------------------------------------------------------------------ Inhaltsverzeichnis

    fun outlineNodes(raw: ByteArray?, pages: Int): List<PageOps.ONode> {
        if (raw == null || raw.isEmpty()) return emptyList()
        val roots = ArrayList<PageOps.ONode>()
        val stack = ArrayList<Pair<Int, PageOps.ONode>>()
        for (l in String(raw, Charsets.UTF_8).lineSequence()) {
            val p = l.split('\t', limit = 3)
            if (p.size < 3) continue
            val depth = p[0].toIntOrNull() ?: continue
            val page = p[1].toIntOrNull()?.takeIf { it in 0 until pages } ?: -1
            val node = PageOps.ONode(p[2].trim().ifEmpty { tr("Seite {1}", page + 1) }, page)
            while (stack.isNotEmpty() && stack.last().first >= depth) stack.removeAt(stack.size - 1)
            if (stack.isEmpty()) roots.add(node) else stack.last().second.children.add(node)
            stack.add(depth to node)
        }
        return roots
    }

    private fun sha1(f: File): String {
        val md = MessageDigest.getInstance("SHA-1")
        f.inputStream().use { i -> val buf = ByteArray(65536); while (true) { val r = i.read(buf); if (r < 0) break; md.update(buf, 0, r) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
