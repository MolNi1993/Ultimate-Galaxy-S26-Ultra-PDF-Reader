package open.pdfreader.ultimate.core

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.font.PDCIDFontType2
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDTrueTypeFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType3Font
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.StringWriter
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Erzeugt aus einem PDF die Lesemodus-Fassung ([ReflowDoc]): Zeilen werden zu Absätzen zusammengefügt
 * (Zeilenabstand, Schriftgröße/-stärke, Einzug, kurze Endzeilen, Seitenumbrüche mitten im Absatz),
 * Trennstriche am Zeilenende werden aufgelöst. Jedes Zeichen behält seine Lage in der PDF.
 */
class ReflowExtractor(private val doc: PDDocument, private val log: (String) -> Unit = {}) {

    private class Glyph(
        val text: String,
        val ux: Float, val uy: Float, val uw: Float, val geom: Int,
        val size: Float, val bold: Boolean, val italic: Boolean, val layoutBold: Boolean,
        val dispX: Float, val dispY: Float, val dispW: Float,
        /** V15: Füllfarbe des Textes (ARGB), 0 = unbekannt. */
        val color: Int = 0,
    )

    private class RawLine(val page: Int) {
        val items = ArrayList<Glyph?>() // null = Wortabstand
        var baseline = 0f
        var left = 0f
        var right = 0f
        var size = 0f
        var boldFrac = 0f
        var letters = 0
        lateinit var plain: String
        val glyphs get() = items.filterNotNull()
    }

    private var boxes: Map<Int, List<PdfBoxShape>> = emptyMap()
    /** V43 (B): waagrechte Linien je Seite (für durchgestrichenen Text). */
    private var rules: Map<Int, List<PdfRule>> = emptyMap()
    private val geomIndex = HashMap<List<Int>, Int>()
    private val geoms = ArrayList<ReflowDoc.Geom>()
    /**
     * V30: nach dem Schrift-Dictionary der PDF statt nach dem PDFont-Objekt – sonst blieb jede geladene Schrift samt
     * Unicode-Tabelle bis zum Ende im Speicher (gescannte Bücher mit Texterkennung haben je Seite eine eigene Schrift
     * mit ≈ 25 000 Einträgen → ≈ 7 MB je Seite, Absturz nach ≈ 70 Seiten).
     */
    private val fontInfo = HashMap<com.tom_roush.pdfbox.cos.COSDictionary, FontInfo>()

    private class FontInfo(val asc: Float, val desc: Float, val bold: Boolean, val italic: Boolean, val layoutBold: Boolean)
    private val boldFace = Regex("(?:bold|black|heavy|demi)(?:italic|oblique|slanted)?(?:psmt|mt|ps)?$")
    private val regularFace = Regex("(?:regular|roman|normal|book|light|medium)(?:italic|oblique|slanted)?(?:psmt|mt|ps)?$")

    /** V30: Seiten (0-basiert), deren Text wegen Speichermangels oder eines Fehlers ausgelassen wurde. */
    val skipped = ArrayList<Int>()
    /** V33: davon wegen Speichermangels (solche Fassungen werden nicht dauerhaft gespeichert – nächstes Mal neuer Versuch). */
    var oomPages = 0
        private set
    /** V30: gleiche Zeichen teilen sich ein String-Objekt (≈ 1 Mio. Zeichen in dicken Büchern). */
    private val texts = HashMap<String, String>()

    fun extract(progress: (page: Int, pages: Int) -> Unit = { _, _ -> }): ReflowDoc {
        val pageCount = doc.numberOfPages
        val lines = collectLines(pageCount, progress)
        try { PageBoxCollector.collectAll(doc, log).let { (b, r) -> boxes = b; rules = r } } catch (e: Throwable) { log("Kästen: $e"); boxes = emptyMap(); rules = emptyMap() }
        log("Extraktion: $pageCount Seiten, ${lines.size} Zeilen, ${boxes.values.sumOf { it.size }} Kästen, ${rules.values.sumOf { it.size }} Linien")
        return build(lines, pageCount)
    }

    // ---------------------------------------------------------------- Zeilen sammeln

