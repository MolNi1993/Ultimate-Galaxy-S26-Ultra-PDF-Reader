package open.pdfreader.ultimate.core

import open.pdfreader.ultimate.i18n.tr
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDOutputIntent
import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * V39 (Video 6, „Konvertieren“): PDF → Word (.docx), PowerPoint (.pptx), Excel (.xlsx), HTML, PDF/A – offline und
 * ohne fremde Bibliotheken (die Office-Formate sind ZIP-Pakete mit XML). Grundlage für Text ist der Lesemodus-Text
 * (Absätze, Überschriften, Fett/Kursiv/Größe/Farbe, Links), für Bilder die eingebetteten Bilder bzw. Seitenbilder.
 */
object Convert {

    /** Bild auf einer Seite (JPEG) mit Lage: Breite in pt und Oberkante von oben gemessen (pt). */
    data class Img(val page: Int, val jpeg: ByteArray, val wPx: Int, val hPx: Int, val wPt: Float, val hPt: Float, val topY: Float)

    private const val EMU_PER_PT = 12700L

    fun esc(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (ch in s) when {
            ch == '&' -> sb.append("&amp;"); ch == '<' -> sb.append("&lt;"); ch == '>' -> sb.append("&gt;"); ch == '"' -> sb.append("&quot;")
            ch.code < 0x20 && ch != '\t' && ch != '\n' && ch != '\r' -> {}
            ch.isSurrogate() -> sb.append(ch)
            else -> sb.append(ch)
        }
        return sb.toString()
    }

    private fun zip(out: OutputStream, parts: List<Pair<String, ByteArray>>) {
        ZipOutputStream(out).use { z ->
            for ((name, data) in parts) { z.putNextEntry(ZipEntry(name)); z.write(data); z.closeEntry() }
        }
    }