    private fun collectLines(pageCount: Int, progress: (Int, Int) -> Unit): List<RawLine> {
        val result = ArrayList<RawLine>()
        val stripper = object : PDFTextStripper() {
            var cur: RawLine? = null
            /** V15: Textfarbe je Zeichen (wird beim Zeichnen des Zeichens aus dem Grafikzustand gelesen). */
            val colorOf = java.util.IdentityHashMap<TextPosition, Int>()

            init {
                // Farboperatoren auswerten (der Textextraktor ignoriert sie sonst)
                addOperator(com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColorSpace())
                addOperator(com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColor())
                addOperator(com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColorN())
                addOperator(com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceRGBColor())
                addOperator(com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceGrayColor())
                addOperator(com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceCMYKColor())
            }

            override fun processTextPosition(text: TextPosition) {
                val c = try {
                    val col = graphicsState.nonStrokingColor
                    if (col.isPattern) 0 else col.toRGB() or 0xFF000000.toInt()
                } catch (_: Throwable) { 0 }
                colorOf[text] = c
                super.processTextPosition(text)
            }
            var pageIdx = 0
            var llx = 0f
            var lly = 0f

            /** V30: aufeinanderfolgende Seiten mit Speichermangel. */
            var oomRun = 0

            /**
             * V30: Jede Seite einzeln absichern. Reicht der Speicher für eine Seite nicht oder ist sie fehlerhaft, fehlt
             * nur ihr Text im Lesemodus (statt Absturz der App). Nach drei Seiten Speichermangel in Folge wird abgebrochen.
             */
            override fun processPage(page: PDPage) {
                val no = currentPageNo
                if (no < startPage || no > endPage) { super.processPage(page); return }
                try {
                    testFailPage?.invoke(no - 1)
                    super.processPage(page)
                    oomRun = 0
                } catch (e: OutOfMemoryError) {
                    dropPage(no)
                    oomPages++
                    oomRun++
                    log("Seite $no: zu wenig Arbeitsspeicher – Text ausgelassen")
                    if (oomRun >= 3) { log("Lesemodus: Abbruch nach Seite $no (zu wenig Arbeitsspeicher)"); endPage = no; (no until pageCount).forEach { skipped.add(it) } }
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (e: java.io.IOException) {
                    dropPage(no)
                    log("Seite $no: Text nicht lesbar ($e) – ausgelassen")
                } catch (e: RuntimeException) {
                    dropPage(no)
                    log("Seite $no: Text nicht lesbar ($e) – ausgelassen")
                }
            }

            private fun dropPage(no: Int) {
                cur = null
                colorOf.clear()
                charactersByArticle.forEach { it.clear() }
                // weich zwischengespeicherte Schriften/Bilder freigeben
                try { doc.resourceCache = com.tom_roush.pdfbox.pdmodel.DefaultResourceCache() } catch (_: Throwable) {}
                // bereits gesammelte Zeilen dieser Seite verwerfen
                while (result.isNotEmpty() && result.last().page == no - 1) result.removeAt(result.size - 1)
                skipped.add(no - 1)
            }

            override fun startPage(page: PDPage) {
                flush()
                pageIdx = currentPageNo - 1
                colorOf.clear()
                val crop = page.cropBox
                llx = crop.lowerLeftX
                lly = crop.lowerLeftY
                progress(pageIdx, pageCount)
                super.startPage(page)
            }

            override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
                val line = cur ?: RawLine(pageIdx).also { cur = it }
                val gaps = wordGaps(textPositions)
                for ((i, tp) in textPositions.withIndex()) {
                    // V44 (4): Wortabstand, den der Textextraktor übersehen hat (z. B. LuaTeX/Gemini-PDFs ohne Leerzeichen)
                    if (gaps != null && gaps[i] && line.items.isNotEmpty() && line.items.last() != null) line.items.add(null)
                    glyphOf(tp, llx, lly, colorOf[tp] ?: 0)?.let { line.items.add(it) }
                }
            }

            override fun writeWordSeparator() {
                cur?.let { if (it.items.isNotEmpty() && it.items.last() != null) it.items.add(null) }
            }

            override fun writeLineSeparator() = flush()
            override fun writePageEnd() = flush()
            override fun endArticle() { flush(); super.endArticle() }
            override fun writeParagraphStart() = flush()
            override fun writeParagraphEnd() = flush()
            override fun writeParagraphSeparator() = flush()
            override fun writePageStart() {}

            fun flush() {
                val l = cur ?: return
                cur = null
                while (l.items.isNotEmpty() && l.items.last() == null) l.items.removeAt(l.items.size - 1)
                if (l.items.any { it != null && it.text.isNotBlank() }) result.add(l)
            }
        }
        stripper.sortByPosition = false
        stripper.startPage = 1
        stripper.endPage = pageCount
        stripper.writeText(doc, StringWriter())
        stripper.flush()
        for (l in result) measure(l)
        return result
    }