    private fun isoNow(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

    private fun coreXml(title: String) = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:dcterms="http://purl.org/dc/terms/" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><dc:title>${esc(title)}</dc:title><dc:creator>PDF Reader</dc:creator><dcterms:created xsi:type="dcterms:W3CDTF">${isoNow()}</dcterms:created></cp:coreProperties>"""

    // ================================================================== Absätze der gewählten Seiten

    /** Ein Block des Ergebnisses in Lesereihenfolge: Absatz oder Bild. */
    sealed class Block(val page: Int, val top: Float) {
        class P(page: Int, top: Float, val para: Para) : Block(page, top)
        class I(page: Int, top: Float, val img: Img) : Block(page, top)
    }

    fun blocks(rd: ReflowDoc, pages: List<Int>, images: List<Img>): List<Block> {
        val set = pages.toSet()
        val out = ArrayList<Block>()
        for (p in pages) {
            val ps = rd.paras.filter { it.page == p && it.end > it.start }.map { Block.P(p, it.topY, it) }
            val ims = images.filter { it.page == p }.map { Block.I(p, it.topY, it) }
            out.addAll((ps + ims).sortedBy { it.top })
        }
        return out.filter { it.page in set }
    }

    private fun paraText(rd: ReflowDoc, s: Int, e: Int) = rd.text.substring(s.coerceIn(0, rd.length), e.coerceIn(0, rd.length)).replace('\n', ' ')

    /** Stilabschnitte eines Absatzes (Lücken mit Standardstil gefüllt). */
    private fun runsOf(para: Para): List<StyleRun> {
        val rs = para.runs.filter { it.end > it.start }.sortedBy { it.start }
        if (rs.isEmpty()) return listOf(StyleRun(para.start, para.end, false, false, para.sizeRatio))
        val out = ArrayList<StyleRun>()
        var pos = para.start
        for (r in rs) {
            val s = max(r.start, pos); val e = minOf(r.end, para.end)
            if (s > pos) out.add(StyleRun(pos, s, false, false, para.sizeRatio))
            if (e > s) out.add(r.copy(start = s, end = e))
            pos = max(pos, e)
        }
        if (pos < para.end) out.add(StyleRun(pos, para.end, false, false, para.sizeRatio))
        return out
    }

    private fun hex(c: Int) = String.format("%06X", c and 0xFFFFFF)

    // ================================================================== Word

    fun docx(rd: ReflowDoc, pages: List<Int>, images: List<Img>, title: String, out: OutputStream) {
        val media = ArrayList<Pair<String, ByteArray>>()
        val rels = StringBuilder()
        rels.append("""<Relationship Id="rIdStyles" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        val body = StringBuilder()
        var lastPage = -1
        var imgNo = 0
        val maxW = 6.3f * 72f
        for (b in blocks(rd, pages, images)) {
            if (lastPage >= 0 && b.page != lastPage) body.append("""<w:p><w:r><w:br w:type="page"/></w:r></w:p>""")
            lastPage = b.page
            when (b) {
                is Block.P -> {
                    val para = b.para
                    val heading = para.kind == ParaKind.HEADING
                    body.append("<w:p>")
                    if (heading) body.append("""<w:pPr><w:pStyle w:val="${if (para.sizeRatio >= 1.6f) "Heading1" else "Heading2"}"/></w:pPr>""")
                    for (r in runsOf(para)) {
                        val t = paraText(rd, r.start, r.end)
                        if (t.isEmpty()) continue
                        val size = (rd.bodySize * r.sizeRatio).coerceIn(5f, 72f)
                        body.append("<w:r><w:rPr>")
                        if (r.bold || heading) body.append("<w:b/>")
                        if (r.italic) body.append("<w:i/>")
                        if (r.strike) body.append("<w:strike/>")
                        if (r.color != 0) body.append("""<w:color w:val="${hex(r.color)}"/>""")
                        body.append("""<w:sz w:val="${(size * 2).roundToInt()}"/></w:rPr><w:t xml:space="preserve">${esc(t)}</w:t></w:r>""")
                    }
                    body.append("</w:p>")
                }
                is Block.I -> {
                    imgNo++
                    val id = "rIdImg$imgNo"
                    media.add("word/media/bild$imgNo.jpeg" to b.img.jpeg)
                    rels.append("""<Relationship Id="$id" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/bild$imgNo.jpeg"/>""")
                    val scale = if (b.img.wPt > maxW) maxW / b.img.wPt else 1f
                    val cx = (b.img.wPt * scale * EMU_PER_PT).toLong(); val cy = (b.img.hPt * scale * EMU_PER_PT).toLong()
                    body.append("""<w:p><w:r><w:drawing><wp:inline distT="0" distB="0" distL="0" distR="0"><wp:extent cx="$cx" cy="$cy"/><wp:docPr id="$imgNo" name="Bild $imgNo"/><a:graphic xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:nvPicPr><pic:cNvPr id="$imgNo" name="bild$imgNo.jpeg"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed="$id"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>""")
                }
            }
        }
        val bodySz = (rd.bodySize.coerceIn(7f, 16f) * 2).roundToInt()
        val document = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"><w:body>$body<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134" w:header="709" w:footer="709" w:gutter="0"/></w:sectPr></w:body></w:document>"""
        val styles = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Calibri"/><w:sz w:val="$bodySz"/><w:lang w:val="de-DE"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="120" w:line="264" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style><w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="240" w:after="120"/><w:outlineLvl w:val="0"/></w:pPr><w:rPr><w:b/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="200" w:after="80"/><w:outlineLvl w:val="1"/></w:pPr><w:rPr><w:b/></w:rPr></w:style></w:styles>"""
        val parts = ArrayList<Pair<String, ByteArray>>()
        parts.add("[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Default Extension="jpeg" ContentType="image/jpeg"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/><Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/></Types>""".toByteArray())
        parts.add("_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/></Relationships>""".toByteArray())
        parts.add("docProps/core.xml" to coreXml(title).toByteArray())
        parts.add("word/document.xml" to document.toByteArray())
        parts.add("word/styles.xml" to styles.toByteArray())
        parts.add("word/_rels/document.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$rels</Relationships>""".toByteArray())
        parts.addAll(media)
        zip(out, parts)
    }

    // ================================================================== HTML