    /**
     * V44 (4): Manche PDFs (z. B. LuaTeX mit OpenType-Schrift, wie von Gemini erzeugt) enthalten keine Leerzeichen;
     * der Wortabstand ist nur ein Sprung der Position. Die Schrift kennt kein Leerzeichen, der Textextraktor schätzt
     * dessen Breite dann zu groß und erkennt im Blocksatz enge Wortabstände (ca. 0,17–0,21 Geviert) teils nicht –
     * im Lesemodus fehlten Leerzeichen („nationalenGedenkfeier“). Hier: innerhalb eines vom Extraktor gebildeten
     * Worts gilt ein Sprung ab 0,1 Geviert als Wortgrenze. Gesperrter Text (die meisten Abstände groß) bleibt unberührt.
     * Liefert je Zeichen „vor diesem Zeichen trennen“ oder null (nichts zu tun).
     */
    internal fun wordGaps(tps: List<TextPosition>): BooleanArray? {
        if (tps.size < 2) return null
        var mark: BooleanArray? = null
        var wide = 0
        for (i in 1 until tps.size) {
            val a = tps[i - 1]; val b = tps[i]
            val em = a.fontSizeInPt.takeIf { it > 0.5f } ?: a.heightDir.takeIf { it > 0.5f } ?: continue
            if (a.widthDirAdj <= 0f || abs(b.yDirAdj - a.yDirAdj) > em * 0.3f) continue
            if (a.unicode.isNullOrBlank() || b.unicode.isNullOrBlank()) continue
            val gap = (b.xDirAdj - (a.xDirAdj + a.widthDirAdj)) / em
            if (gap >= 0.06f) wide++
            if (gap >= 0.1f && gap < 3f) { if (mark == null) mark = BooleanArray(tps.size); mark[i] = true }
        }
        // gesperrter Text: fast alle Abstände groß → keine Trennung
        if (mark != null && tps.size >= 4 && wide * 2 > tps.size - 1) return null
        return mark
    }

    private fun glyphOf(tp: TextPosition, llx: Float, lly: Float, color: Int = 0): Glyph? {
        val raw = tp.unicode ?: return null
        val clean = cleanUnicode(raw)
        if (clean.isEmpty()) return null
        val text = if (clean.length <= 3) texts.getOrPut(clean) { clean } else clean
        val m = tp.textMatrix
        val a = m.scaleX; val b = m.shearY; val c = m.shearX; val d = m.scaleY
        val dirLen = hypot(a, b).takeIf { it > 1e-6f } ?: return null
        val upLen = hypot(c, d).takeIf { it > 1e-6f } ?: return null
        val dx = a / dirLen; val dy = b / dirLen
        val ux = c / upLen; val uy = d / upLen
        val size = upLen
        val fi = info(tp.font)
        val g = geomOf(dx, dy, ux, uy, fi.asc * size, fi.desc * size)
        return Glyph(
            text, m.translateX + llx, m.translateY + lly, tp.widthDirAdj, g, size, fi.bold, fi.italic, fi.layoutBold,
            tp.xDirAdj, tp.yDirAdj, tp.widthDirAdj, color,
        )
    }

    private fun cleanUnicode(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            when {
                ch == ' ' || ch == ' ' || ch == ' ' || ch == '\t' || ch == ' ' || ch == ' ' -> sb.append(' ')
                ch in 'ﬀ'..'ﬆ' -> sb.append(Normalizer.normalize(ch.toString(), Normalizer.Form.NFKC))
                ch == '​' || ch == '﻿' || ch == '‌' || ch == '‍' -> {}
                ch.code < 0x20 -> {}
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun geomOf(dx: Float, dy: Float, ux: Float, uy: Float, asc: Float, desc: Float): Int {
        val key = listOf((dx * 1000).roundToInt(), (dy * 1000).roundToInt(), (ux * 1000).roundToInt(), (uy * 1000).roundToInt(),
            (asc * 100).roundToInt(), (desc * 100).roundToInt())
        return geomIndex.getOrPut(key) {
            geoms.add(ReflowDoc.Geom(dx, dy, ux, uy, asc, desc)); geoms.size - 1
        }
    }

    private fun info(font: PDFont?): FontInfo {
        if (font == null) return FontInfo(0.9f, -0.22f, false, false, false)
        return fontInfo.getOrPut(font.cosObject) {
            var asc = 0.9f
            var desc = -0.22f
            try {
                if (font !is PDType3Font) {
                    val bb = font.boundingBox
                    val ua = bb.upperRightY / 1000f
                    val ld = bb.lowerLeftY / 1000f
                    if (ua in 0.55f..1.35f && ld in -0.6f..0f) { asc = ua; desc = ld } else {
                        val fd = font.fontDescriptor
                        if (fd != null && fd.ascent > 0) { asc = (fd.ascent / 1000f).coerceIn(0.6f, 1.2f); desc = (fd.descent / 1000f).coerceIn(-0.5f, 0f) }
                    }
                }
            } catch (_: Exception) {}
            val name = runCatching { font.name }.getOrNull().orEmpty().lowercase(Locale.ROOT)
            val fd = try { font.fontDescriptor } catch (_: Exception) { null }
            // Die bisherige Absatzgruppierung erhält die Text-Offsets der gespeicherten Anmerkungen.
            val layoutBold = listOf("bold", "black", "heavy").any { name.contains(it) } ||
                (fd != null && (fd.isForceBold || fd.fontWeight >= 600f))
            val bold = embeddedWeight(font)?.let { it >= 600f } ?: listOf(name, fd?.fontName.orEmpty().lowercase(Locale.ROOT)).firstNotNullOfOrNull { face ->
                val style = face.substringAfter('+').removeSuffix("-identity-h").removeSuffix("-identity-v")
                when {
                    boldFace.containsMatchIn(style) -> true
                    regularFace.containsMatchIn(style) -> false
                    else -> null
                }
            } ?: ((fd?.fontWeight ?: 400f) >= 600f)
            val italic = name.contains("italic") || name.contains("oblique") || (fd != null && (fd.isItalic || abs(fd.italicAngle) > 1f))
            FontInfo(asc, desc, bold, italic, layoutBold)
        }
    }

    private fun embeddedWeight(font: PDFont): Float? = runCatching {
        val ttf = when (font) {
            is PDTrueTypeFont -> font.trueTypeFont.takeIf { font.isEmbedded }
            is PDType0Font -> (font.descendantFont as? PDCIDFontType2)?.let { if (it.isEmbedded) it.trueTypeFont else null }
            else -> null
        }
        ttf?.getOS2Windows()?.weightClass?.takeIf { it in 100..900 }?.toFloat()
    }.getOrNull()

    private fun measure(l: RawLine) {
        val gs = l.glyphs
        l.baseline = gs.first().dispY
        l.left = gs.minOf { it.dispX }
        l.right = gs.maxOf { it.dispX + it.dispW }
        val sizes = HashMap<Float, Int>()
        var bold = 0
        var letters = 0
        for (g in gs) {
            val n = g.text.count { it.isLetterOrDigit() }
            if (n == 0) continue
            letters += n
            if (g.layoutBold) bold += n
            val k = (g.size * 2).roundToInt() / 2f
            sizes[k] = (sizes[k] ?: 0) + n
        }
        l.size = sizes.maxByOrNull { it.value }?.key ?: gs.first().size
        l.letters = letters
        l.boldFrac = if (letters == 0) 0f else bold.toFloat() / letters
        l.plain = buildString { for (it in l.items) append(it?.text ?: " ") }.trim()
    }

    // ---------------------------------------------------------------- Absätze bilden

    private class GrowInt(cap: Int = 1024) {
        var a = IntArray(cap); var n = 0
        fun add(v: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v }
        fun pop() { n-- }
        fun toArray() = a.copyOf(n)
    }

    private class GrowFloat(cap: Int = 1024) {
        var a = FloatArray(cap); var n = 0
        fun add(v: Float) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v }
        fun pop() { n-- }
        fun toArray() = a.copyOf(n)
    }

    private val sb = StringBuilder()
    private val cPage = GrowInt(); private val cLine = GrowInt(); private val cGeom = GrowInt()
    private val cX = GrowFloat(); private val cY = GrowFloat(); private val cW = GrowFloat()
    private val cBold = GrowInt(); private val cItalic = GrowInt(); private val cSize = GrowFloat(); private val cColor = GrowInt()

    private fun push(ch: Char, page: Int, line: Int, x: Float, y: Float, w: Float, geom: Int, bold: Boolean, italic: Boolean, size: Float, color: Int = 0) {
        sb.append(ch); cPage.add(page); cLine.add(line); cX.add(x); cY.add(y); cW.add(w); cGeom.add(geom)
        cBold.add(if (bold) 1 else 0); cItalic.add(if (italic) 1 else 0); cSize.add(size); cColor.add(color)
    }

    private fun pushSynthetic(ch: Char) {
        val n = sb.length
        val bold = n > 0 && cBold.a[n - 1] == 1
        val italic = n > 0 && cItalic.a[n - 1] == 1
        val size = if (n > 0) cSize.a[n - 1] else 0f
        val color = if (n > 0) cColor.a[n - 1] else 0
        push(ch, -1, -1, 0f, 0f, 0f, -1, bold, italic, size, color)
    }

    private fun popChar() {
        sb.setLength(sb.length - 1)
        cPage.pop(); cLine.pop(); cX.pop(); cY.pop(); cW.pop(); cGeom.pop(); cBold.pop(); cItalic.pop(); cSize.pop(); cColor.pop()
    }

    private fun build(lines: List<RawLine>, pageCount: Int): ReflowDoc {
        // Fließtextgröße und typischer Zeilenabstand je Schriftgröße
        val sizeCount = HashMap<Float, Int>()
        for (l in lines) sizeCount[l.size] = (sizeCount[l.size] ?: 0) + max(1, l.letters)
        val body = sizeCount.maxByOrNull { it.value }?.key ?: 12f
        val pitchVotes = HashMap<Float, HashMap<Float, Int>>()
        for (i in 1 until lines.size) {
            val p = lines[i - 1]; val l = lines[i]
            if (p.page != l.page || abs(p.size - l.size) > 0.6f) continue
            val dlt = l.baseline - p.baseline
            // V15: kleiner als ~0,85 × Schriftgröße ist kein Zeilenabstand (z. B. versetzte Tabellenzellen)
            if (dlt <= 0.85f * l.size || dlt > 3f * l.size) continue
            val k = (dlt * 2).roundToInt() / 2f
            val m = pitchVotes.getOrPut(l.size) { HashMap() }
            m[k] = (m[k] ?: 0) + 1
        }
        fun pitch(size: Float): Float {
            val m = pitchVotes[size] ?: pitchVotes.entries.minByOrNull { abs(it.key - size) }?.takeIf { abs(it.key - size) < 1f }?.value
            // kleinster häufig vorkommender Abstand = normaler Zeilenabstand (größere sind Absatzabstände)
            val best = m?.maxByOrNull { it.value }?.key
            // V15: auch seltener vorkommende kleinere Abstände zählen (Dokumente mit vielen einzeiligen Absätzen)
            val smallest = m?.filter { it.value >= 2 && it.value * 10 >= (m[best] ?: 0) }?.keys?.minOrNull()
            return smallest ?: best ?: (size * 1.2f)
        }
        val pageRight = HashMap<Int, Float>()
        val pageLeft = HashMap<Int, Float>()
        for (l in lines) {
            pageRight[l.page] = max(pageRight[l.page] ?: 0f, l.right)
            pageLeft[l.page] = min(pageLeft[l.page] ?: Float.MAX_VALUE, l.left)
        }

        // Zeilen in Absätze gruppieren
        val groups = ArrayList<ArrayList<RawLine>>()
        var prev: RawLine? = null
        for (l in lines) {
            val p = prev
            val newPara = when {
                p == null -> true
                l.page != p.page -> !continuesAcrossPage(p, l, body)
                else -> breaksWithinPage(p, l, pitch(l.size), pageRight[l.page] ?: l.right, pageLeft[l.page] ?: l.left)
            }
            if (newPara) groups.add(arrayListOf(l)) else groups.last().add(l)
            prev = l
        }

        // Text aufbauen
        val paraBounds = ArrayList<IntArray>() // start, end, groupIdx
        var lineId = 0
        for ((gi, g) in groups.withIndex()) {
            if (sb.isNotEmpty()) pushSynthetic('\n')
            val start = sb.length
            for ((li, l) in g.withIndex()) {
                val id = lineId++
                for (item in l.items) {
                    if (item == null) {
                        if (sb.length > start && sb[sb.length - 1] != ' ') pushSynthetic(' ')
                        continue
                    }
                    val n = item.text.length
                    for ((k, ch) in item.text.withIndex()) {
                        if (ch == ' ' && (sb.length == start || sb[sb.length - 1] == ' ' || sb[sb.length - 1] == '\n')) continue
                        val share = item.uw / n
                        val geom = geoms[item.geom]
                        push(ch, l.page, id, item.ux + geom.dx * share * k, item.uy + geom.dy * share * k, share, item.geom,
                            item.bold, item.italic, item.size, item.color)
                    }
                }
                // Zeilenende
                while (sb.length > start && sb[sb.length - 1] == ' ') popChar()
                if (li < g.size - 1) joinLines(start, g[li + 1])
            }
            while (sb.length > start && sb[sb.length - 1] == ' ') popChar()
            if (sb.length == start) { // leerer Absatz: Trenner wieder entfernen
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\n') popChar()
                continue
            }
            paraBounds.add(intArrayOf(start, sb.length, gi))
        }

        val text = sb.toString()
        // V15: Textfarben – die häufigste Farbe ist die normale Textfarbe; nur deutlich farbige Abweichungen werden übernommen
        val colorVotes = HashMap<Int, Int>()
        for (i in text.indices) if (cPage.a[i] >= 0 && text[i].isLetterOrDigit()) colorVotes[cColor.a[i]] = (colorVotes[cColor.a[i]] ?: 0) + 1
        val dominant = colorVotes.maxByOrNull { it.value }?.key ?: 0
        fun accent(c: Int) = if (c != 0 && c != dominant && isAccentColor(c)) c else 0
        // V43 (B): durchgestrichen – eine waagrechte Linie läuft durch die Mitte des Zeichens (zwischen 12 % und 62 % der
        // Schriftgröße über der Grundlinie) und über dessen Mitte; Leerzeichen zwischen durchgestrichenen Wörtern mit
        val struck = BooleanArray(text.length)
        if (rules.isNotEmpty()) {
            for (i in text.indices) {
                val pg = cPage.a[i]; if (pg < 0 || text[i].isWhitespace()) continue
                val rl = rules[pg] ?: continue
                val gm = geoms.getOrNull(cGeom.a[i]) ?: continue
                if (abs(gm.dy) > 0.05f || gm.dx < 0.95f) continue
                val sz = cSize.a[i].coerceAtLeast(1f)
                val cx = cX.a[i] + cW.a[i] / 2f; val y = cY.a[i]
                struck[i] = rl.any { r -> cx >= r.x0 - 0.5f && cx <= r.x1 + 0.5f && r.y >= y + 0.12f * sz && r.y <= y + 0.62f * sz && r.h <= 0.25f * sz + 0.5f }
            }
            for (i in text.indices) if (!struck[i] && text[i] == ' ') {
                var a = i - 1; while (a >= 0 && text[a] == ' ') a--
                var b = i + 1; while (b < text.length && text[b] == ' ') b++
                if (a >= 0 && b < text.length && struck[a] && struck[b]) struck[i] = true
            }
        }
        var nextBoxId = 0
        val boxIds = java.util.IdentityHashMap<PdfBoxShape, Int>()
        val paras = ArrayList<Para>(paraBounds.size)
        for (pb in paraBounds) {
            val (s, e, gi) = Triple(pb[0], pb[1], pb[2])
            val g = groups[gi]
            val sizeVotes = HashMap<Float, Int>()
            for (i in s until e) if (cPage.a[i] >= 0 && text[i].isLetterOrDigit()) {
                val k = (cSize.a[i] * 2).roundToInt() / 2f; sizeVotes[k] = (sizeVotes[k] ?: 0) + 1
            }
            val dom = sizeVotes.maxByOrNull { it.value }?.key ?: g.first().size
            val ratio = (dom / body)
            val kind = when {
                ratio >= 1.15f -> ParaKind.HEADING
                ratio <= 0.82f -> ParaKind.SMALL
                else -> ParaKind.BODY
            }
            val runs = ArrayList<StyleRun>()
            var rs = s
            // Leerzeichen erben die Farbe davor, damit farbige Wortgruppen ein Lauf bleiben
            fun col(i: Int): Int { var k = i; while (k > s && text[k].isWhitespace()) k--; return accent(cColor.a[k]) }
            fun key(i: Int) = listOf(cBold.a[i], cItalic.a[i], ((cSize.a[i] / dom) * 20).roundToInt(), col(i), if (struck[i]) 1 else 0)
            for (i in s + 1..e) {
                if (i == e || key(i) != key(rs)) {
                    val bo = cBold.a[rs] == 1; val ita = cItalic.a[rs] == 1; val c = col(rs)
                    val q = cSize.a[rs] / dom
                    val r = if (abs(q - 1f) < 0.08f) 1f else q.coerceIn(0.5f, 2f)
                    val st = struck[rs]
                    if (bo || ita || r != 1f || c != 0 || st) runs.add(StyleRun(rs, i, bo, ita, r, c, st))
                    rs = i
                }
            }
            val first = g.first()
            // V15: Kasten (Hintergrund/Rand) um den Absatz auf seiner ersten Seite
            var box: PdfBoxShape? = null
            boxes[first.page]?.let { cands ->
                var bx0 = Float.MAX_VALUE; var by0 = Float.MAX_VALUE; var bx1 = -Float.MAX_VALUE; var by1 = -Float.MAX_VALUE
                for (i in s until e) if (cPage.a[i] == first.page && !text[i].isWhitespace()) {
                    val sz = cSize.a[i]
                    bx0 = min(bx0, cX.a[i]); bx1 = max(bx1, cX.a[i] + cW.a[i])
                    by0 = min(by0, cY.a[i] - 0.2f * sz); by1 = max(by1, cY.a[i] + 0.7f * sz)
                }
                if (bx0 <= bx1) box = cands.filter { it.contains(bx0, by0, bx1, by1) }.minByOrNull { it.area }
            }
            val b = box
            val boxId = if (b == null) -1 else boxIds.getOrPut(b) { nextBoxId++ }
            paras.add(Para(s, e, kind, ratio, first.page, first.baseline - first.size, runs, b?.fill ?: 0, b?.stroke ?: 0, boxId))
        }

        val outline = readOutline(paras)
        val result = ReflowDoc(
            text, cPage.toArray(), cLine.toArray(), cX.toArray(), cY.toArray(), cW.toArray(), cGeom.toArray(),
            ArrayList(geoms), paras, outline, emptyList(), pageCount, body,
        )
        val links = readLinks(result)
        return ReflowDoc(
            text, result.charPage, result.charLine, result.charX, result.charY, result.charW, result.charGeom,
            result.geoms, paras, outline, links, pageCount, body,
        )
    }

    /** Farbig genug, um im Lesemodus hervorgehoben zu werden (kein Schwarz/Grau/Weiß, nicht fast schwarz). */
    private fun isAccentColor(c: Int): Boolean {
        val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
        if (mx < 64) return false                       // fast schwarz (z. B. Dunkelblau als Textfarbe)
        return (mx - mn).toFloat() / mx >= 0.25f        // genug Sättigung
    }

    private val conjunctions = setOf("und", "oder", "bzw", "sowie", "bis", "als", "wie", "noch", "et", "ou", "and", "or", "an", "a", "zu")

    private fun joinLines(paraStart: Int, next: RawLine) {
        val nextText = next.plain
        val nextFirst = nextText.firstOrNull() ?: return
        val n = sb.length
        if (n <= paraStart) return
        val last = sb[n - 1]
        val before = if (n - 2 >= paraStart) sb[n - 2] else ' '
        if (last == '­') {
            popChar()
            if (!nextFirst.isLetter()) pushSynthetic(' ')
            return
        }
        if (last == '-' && before.isLetter() && nextFirst.isLetter()) {
            val nextWord = nextText.takeWhile { it.isLetter() }.lowercase()
            when {
                nextWord in conjunctions -> pushSynthetic(' ')              // „Gemeinde- und …“
                before.isLowerCase() && nextFirst.isLowerCase() -> popChar() // Silbentrennung „Schul-abschluss“
                else -> {}                                                  // „Rathaus-Überfall“
            }
            return
        }
        if (last == '/' || last == '‐') return
        pushSynthetic(' ')
    }

    private val terminal = Regex("""[.!?:…][“”"»«’')\]]*$""")
    private val bullet = Regex("""^([•▪◦·●■\-–—*]\s|\(?\d{1,3}[.)]\s|[a-z][.)]\s)""")

    private fun continuesAcrossPage(p: RawLine, l: RawLine, body: Float): Boolean {
        if (abs(p.size - l.size) > max(0.6f, 0.06f * p.size)) return false
        if (p.size > body * 1.1f) return false
        if (abs(p.boldFrac - l.boldFrac) > 0.7f) return false
        if (terminal.containsMatchIn(p.plain)) return false
        if (bullet.containsMatchIn(l.plain)) return false
        return true
    }

    private fun breaksWithinPage(p: RawLine, l: RawLine, pitch: Float, right: Float, left: Float): Boolean {
        val r = breakReason(p, l, pitch, right, left)
        debugBreaks?.invoke("${r ?: "-"} pitch=$pitch d=${l.baseline - p.baseline} size=${l.size}/${p.size} | ${p.plain.takeLast(25)} ‖ ${l.plain.take(25)}")
        return r != null
    }

    /** Nur für Tests: Gründe für Absatzumbrüche protokollieren. */
    var debugBreaks: ((String) -> Unit)? = null

    private fun breakReason(p: RawLine, l: RawLine, pitch: Float, right: Float, left: Float): String? {
        val size = l.size
        if (abs(l.size - p.size) > max(0.6f, 0.06f * p.size)) return "abs(l.size - p.size) > max(0.6f, 0.06f *"
        if ((p.boldFrac > 0.85f && l.boldFrac < 0.15f) || (p.boldFrac < 0.15f && l.boldFrac > 0.85f)) {
            if (p.letters > 3 && l.letters > 3) return "p.letters > 3 && l.letters > 3"
        }
        val delta = l.baseline - p.baseline
        if (delta <= 0.2f * size) return "delta <= 0.2f * size"
        if (delta > pitch * 1.18f + 0.5f) return "delta > pitch * 1.18f + 0.5f"
        if (bullet.containsMatchIn(l.plain)) return "bullet.containsMatchIn(l.plain)"
        if (l.left > p.left + 1.0f * size) return "l.left > p.left + 1.0f * size"
        val colWidth = right - left
        if (colWidth > 10 * size && p.right < right - 0.2f * colWidth && terminal.containsMatchIn(p.plain)) return "colWidth > 10 * size && p.right < right "
        return null
    }

    // ---------------------------------------------------------------- Gliederung, Links

    fun readOutline(paras: List<Para>): List<OutlineEntry> {
        val out = ArrayList<OutlineEntry>()
        val root = try { doc.documentCatalog.documentOutline } catch (_: Exception) { null } ?: return out
        val byPage = paras.groupBy { it.page }
        for ((item, level) in PageOps.outlineItems(root)) {
            val title = (item.title ?: "").replace(Regex("[\\u2028\\u2029\\r\\n\\t]+"), " ").trim()
            var page = -1
            var top: Float? = null
            try {
                val p = item.findDestinationPage(doc)
                if (p != null) page = doc.pages.indexOf(p)
                val dest = item.destination ?: (item.action as? PDActionGoTo)?.destination
                if (dest is PDPageXYZDestination && dest.top >= 0) {
                    val pg = doc.getPage(page.coerceAtLeast(0))
                    top = pg.cropBox.upperRightY - dest.top
                }
            } catch (_: Exception) {}
            var offset = -1
            if (page >= 0) {
                val cands = byPage[page].orEmpty()
                var hit = if (top != null) cands.firstOrNull { it.topY >= top - 6f } else null
                // V41 (PDF 2a): Ziel knapp unter dem Seitenkopf (z. B. /XYZ 72 684 – ein Standardwert für 792 pt hohe
                // Seiten – auf einer 720 pt hohen Seite): eine kurze Kopfzeile darüber („UNITÉ 1“, „LEÇON 2“) gehört zum
                // neuen Kapitel, sonst zählte die erste Seite des Kapitels auch zum vorigen
                val h0 = hit
                if (h0 != null && top != null && top <= 90f) {
                    val before = cands.takeWhile { it !== h0 }
                    if (before.isNotEmpty() && before.size <= 2 && before.sumOf { it.end - it.start } <= 40) hit = before.first()
                }
                offset = (hit ?: cands.firstOrNull() ?: paras.firstOrNull { it.page > page })?.start ?: -1
            }
            out.add(OutlineEntry(title, level, page, offset))
        }
        return out
    }

    private fun readLinks(rd: ReflowDoc): List<LinkRange> {
        val out = ArrayList<LinkRange>()
        val byPage = HashMap<Int, ArrayList<Int>>()
        for (i in 0 until rd.length) if (rd.charPage[i] >= 0) byPage.getOrPut(rd.charPage[i]) { ArrayList() }.add(i)
        for (pi in 0 until doc.numberOfPages) {
            val chars = byPage[pi] ?: continue
            val annots = try { doc.getPage(pi).annotations } catch (_: Exception) { continue }
            for (a in annots) {
                if (a !is PDAnnotationLink) continue
                val url = (try { a.action } catch (_: Exception) { null } as? PDActionURI)?.uri ?: continue
                val r = a.rectangle ?: continue
                var s = -1; var e = -1
                for (i in chars) {
                    val (cx, cy) = Geometry.center(rd, i)
                    val inside = cx >= r.lowerLeftX - 1 && cx <= r.upperRightX + 1 && cy >= r.lowerLeftY - 1 && cy <= r.upperRightY + 1
                    if (inside) {
                        if (s < 0) s = i
                        e = i + 1
                    } else if (s >= 0 && i > e) {
                        out.add(LinkRange(s, e, url)); s = -1
                    }
                }
                if (s >= 0) out.add(LinkRange(s, e, url))
            }
        }
        return out.sortedBy { it.start }
    }

    @Suppress("unused")
    private fun unusedDest(d: PDPageDestination) = d

    companion object {
        /** Testhaken (V30): wird vor jeder Seite aufgerufen (0-basiert) und kann einen Speichermangel nachstellen. */
        @JvmStatic var testFailPage: ((Int) -> Unit)? = null
    }
}