    fun html(rd: ReflowDoc, pages: List<Int>, images: List<Img>, title: String, out: OutputStream) {
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html>\n<html lang=\"de\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>")
            .append(esc(title)).append("</title><style>body{font-family:system-ui,-apple-system,'Segoe UI',Roboto,sans-serif;max-width:46em;margin:2em auto;padding:0 1em;line-height:1.5;color:#222}")
            .append("img{max-width:100%;height:auto;display:block;margin:1em 0}hr{border:0;border-top:1px solid #ccc;margin:2em 0}.seite{color:#999;font-size:.8em}</style></head><body>\n")
        var lastPage = -1
        val links = rd.links
        for (b in blocks(rd, pages, images)) {
            if (b.page != lastPage) { if (lastPage >= 0) sb.append("<hr>\n"); sb.append("<p class=\"seite\">Seite ${b.page + 1}</p>\n"); lastPage = b.page }
            when (b) {
                is Block.P -> {
                    val para = b.para
                    val tag = if (para.kind == ParaKind.HEADING) (if (para.sizeRatio >= 1.6f) "h1" else "h2") else "p"
                    sb.append("<$tag>")
                    for (r in runsOf(para)) {
                        val t = paraText(rd, r.start, r.end)
                        if (t.isEmpty()) continue
                        var h = esc(t)
                        links.firstOrNull { it.start <= r.start && it.end >= r.end }?.let { h = "<a href=\"${esc(it.url)}\">$h</a>" }
                        if (r.color != 0 && tag == "p") h = "<span style=\"color:#${hex(r.color)}\">$h</span>"
                        if (r.italic) h = "<i>$h</i>"
                        if (r.strike) h = "<s>$h</s>"
                        if (r.bold && tag == "p") h = "<b>$h</b>"
                        sb.append(h)
                    }
                    sb.append("</$tag>\n")
                }
                is Block.I -> sb.append("<img alt=\"Bild Seite ${b.page + 1}\" width=\"${b.img.wPt.roundToInt()}\" src=\"data:image/jpeg;base64,")
                    .append(android.util.Base64.encodeToString(b.img.jpeg, android.util.Base64.NO_WRAP)).append("\">\n")
            }
        }
        sb.append("</body></html>\n")
        out.write(sb.toString().toByteArray())
    }

    // ================================================================== Excel

    /** Zeilen einer Seite: Textzeilen der PDF, an großen Lücken in Zellen geteilt und an Spalten ausgerichtet. */
    fun rows(rd: ReflowDoc, page: Int): List<List<String>> {
        data class Cell(val x: Float, val text: String)
        val lines = LinkedHashMap<Int, MutableList<Int>>()
        for (i in 0 until rd.length) if (rd.charPage[i] == page && rd.charLine[i] >= 0) lines.getOrPut(rd.charLine[i]) { ArrayList() }.add(i)
        val rowsCells = ArrayList<List<Cell>>()
        val sortedLines = lines.values.sortedWith(compareByDescending<MutableList<Int>> { rd.charY[it.first()] }.thenBy { rd.charX[it.first()] })
        for (idx in sortedLines) {
            val chars = idx.sortedBy { rd.charX[it] }
            val cells = ArrayList<Cell>()
            val sb = StringBuilder(); var start = Float.NaN; var lastEnd = Float.NaN
            val avg = chars.map { rd.charW[it] }.filter { it > 0f }.average().toFloat().takeIf { !it.isNaN() } ?: 5f
            for (i in chars) {
                val ch = rd.text[i]
                val x = rd.charX[i]
                if (!lastEnd.isNaN() && x - lastEnd > max(10f, avg * 2.2f) && sb.isNotBlank()) { cells.add(Cell(start, sb.toString().trim())); sb.clear(); start = Float.NaN }
                if (start.isNaN() && !ch.isWhitespace()) start = x
                if (!lastEnd.isNaN() && x - lastEnd > avg * 0.25f && sb.isNotEmpty() && !sb.endsWith(" ")) sb.append(' ')
                sb.append(ch)
                lastEnd = x + rd.charW[i]
            }
            if (sb.isNotBlank()) cells.add(Cell(if (start.isNaN()) 0f else start, sb.toString().trim()))
            if (cells.isNotEmpty()) rowsCells.add(cells)
        }
        // Spaltenanfänge sammeln (Toleranz 8 pt)
        val starts = rowsCells.flatten().map { it.x }.sorted()
        val cols = ArrayList<Float>()
        for (x in starts) if (cols.isEmpty() || x - cols.last() > 8f) cols.add(x)
        return rowsCells.map { cells ->
            val row = ArrayList<String>()
            for (c in cells) {
                var ci = cols.indexOfLast { it <= c.x + 8f }.coerceAtLeast(0)
                if (ci < row.size) ci = row.size
                while (row.size < ci) row.add("")
                row.add(c.text)
            }
            row
        }
    }

    private fun colName(i: Int): String { var n = i + 1; val sb = StringBuilder(); while (n > 0) { val r = (n - 1) % 26; sb.insert(0, ('A' + r)); n = (n - 1) / 26 }; return sb.toString() }

    fun xlsx(sheets: List<Pair<String, List<List<String>>>>, title: String, out: OutputStream) {
        val parts = ArrayList<Pair<String, ByteArray>>()
        val sheetList = StringBuilder(); val wbRels = StringBuilder(); val ctOver = StringBuilder()
        for ((k, sh) in sheets.withIndex()) {
            val n = k + 1
            val name = esc(sh.first.replace(Regex("[\\\\/?*\\[\\]:]"), " ").take(31).ifBlank { tr("Seite {1}", n) })
            sheetList.append("""<sheet name="$name" sheetId="$n" r:id="rId$n"/>""")
            wbRels.append("""<Relationship Id="rId$n" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet$n.xml"/>""")
            ctOver.append("""<Override PartName="/xl/worksheets/sheet$n.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
            val data = StringBuilder()
            for ((ri, row) in sh.second.withIndex()) {
                data.append("""<row r="${ri + 1}">""")
                for ((ci, v) in row.withIndex()) {
                    if (v.isEmpty()) continue
                    val ref = colName(ci) + (ri + 1)
                    val num = v.replace(" ", "").replace(".", "").replace(',', '.').toDoubleOrNull()
                        ?.takeIf { Regex("^-?[0-9][0-9.]*(,[0-9]+)?$").matches(v.replace(" ", "")) }
                    if (num != null) data.append("""<c r="$ref"><v>$num</v></c>""")
                    else data.append("""<c r="$ref" t="inlineStr"><is><t xml:space="preserve">${esc(v)}</t></is></c>""")
                }
                data.append("</row>")
            }
            parts.add("xl/worksheets/sheet$n.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>$data</sheetData></worksheet>""".toByteArray())
        }
        parts.add(0, "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>$ctOver<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/></Types>""".toByteArray())
        parts.add(1, "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/></Relationships>""".toByteArray())
        parts.add("docProps/core.xml" to coreXml(title).toByteArray())
        parts.add("xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>$sheetList</sheets></workbook>""".toByteArray())
        parts.add("xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$wbRels</Relationships>""".toByteArray())
        zip(out, parts)
    }

    // ================================================================== PowerPoint

    /** Je Seite eine Folie mit dem Seitenbild; Foliengröße nach dem Seitenformat der ersten Seite (Breite 10 Zoll). */
    fun pptx(slides: List<Img>, title: String, out: OutputStream) {
        require(slides.isNotEmpty())
        val first = slides.first()
        val sw = 9144000L
        val sh = (sw * first.hPt / first.wPt).toLong().coerceIn(914400L, 51206400L)
        val ns = """xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main""""
        val grp = """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>"""
        val parts = ArrayList<Pair<String, ByteArray>>()
        val ctSlides = StringBuilder(); val presRels = StringBuilder(); val sldIds = StringBuilder()
        presRels.append("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>""")
        presRels.append("""<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="theme/theme1.xml"/>""")
        for ((k, img) in slides.withIndex()) {
            val n = k + 1
            // Bild einpassen (Seitenverhältnis wahren, zentrieren)
            val ratio = img.hPt / img.wPt
            var cx = sw; var cy = (sw * ratio).toLong()
            if (cy > sh) { cy = sh; cx = (sh / ratio).toLong() }
            val ox = (sw - cx) / 2; val oy = (sh - cy) / 2
            parts.add("ppt/media/seite$n.jpeg" to img.jpeg)
            parts.add("ppt/slides/slide$n.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld $ns><p:cSld><p:spTree>$grp<p:pic><p:nvPicPr><p:cNvPr id="2" name="Seite ${img.page + 1}"/><p:cNvPicPr><a:picLocks noChangeAspect="1"/></p:cNvPicPr><p:nvPr/></p:nvPicPr><p:blipFill><a:blip r:embed="rId2"/><a:stretch><a:fillRect/></a:stretch></p:blipFill><p:spPr><a:xfrm><a:off x="$ox" y="$oy"/><a:ext cx="$cx" cy="$cy"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic></p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>""".toByteArray())
            parts.add("ppt/slides/_rels/slide$n.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/seite$n.jpeg"/></Relationships>""".toByteArray())
            ctSlides.append("""<Override PartName="/ppt/slides/slide$n.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")
            presRels.append("""<Relationship Id="rId${n + 2}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide$n.xml"/>""")
            sldIds.append("""<p:sldId id="${255 + n}" r:id="rId${n + 2}"/>""")
        }
        parts.add(0, "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Default Extension="jpeg" ContentType="image/jpeg"/><Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/><Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/><Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/><Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>$ctSlides<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/></Types>""".toByteArray())
        parts.add(1, "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/></Relationships>""".toByteArray())
        parts.add("docProps/core.xml" to coreXml(title).toByteArray())
        parts.add("ppt/presentation.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentation $ns saveSubsetFonts="1"><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst><p:sldIdLst>$sldIds</p:sldIdLst><p:sldSz cx="$sw" cy="$sh"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>""".toByteArray())
        parts.add("ppt/_rels/presentation.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$presRels</Relationships>""".toByteArray())
        parts.add("ppt/slideMasters/slideMaster1.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldMaster $ns><p:cSld><p:bg><p:bgRef idx="1001"><a:schemeClr val="bg1"/></p:bgRef></p:bg><p:spTree>$grp</p:spTree></p:cSld><p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/><p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst><p:txStyles><p:titleStyle><a:lvl1pPr><a:defRPr sz="4400"/></a:lvl1pPr></p:titleStyle><p:bodyStyle><a:lvl1pPr><a:defRPr sz="2800"/></a:lvl1pPr></p:bodyStyle><p:otherStyle><a:lvl1pPr><a:defRPr sz="1800"/></a:lvl1pPr></p:otherStyle></p:txStyles></p:sldMaster>""".toByteArray())
        parts.add("ppt/slideMasters/_rels/slideMaster1.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/></Relationships>""".toByteArray())
        parts.add("ppt/slideLayouts/slideLayout1.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldLayout $ns type="blank" preserve="1"><p:cSld name="Leer"><p:spTree>$grp</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>""".toByteArray())
        parts.add("ppt/slideLayouts/_rels/slideLayout1.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/></Relationships>""".toByteArray())
        parts.add("ppt/theme/theme1.xml" to THEME.toByteArray())
        zip(out, parts)
    }

    private const val THEME = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="PDF Reader"><a:themeElements><a:clrScheme name="Office"><a:dk1><a:sysClr val="windowText" lastClr="000000"/></a:dk1><a:lt1><a:sysClr val="window" lastClr="FFFFFF"/></a:lt1><a:dk2><a:srgbClr val="1F497D"/></a:dk2><a:lt2><a:srgbClr val="EEECE1"/></a:lt2><a:accent1><a:srgbClr val="4F81BD"/></a:accent1><a:accent2><a:srgbClr val="C0504D"/></a:accent2><a:accent3><a:srgbClr val="9BBB59"/></a:accent3><a:accent4><a:srgbClr val="8064A2"/></a:accent4><a:accent5><a:srgbClr val="4BACC6"/></a:accent5><a:accent6><a:srgbClr val="F79646"/></a:accent6><a:hlink><a:srgbClr val="0000FF"/></a:hlink><a:folHlink><a:srgbClr val="800080"/></a:folHlink></a:clrScheme><a:fontScheme name="Office"><a:majorFont><a:latin typeface="Calibri"/><a:ea typeface=""/><a:cs typeface=""/></a:majorFont><a:minorFont><a:latin typeface="Calibri"/><a:ea typeface=""/><a:cs typeface=""/></a:minorFont></a:fontScheme><a:fmtScheme name="Office"><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst><a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="25400"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="38100"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst><a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst><a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst></a:fmtScheme></a:themeElements><a:objectDefaults/><a:extraClrSchemeLst/></a:theme>"""

    // ================================================================== Bilder als ZIP

    fun zipFiles(files: List<Pair<String, ByteArray>>, out: OutputStream) = zip(out, files)

    // ================================================================== PDF/A

    /**
     * Archivfassung PDF/A-2b: Farbprofil (sRGB) als OutputIntent, XMP-Metadaten mit Kennzeichnung, Anmerkungen druckbar,
     * nicht erlaubte Inhalte entfernt (JavaScript, eingebettete Dateien, Ton-/Film-Anmerkungen, Verschlüsselung).
     * Rückgabe: Hinweise (z. B. nicht eingebettete Schriften – dann ist die Datei nicht streng konform).
     */
    fun pdfa(doc: PDDocument, icc: ByteArray, title: String): List<String> {
        val notes = ArrayList<String>()
        doc.isAllSecurityToBeRemoved = true
        val cat = doc.documentCatalog
        doc.version = 1.7f
        // JavaScript und eingebettete Dateien
        cat.names?.let { names ->
            if (names.cosObject.containsKey(COSName.JAVA_SCRIPT)) { names.cosObject.removeItem(COSName.JAVA_SCRIPT); notes.add(tr("JavaScript entfernt")) }
            if (names.cosObject.containsKey(COSName.EMBEDDED_FILES)) { names.cosObject.removeItem(COSName.EMBEDDED_FILES); notes.add(tr("Eingebettete Dateien entfernt (in PDF/A-2 nicht erlaubt)")) }
        }
        (cat.cosObject.getDictionaryObject(COSName.OPEN_ACTION) as? COSDictionary)?.let { if (it.getNameAsString(COSName.S) == "JavaScript") cat.cosObject.removeItem(COSName.OPEN_ACTION) }
        cat.acroForm?.let { it.cosObject.removeItem(COSName.getPDFName("NeedAppearances")); it.cosObject.removeItem(COSName.getPDFName("XFA")) }
        var removedAnn = 0
        val fonts = LinkedHashSet<String>()
        for (p in doc.pages) {
            val keep = p.annotations.filter { a ->
                val bad = a.subtype in setOf("FileAttachment", "Sound", "Movie", "Screen", "3D", "RichMedia")
                if (bad) removedAnn++
                !bad
            }
            for (a in keep) { a.isPrinted = true; a.isHidden = false; a.isInvisible = false; a.isNoView = false }
            if (keep.size != p.annotations.size) p.annotations = keep
            try {
                val res = p.resources
                for (n in res.fontNames) {
                    val f = try { res.getFont(n) } catch (_: Exception) { null } ?: continue
                    if (!f.isEmbedded) fonts.add(f.name ?: n.name)
                }
            } catch (_: Exception) {}
        }
        if (removedAnn > 0) notes.add(tr("{1} Anhang-/Ton-Anmerkung(en) entfernt (in PDF/A nicht erlaubt)", removedAnn))
        // Farbprofil
        if (cat.outputIntents.none { (it.cosObject as? COSDictionary)?.getNameAsString(COSName.S) == "GTS_PDFA1" }) {
            val oi = PDOutputIntent(doc, ByteArrayInputStream(icc))
            oi.info = "sRGB IEC61966-2.1"; oi.outputCondition = "sRGB"; oi.outputConditionIdentifier = "sRGB IEC61966-2.1"; oi.registryName = "http://www.color.org"
            cat.addOutputIntent(oi)
        }
        // XMP-Metadaten
        val now = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT).format(Date())
        val info = doc.documentInformation
        val t = (info.title ?: title).let { esc(it) }
        val xmp = """<?xpacket begin="${'﻿'}" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
<rdf:Description rdf:about="" xmlns:pdfaid="http://www.aiim.org/pdfa/ns/id/"><pdfaid:part>2</pdfaid:part><pdfaid:conformance>B</pdfaid:conformance></rdf:Description>
<rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:format>application/pdf</dc:format><dc:title><rdf:Alt><rdf:li xml:lang="x-default">$t</rdf:li></rdf:Alt></dc:title>${info.author?.let { "<dc:creator><rdf:Seq><rdf:li>${esc(it)}</rdf:li></rdf:Seq></dc:creator>" } ?: ""}</rdf:Description>
<rdf:Description rdf:about="" xmlns:xmp="http://ns.adobe.com/xap/1.0/"><xmp:CreatorTool>PDF Reader</xmp:CreatorTool><xmp:ModifyDate>$now</xmp:ModifyDate><xmp:MetadataDate>$now</xmp:MetadataDate></rdf:Description>
<rdf:Description rdf:about="" xmlns:pdf="http://ns.adobe.com/pdf/1.3/"><pdf:Producer>PDF Reader (PDFBox)</pdf:Producer></rdf:Description>
</rdf:RDF></x:xmpmeta>
<?xpacket end="w"?>"""
        info.title = info.title ?: title
        info.producer = "PDF Reader (PDFBox)"
        info.modificationDate = java.util.Calendar.getInstance()
        val md = PDMetadata(doc, ByteArrayInputStream(xmp.toByteArray(Charsets.UTF_8)))
        cat.metadata = md
        // Dokument-ID (Pflicht für PDF/A)
        if (doc.document.trailer.getDictionaryObject(COSName.ID) == null) {
            val id = java.security.MessageDigest.getInstance("MD5").digest((title + now).toByteArray())
            doc.document.trailer.setItem(COSName.ID, COSArray().apply { add(com.tom_roush.pdfbox.cos.COSString(id)); add(com.tom_roush.pdfbox.cos.COSString(id)) })
        }
        if (fonts.isNotEmpty()) notes.add(tr("Nicht eingebettete Schriften (streng genommen nicht PDF/A-konform): {1}{2}", fonts.take(6).joinToString(), if (fonts.size > 6) " …" else ""))
        return notes
    }
}
