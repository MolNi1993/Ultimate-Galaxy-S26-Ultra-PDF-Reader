package open.pdfreader.ultimate.core

import open.pdfreader.ultimate.i18n.tr
import android.graphics.Color
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import android.graphics.Bitmap
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.json.JSONObject
import java.io.InputStream
import java.util.Calendar
import kotlin.math.max
import kotlin.math.min

/**
 * Formen, Freihand, Textfelder, Haftnotizen, Einfügehinweise und Bereichsmarkierungen als PDF-Anmerkungen
 * (Ink, Square, Circle, Line, Polygon, PolyLine, FreeText, Text, Caret, Highlight) lesen und schreiben –
 * jeweils mit eigenem Darstellungsstrom (/AP), damit jede PDF-App sie gleich anzeigt.
 */
class PdfShapes(
    private val doc: PDDocument,
    private val fonts: (String) -> InputStream?,
    private val log: (String) -> Unit = {},
) {
    private val annots = HashMap<String, Pair<Int, COSDictionary>>()
    /** V38: eingebettete Datei (/FS) bzw. Tonobjekt (/Sound) je Anhang-/Audio-Form – bleibt beim Ändern, Löschen und Wiederherstellen erhalten. */
    private val media = HashMap<String, COSBase>()
    /** V38: Datei im App-Speicher zu einem Blob-Namen (neue Anhänge und Aufnahmen bis zum ersten Speichern). */
    var blobs: ((String) -> java.io.File?)? = null
    private val fontCache = HashMap<String, PDFont>()

    /** V4: Zugriff auf eingefügte Bilder (App-Speicher). */
    interface ImageAccess { fun load(name: String): Bitmap?; fun store(bmp: Bitmap): String }
    var images: ImageAccess? = null

    /** Liest alle unterstützten Formen; areaCandidates = Highlight-Anmerkungen ohne Textbezug (aus PdfMarks). */
    fun read(areaCandidates: Collection<Pair<Int, COSDictionary>>): List<Shape> {
        annots.clear(); media.clear()
        val out = ArrayList<Shape>()
        val areaSet = areaCandidates.map { it.second }.toHashSet()
        for (pi in 0 until doc.numberOfPages) {
            val list = try { doc.getPage(pi).annotations } catch (_: Exception) { continue }
            for ((ai, a) in list.withIndex()) {
                val d = a.cosObject
                val sub = a.subtype ?: continue
                val isArea = sub == "Highlight" && d in areaSet
                if (sub !in HANDLED && !isArea) continue
                // V38: Links, Dateianhänge und Töne nur, wenn sie von dieser App stammen (fremde bleiben unverändert)
                if (sub in MEDIA_SUBTYPES && !ownMedia(d)) continue
                if (sub == "Stamp" && !importsStamp(d)) continue   // fremde Stempel bleiben unverändert (V17: außer Xodo-Ausfüllzeichen/Unterschriften)
                var s = try { parse(pi, ai, a, isArea) } catch (e: Exception) { log("Anmerkung S.${pi + 1} nicht lesbar: $e"); null } ?: continue
                s = withExtras(s, d)
                var id = s.id
                if (annots.containsKey(id)) id = "$id~${pi + 1}.$ai"
                annots[id] = pi to d
                (d.getItem(FS_KEY) ?: d.getItem(SOUND_KEY))?.takeIf { s.kind == ShapeKind.ATTACH || s.kind == ShapeKind.SOUND || s.kind == ShapeKind.AUDIO_BTN }?.let { media[id] = it }
                out.add(s.copy(id = id))
            }
        }
        log("Formen gelesen: ${out.size}")
        return out
    }

    /** V16: Zusatzangaben (Notizsymbol, Ausrichtung, Legende, Druck) aus LMData bzw. aus den PDF-Standardschlüsseln. */
    private fun withExtras(s0: Shape, d: COSDictionary): Shape {
        var s = s0
        if (s.data.isBlank() && s.kind != ShapeKind.IMAGE && s.kind != ShapeKind.STAMP && s.kind != ShapeKind.SIGNATURE)
            d.getString(KEY_DATA)?.let { s = s.copy(data = it) }
        if (s.kind == ShapeKind.NOTE && ShapeData.str(s.data, "icon") == null) {
            val nm = d.getNameAsString(COSName.NAME)
            if (nm != null && nm != "Comment") s = s.copy(data = ShapeData.with(s.data, "icon" to nm))
        }
        // V17: Strichstil, Wolkenrand, Linienenden aus den PDF-Standardschlüsseln (z. B. von Xodo)
        val bsd = d.getDictionaryObject(COSName.BS) as? COSDictionary
        if (s.kind != ShapeKind.INK && s.kind != ShapeKind.FREETEXT && (bsd?.getDictionaryObject(COSName.S) as? COSName)?.name == "D" && !ShapeData.obj(s.data).has("dash"))
            s = s.copy(data = ShapeData.with(s.data, "dash" to 1))
        if ((s.kind == ShapeKind.RECT || s.kind == ShapeKind.ELLIPSE) && ((d.getDictionaryObject(COSName.getPDFName("BE")) as? COSDictionary)?.getDictionaryObject(COSName.S) as? COSName)?.name == "C")
            s = s.copy(data = ShapeData.with(s.data, "cloud" to 1))
        // V34: Spoiler auch ohne LMData erkennen (Betreff „Spoiler“, z. B. nach Bearbeitung in einer anderen App)
        if (s.kind == ShapeKind.RECT && !ShapeData.spoiler(s) && d.getString(COSName.getPDFName("Subj")) == SPOILER_SUBJECT)
            s = s.copy(data = ShapeData.asSpoiler(s.data))
        if (s.kind == ShapeKind.POLYLINE && Measure.info(s) == null && !ShapeData.obj(s.data).has("le")) (d.getDictionaryObject(COSName.getPDFName("LE")) as? COSArray)?.let { le ->
            val st = (le.getObject(0) as? COSName)?.name; val en = (le.getObject(1) as? COSName)?.name
            s = s.copy(data = ShapeData.with(s.data, "ls" to st.takeIf { it != null && it != "None" && it in ShapeData.LINE_ENDS }, "le" to en.takeIf { it != null && it != "None" && it in ShapeData.LINE_ENDS }))
        }
        if (s.kind == ShapeKind.FREETEXT) {
            if (!ShapeData.obj(s.data).has("ha")) { val q = d.getInt(COSName.Q, 0); if (q in 1..2) s = s.copy(data = ShapeData.with(s.data, "ha" to q)) }
            // V17: Xodo-Datum („pdftron_freetext_date“) und Text mit Zeichenabstand („pdftron_freetext_fill“)
            d.getString(COSName.getPDFName("TrnCustomData"))?.let { js -> try {
                val o = JSONObject(js)
                if (o.has("pdftron_freetext_date") && ShapeData.dateFormat(s) == null) {
                    val pat = open.pdfreader.ultimate.ui.DateFormats.fromXodo(o.optString("pdftron_freetext_date"))
                    val ts = try { java.text.SimpleDateFormat(pat.replace("MMM.", "MMM'.'"), open.pdfreader.ultimate.ui.DateFormats.locale(pat)).parse(s.text.trim())?.time } catch (_: Exception) { null }
                    s = s.copy(data = ShapeData.with(s.data, "date" to pat, "ts" to (ts ?: s.created)))
                }
                if (o.has("pdftron_freetext_fill") && ShapeData.spacing(s) == null)
                    s = s.copy(data = ShapeData.with(s.data, "spacing" to (o.optString("pdftron_freetext_fill").toDoubleOrNull() ?: 0.0)))
            } catch (_: Exception) {} }
            d.getString(COSName.getPDFName("DS"))?.let { ds ->
                val b = ds.contains("font-weight:bold"); val i = ds.contains("font-style:italic"); val u = ds.contains("underline")
                if ((b || i || u) && !ShapeData.rich(s)) s = s.copy(data = ShapeData.with(s.data, "rich" to 1, "b" to (if (b) 1 else null), "i" to (if (i) 1 else null), "u" to (if (u) 1 else null)))
            }
            if (ShapeData.callout(s) == null) floats(d, "CL")?.takeIf { it.size >= 4 }?.let { cl ->
                // /CL: Pfeilspitze, (Knick,) Ende am Kasten
                val pts = if (cl.size >= 6) floatArrayOf(cl[0], cl[1], cl[2], cl[3]) else floatArrayOf(cl[0], cl[1], cl[2], cl[3])
                // Kasten = /Rect minus /RD
                val rd = floats(d, "RD")
                val box = if (rd != null && rd.size == 4) s.bounds().let { b -> b } else s.bounds()
                s = s.copy(data = ShapeData.withCallout(s.data, pts), pts = listOf(box))
            }
        }
        return s
    }

    private fun floats(d: COSDictionary, key: String): FloatArray? =
        (d.getDictionaryObject(COSName.getPDFName(key)) as? COSArray)?.toFloatArray()

    private fun parse(pi: Int, ai: Int, a: PDAnnotation, isArea: Boolean): Shape? {
        val d = a.cosObject
        val r = a.rectangle ?: return null
        val rect = floatArrayOf(r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.upperRightY)
        val color = PdfMarks.colorOf(a.color)
        val mk = a as? PDAnnotationMarkup
        val opacity = (mk?.constantOpacity ?: 1f).coerceIn(0.05f, 1f)
        val bs = d.getDictionaryObject(COSName.BS) as? COSDictionary
        val width = (bs?.getDictionaryObject(COSName.W) as? COSNumber)?.floatValue() ?: 1f
        val ic = floats(d, "IC")?.let { colorOfArray(it) }
        val created = d.getDate(COSName.CREATION_DATE)?.timeInMillis ?: 0L
        val modified = d.getDate(COSName.M)?.timeInMillis ?: created
        val id = a.annotationName?.takeIf { it.isNotBlank() } ?: "pdf-s-$pi-$ai"
        val author = mk?.titlePopup ?: ""
        val contents = a.contents ?: ""
        // Rand-Differenz (/RD) bei Rechteck/Kreis berücksichtigen
        val rd = floats(d, "RD")
        val inner = if (rd != null && rd.size == 4) floatArrayOf(rect[0] + rd[0], rect[1] + rd[1], rect[2] - rd[2], rect[3] - rd[3]) else rect
        val hl = d.getBoolean(KEY_HIGHLIGHTER, false)
        val base = Shape(id, ShapeKind.RECT, pi, listOf(inner), color, ic, opacity, width, contents, author = author, created = created, modified = modified)
        return when {
            isArea -> {
                val q = floats(d, "QuadPoints")
                val b = if (q != null && q.size >= 8) Geometry.bounds((0 until q.size / 8).map { q.copyOfRange(it * 8, it * 8 + 8) }) else rect
                base.copy(kind = ShapeKind.AREA, pts = listOf(b), width = 0f)
            }
            a.subtype == "Ink" -> {
                val inkList = d.getDictionaryObject(COSName.getPDFName("InkList")) as? COSArray ?: return null
                val strokes = (0 until inkList.size()).mapNotNull { (inkList.getObject(it) as? COSArray)?.toFloatArray()?.takeIf { s -> s.size >= 2 } }
                if (strokes.isEmpty()) return null
                base.copy(kind = ShapeKind.INK, pts = strokes, highlighter = hl, fill = null)
            }
            a.subtype == "Square" -> base.copy(kind = ShapeKind.RECT)
            a.subtype == "Circle" -> base.copy(kind = ShapeKind.ELLIPSE)
            a.subtype == "Line" -> {
                val l = floats(d, "L") ?: return null
                val le = d.getDictionaryObject(COSName.getPDFName("LE")) as? COSArray
                val end = (le?.getObject(1) as? COSName)?.name ?: "None"
                val start = (le?.getObject(0) as? COSName)?.name ?: "None"
                // V17: alle Linienenden übernehmen; klassischer Pfeil (nur Ende „OpenArrow“) bleibt ein Pfeil
                val arrow = start == "None" && end == "OpenArrow"
                var data = d.getString(KEY_DATA) ?: ""
                if (!arrow && !data.contains("measure")) data = ShapeData.with(data, "ls" to start.takeIf { it != "None" && it in ShapeData.LINE_ENDS },
                    "le" to end.takeIf { it != "None" && it in ShapeData.LINE_ENDS })
                base.copy(kind = if (arrow) ShapeKind.ARROW else ShapeKind.LINE, pts = listOf(l.copyOf(4)), data = data,
                    text = if (d.getString(KEY_DATA)?.contains("measure") == true) "" else contents)
            }
            a.subtype == "Polygon" || a.subtype == "PolyLine" -> {
                val v = floats(d, "Vertices") ?: return null
                val be = d.getDictionaryObject(COSName.getPDFName("BE")) as? COSDictionary
                val cloudy = (be?.getDictionaryObject(COSName.S) as? COSName)?.name == "C"
                val kind = when { a.subtype == "PolyLine" -> ShapeKind.POLYLINE; cloudy -> ShapeKind.CLOUD; else -> ShapeKind.POLYGON }
                base.copy(kind = kind, pts = listOf(v), data = d.getString(KEY_DATA) ?: "", text = if (d.getString(KEY_DATA)?.contains("measure") == true) "" else contents)
            }
            a.subtype == "FreeText" -> {
                val da = d.getString(COSName.DA) ?: ""
                val size = Regex("""([\d.]+)\s+Tf""").find(da)?.groupValues?.get(1)?.toFloatOrNull() ?: 12f
                val rgb = Regex("""([\d.]+)\s+([\d.]+)\s+([\d.]+)\s+rg""").find(da)?.groupValues
                // V16: Xodo/Acrobat schreiben die Textfarbe zusätzlich als Rich-Text-Stil (/DS „color:#RRGGBB“)
                val ds = d.getString(COSName.getPDFName("DS"))?.let { Regex("""color:\s*#([0-9A-Fa-f]{6})""").find(it)?.groupValues?.get(1) }
                val tc = ds?.let { (0xFF000000 or it.toLong(16)).toInt() }
                    ?: if (rgb != null) Color.rgb((rgb[1].toFloat() * 255).toInt(), (rgb[2].toFloat() * 255).toInt(), (rgb[3].toFloat() * 255).toInt()) else Color.BLACK
                val font = d.getString(KEY_FONT) ?: "Sans"
                // Randfarbe: eigene Angabe, sonst /LineColor (Xodo), sonst RG im /DA, sonst /C
                val rgStroke = Regex("""([\d.]+)\s+([\d.]+)\s+([\d.]+)\s+RG""").find(da)?.groupValues
                val border = floats(d, "LMBorder")?.let { colorOfArray(it) }
                    ?: floats(d, "LineColor")?.takeIf { it.size >= 3 }?.let { colorOfArray(it) }
                    ?: rgStroke?.let { Color.rgb((it[1].toFloat() * 255).toInt(), (it[2].toFloat() * 255).toInt(), (it[3].toFloat() * 255).toInt()) }
                    ?: color
                val bg = floats(d, "IC")?.let { colorOfArray(it) } ?: (if (d.containsKey(COSName.C)) color else null)
                base.copy(kind = ShapeKind.FREETEXT, color = border, fill = bg, fontSize = size, textColor = tc, font = font,
                    width = if (bs == null) 0f else width)
            }
            a.subtype == "Text" -> base.copy(kind = ShapeKind.NOTE, pts = listOf(floatArrayOf(rect[0], rect[3] - 22f, rect[0] + 22f, rect[3])))
            a.subtype == "Caret" -> base.copy(kind = ShapeKind.CARET, irt = (d.getDictionaryObject(COSName.getPDFName("IRT")) as? COSDictionary)?.getString(COSName.NM))
            a.subtype == "Stamp" -> {
                // V17: Ausfüllzeichen (Xodo/Acrobat) und Xodo-Unterschriften als bearbeitbare Formen
                fillMarkOf(d)?.let { fm ->
                    return base.copy(kind = ShapeKind.STAMP, pts = listOf(rect), color = apStrokeColor(d) ?: Color.BLACK, fill = null, width = 1f,
                        data = JSONObject().put("fill", fm).toString(), text = contents)
                }
                if (!d.containsKey(KEY_DATA) && d.containsKey(SIG_STAMP)) {
                    val bmp = extractImage(d) ?: return null
                    val name = images?.store(bmp) ?: return null
                    return base.copy(kind = ShapeKind.SIGNATURE, pts = listOf(rect), color = Color.BLACK, fill = null, width = 1f,
                        data = JSONObject().put("signatureImage", name).put("w", bmp.width.toDouble()).put("h", bmp.height.toDouble()).toString(), text = contents)
                }
                val data = d.getString(KEY_DATA) ?: return null
                val o = try { JSONObject(data) } catch (_: Exception) { JSONObject() }
                when {
                    o.optString("signatureImage").isNotBlank() -> {
                        var name = o.optString("signatureImage")
                        if (images?.load(name) == null) extractImage(d)?.let { bmp -> images?.store(bmp)?.let { name = it } }
                        base.copy(kind = ShapeKind.SIGNATURE, pts = listOf(rect), data = o.put("signatureImage", name).toString(), text = "")
                    }
                    o.has("img") -> {
                        var name = o.optString("img")
                        if (images?.load(name) == null) extractImage(d)?.let { bmp -> images?.store(bmp)?.let { name = it } }
                        base.copy(kind = ShapeKind.IMAGE, pts = listOf(rect), data = JSONObject().put("img", name).toString(), text = "")
                    }
                    o.has("title") -> base.copy(kind = ShapeKind.STAMP, pts = listOf(rect), data = data, text = "")
                    else -> base.copy(kind = ShapeKind.SIGNATURE, pts = listOf(rect), data = data, text = "")
                }
            }
            // V38: eigene Links, Anhänge und Töne
            // V39: Text-Link (eigene Kennung „tlink“) – Zeilenrechtecke aus /QuadPoints
            // V40: Audio-Button
            a.subtype == "Link" && ShapeData.str(d.getString(KEY_DATA) ?: "", "lmk") == "abtn" ->
                base.copy(kind = ShapeKind.AUDIO_BTN, pts = listOf(rect), width = 1f, data = d.getString(KEY_DATA) ?: "")
            a.subtype == "Link" && ShapeData.str(d.getString(KEY_DATA) ?: "", "lmk") == "tlink" -> {
                val q = floats(d, "QuadPoints")
                val rects = if (q != null && q.size >= 8) (0 until q.size / 8).map { Geometry.bounds(listOf(q.copyOfRange(it * 8, it * 8 + 8))) } else listOf(rect)
                base.copy(kind = ShapeKind.TEXT_LINK, pts = rects, width = 0f, fill = null, data = d.getString(KEY_DATA) ?: "")
            }
            a.subtype == "Link" -> {
                val w = (bs?.getDictionaryObject(COSName.W) as? COSNumber)?.floatValue()
                    ?: (d.getDictionaryObject(COSName.getPDFName("Border")) as? COSArray)?.toFloatArray()?.getOrNull(2) ?: 1f
                base.copy(kind = ShapeKind.LINK, pts = listOf(rect), width = w, fill = null, data = d.getString(KEY_DATA) ?: "")
            }
            a.subtype == "FileAttachment" -> base.copy(kind = ShapeKind.ATTACH, pts = listOf(rect), fill = null, data = d.getString(KEY_DATA) ?: "")
            a.subtype == "Sound" -> base.copy(kind = ShapeKind.SOUND, pts = listOf(rect), fill = null, data = d.getString(KEY_DATA) ?: "")
            a.subtype == "Redact" -> {
                val q = floats(d, "QuadPoints")
                val rects = if (q != null && q.size >= 8) (0 until q.size / 8).map { Geometry.bounds(listOf(q.copyOfRange(it * 8, it * 8 + 8))) } else listOf(rect)
                base.copy(kind = ShapeKind.REDACT, pts = rects, fill = floats(d, "IC")?.let { colorOfArray(it) } ?: Color.BLACK,
                    text = d.getString(COSName.getPDFName("OverlayText")) ?: "", width = 0f)
            }
            else -> null
        }
    }

    private fun colorOfArray(c: FloatArray): Int? = when (c.size) {
        1 -> Color.rgb((c[0] * 255).toInt(), (c[0] * 255).toInt(), (c[0] * 255).toInt())
        3 -> Color.rgb((c[0] * 255).toInt(), (c[1] * 255).toInt(), (c[2] * 255).toInt())
        4 -> Color.rgb(((1 - c[0]) * (1 - c[3]) * 255).toInt(), ((1 - c[1]) * (1 - c[3]) * 255).toInt(), ((1 - c[2]) * (1 - c[3]) * 255).toInt())
        else -> null
    }

    // ------------------------------------------------------------------ Schreiben

    fun apply(changed: Collection<Shape>, deletedIds: Collection<String>, markDicts: (String) -> COSDictionary?): Int {
        // Teilschriften werden beim Speichern einmalig eingebettet (danach ist das Schriftobjekt verbraucht) → je Speichervorgang neu laden
        fontCache.clear()
        for (id in deletedIds) remove(id)
        var n = 0
        for (s in changed) {
            val old = annots[s.id]?.second
            remove(s.id)
            if (s.page !in 0 until doc.numberOfPages) continue
            val page = doc.getPage(s.page)
            val d = build(s, old, markDicts)
            val ann = PDAnnotation.createAnnotation(d)
            ann.page = page
            val list = page.annotations
            list.add(ann)
            page.annotations = list
            annots[s.id] = s.page to d
            n++
        }
        return n
    }

    fun remove(id: String) {
        val (pi, dict) = annots.remove(id) ?: return
        val page = doc.getPage(pi)
        val cur = page.annotations
        val keep = cur.filter { a -> a.cosObject !== dict && !(a is PDAnnotationPopup && a.cosObject.getDictionaryObject(COSName.PARENT) === dict) }
        if (keep.size != cur.size) page.annotations = keep
    }

    fun dictOf(id: String): COSDictionary? = annots[id]?.second

    private fun arr(vararg v: Float) = COSArray().apply { setFloatArray(v) }

    private fun build(s: Shape, old: COSDictionary?, markDicts: (String) -> COSDictionary?): COSDictionary {
        val d = COSDictionary()
        d.setItem(COSName.TYPE, COSName.ANNOT)
        d.setName(COSName.SUBTYPE, s.kind.subtype)
        val ob = s.outerBounds()
        d.setItem(COSName.RECT, PDRectangle(ob[0], ob[1], ob[2] - ob[0], ob[3] - ob[1]).cosArray)
        val c = PdfMarks.rgb(s.color)
        d.setItem(COSName.C, arr(c[0], c[1], c[2]))
        d.setFloat(COSName.getPDFName("CA"), s.opacity)
        d.setFloat(COSName.getPDFName("ca"), s.opacity)
        d.setString(COSName.NM, s.id)
        d.setInt(COSName.F, 4)
        val now = Calendar.getInstance()
        d.setDate(COSName.CREATION_DATE, old?.getDate(COSName.CREATION_DATE) ?: cal(s.created, now))
        d.setDate(COSName.M, cal(s.modified, now))
        if (s.author.isNotBlank()) d.setString(COSName.T, s.author)
        if (s.text.isNotBlank()) d.setString(COSName.CONTENTS, s.text)
        // V17: Strichstil „gestrichelt“ (/S /D mit /D-Muster)
        val dashed = ShapeData.dash(s) == 1
        val bs = COSDictionary().apply {
            setFloat(COSName.W, s.width); setName(COSName.S, if (dashed) "D" else "S")
            if (dashed) setItem(COSName.D, arr(*Geo.dashPattern(s.width)))
        }
        val b = s.bounds()
        // V16: Zusatzangaben aller Formen in LMData (Bild/Stempel/Unterschrift schreiben ihre Daten unten selbst)
        if (s.data.isNotBlank()) d.setString(KEY_DATA, s.data)
        when (s.kind) {
            ShapeKind.INK -> {
                d.setItem(COSName.getPDFName("InkList"), COSArray().apply { s.pts.forEach { add(arr(*it)) } })
                d.setItem(COSName.BS, bs)
                if (s.highlighter) d.setBoolean(KEY_HIGHLIGHTER, true)
            }
            ShapeKind.RECT, ShapeKind.ELLIPSE -> {
                d.setItem(COSName.BS, bs)
                // V34: Spoiler – Betreff, damit andere Apps (Xodo) „Spoiler“ statt „Rechteck“ zeigen
                if (ShapeData.spoiler(s)) d.setString(COSName.getPDFName("Subj"), SPOILER_SUBJECT)
                s.fill?.let { f -> val fc = PdfMarks.rgb(f); d.setItem(COSName.getPDFName("IC"), arr(fc[0], fc[1], fc[2])) }
                d.setItem(COSName.getPDFName("RD"), arr(b[0] - ob[0], b[1] - ob[1], ob[2] - b[2], ob[3] - b[3]))
                // V17: Wolkenrand (Xodo „Strichstil“ → Wolke)
                if (ShapeData.cloudy(s)) d.setItem(COSName.getPDFName("BE"), COSDictionary().apply { setName(COSName.S, "C"); setFloat(COSName.getPDFName("I"), 1f) })
            }
            ShapeKind.LINE, ShapeKind.ARROW -> {
                val p = s.pts[0]
                d.setItem(COSName.getPDFName("L"), arr(p[0], p[1], p[2], p[3]))
                d.setItem(COSName.BS, bs)
                d.setItem(COSName.getPDFName("LE"), COSArray().apply { add(COSName.getPDFName(ShapeData.lineStart(s))); add(COSName.getPDFName(ShapeData.lineEnd(s))) })
                measureMeta(d, s)
            }
            ShapeKind.POLYGON, ShapeKind.POLYLINE, ShapeKind.CLOUD -> {
                d.setItem(COSName.getPDFName("Vertices"), arr(*s.pts[0]))
                d.setItem(COSName.BS, bs)
                s.fill?.let { f -> val fc = PdfMarks.rgb(f); d.setItem(COSName.getPDFName("IC"), arr(fc[0], fc[1], fc[2])) }
                if (s.kind == ShapeKind.CLOUD) d.setItem(COSName.getPDFName("BE"), COSDictionary().apply { setName(COSName.S, "C"); setFloat(COSName.getPDFName("I"), 1f) })
                if (s.kind == ShapeKind.POLYLINE && Measure.info(s) == null)
                    d.setItem(COSName.getPDFName("LE"), COSArray().apply { add(COSName.getPDFName(ShapeData.lineStart(s))); add(COSName.getPDFName(ShapeData.lineEnd(s))) })
                measureMeta(d, s)
            }
            ShapeKind.FREETEXT -> {
                val tc = PdfMarks.rgb(s.textColor)
                d.setString(COSName.DA, "/Helv ${fmt(s.fontSize)} Tf ${fmt(tc[0])} ${fmt(tc[1])} ${fmt(tc[2])} rg")
                d.setString(KEY_FONT, s.font)
                ShapeData.hAlign(s).takeIf { it in 1..2 }?.let { d.setInt(COSName.Q, it) }
                ShapeData.callout(s)?.let { cl ->
                    // Xodo/Acrobat: FreeTextCallout mit /CL (Spitze, Knick, Ende am Kasten) und Pfeil
                    val kx = cl[2]; val ky = cl[3]
                    val ex = kx.coerceIn(b[0], b[2]); val ey = ky.coerceIn(b[1], b[3])
                    d.setName(COSName.getPDFName("IT"), "FreeTextCallout")
                    d.setItem(COSName.getPDFName("CL"), arr(cl[0], cl[1], kx, ky, ex, ey))
                    d.setName(COSName.getPDFName("LE"), "OpenArrow")
                    d.setItem(COSName.getPDFName("RD"), arr(b[0] - ob[0], b[1] - ob[1], ob[2] - b[2], ob[3] - b[3]))
                }
                d.setItem(COSName.getPDFName("LMBorder"), arr(c[0], c[1], c[2]))
                if (s.fill != null) {
                    val fc = PdfMarks.rgb(s.fill)
                    d.setItem(COSName.getPDFName("IC"), arr(fc[0], fc[1], fc[2]))
                    d.setItem(COSName.C, arr(fc[0], fc[1], fc[2]))
                } else d.removeItem(COSName.C)
                d.setItem(COSName.BS, COSDictionary().apply { setFloat(COSName.W, s.width); setName(COSName.S, "S") })
                // V17: Xodo-Datum bzw. Text mit Zeichenabstand (PDFTron /TrnCustomData) und Textstil (/DS)
                val tcd = JSONObject()
                ShapeData.dateFormat(s)?.let { tcd.put("pdftron_freetext_date", open.pdfreader.ultimate.ui.DateFormats.toXodo(it)) }
                ShapeData.spacing(s)?.let { tcd.put("pdftron_freetext_fill", fmt(it)) }
                if (tcd.length() > 0) d.setString(COSName.getPDFName("TrnCustomData"), tcd.toString())
                val hex = String.format("#%06X", s.textColor and 0xFFFFFF)
                val css = StringBuilder("color:$hex;font:${s.font} ${fmt(s.fontSize)}pt;")
                if (ShapeData.bold(s)) css.append("font-weight:bold;")
                if (ShapeData.italic(s)) css.append("font-style:italic;")
                if (ShapeData.underline(s)) css.append("text-decoration:underline;")
                css.append("text-align:${when (ShapeData.hAlign(s)) { 1 -> "center"; 2 -> "right"; else -> "left" }};")
                d.setString(COSName.getPDFName("DS"), css.toString())
            }
            ShapeKind.NOTE -> {
                d.setName(COSName.NAME, ShapeData.noteIcon(s))
                d.setBoolean(COSName.getPDFName("Open"), false)
            }
            ShapeKind.CARET -> {
                d.setName(COSName.getPDFName("Sy"), "None")
                s.irt?.let { irt -> markDicts(irt)?.let { md -> d.setItem(COSName.getPDFName("IRT"), md); d.setName(COSName.getPDFName("RT"), "Group") } }
            }
            ShapeKind.AREA -> {
                d.setItem(COSName.getPDFName("QuadPoints"), arr(b[0], b[3], b[2], b[3], b[0], b[1], b[2], b[1]))
            }
            ShapeKind.IMAGE, ShapeKind.STAMP, ShapeKind.SIGNATURE -> {
                d.setString(KEY_DATA, s.data)
                // V17: Ausfüllzeichen mit den Namen von Xodo/Acrobat (FILL_CHECK, FILL_CROSS, FILL_DOT)
                val fm = ShapeData.fillMark(s)
                d.setName(COSName.NAME, when {
                    fm != null -> "FILL_" + fm.uppercase(java.util.Locale.ROOT)
                    s.kind == ShapeKind.IMAGE -> "LMImage"; s.kind == ShapeKind.STAMP -> "LMStamp"; else -> "LMSignature" })
                d.removeItem(COSName.CONTENTS)
                if (s.kind == ShapeKind.STAMP && fm == null) try { d.setString(COSName.CONTENTS, JSONObject(s.data).optString("title")) } catch (_: Exception) {}
                if (s.text.isNotBlank() && (fm != null || s.kind == ShapeKind.SIGNATURE || s.kind == ShapeKind.IMAGE)) d.setString(COSName.CONTENTS, s.text)
            }
            ShapeKind.LINK -> {
                d.setItem(COSName.BS, COSDictionary().apply { setFloat(COSName.W, s.width); setName(COSName.S, "S") })
                d.setItem(COSName.getPDFName("Border"), arr(0f, 0f, s.width))
                d.setName(COSName.getPDFName("H"), "I")
                d.removeItem(COSName.getPDFName("CA")); d.removeItem(COSName.getPDFName("ca"))
                val url = ShapeData.str(s.data, "url")
                val pg = ShapeData.int(s.data, "page", -1)
                if (url != null) d.setItem(COSName.A, COSDictionary().apply {
                    setName(COSName.TYPE, "Action"); setName(COSName.S, "URI"); setString(COSName.getPDFName("URI"), url)
                }) else if (pg in 0 until doc.numberOfPages) d.setItem(COSName.DEST, COSArray().apply { add(doc.getPage(pg).cosObject); add(COSName.getPDFName("Fit")) })
            }
            // V40: Audio-Button – ohne Rahmen des Links (die Darstellung zeichnet die Schaltfläche); eigene Datei als /FS
            ShapeKind.AUDIO_BTN -> {
                d.setItem(COSName.getPDFName("Border"), arr(0f, 0f, 0f))
                d.removeItem(COSName.BS); d.removeItem(COSName.A); d.removeItem(COSName.DEST)
                d.setName(COSName.getPDFName("H"), "P")
                d.removeItem(COSName.getPDFName("CA")); d.removeItem(COSName.getPDFName("ca"))
                if (ShapeData.str(s.data, "ref") == null)
                    (media[s.id] ?: ShapeData.str(s.data, "src")?.let { media[it] } ?: newFileSpec(s))?.let { media[s.id] = it; d.setItem(FS_KEY, it) }
                else d.removeItem(FS_KEY)
            }
            ShapeKind.TEXT_LINK -> {
                d.setItem(COSName.getPDFName("Border"), arr(0f, 0f, 0f))
                d.removeItem(COSName.BS)
                d.setName(COSName.getPDFName("H"), "I")
                d.removeItem(COSName.getPDFName("CA")); d.removeItem(COSName.getPDFName("ca"))
                val q = FloatArray(s.pts.size * 8)
                for ((i, r) in s.pts.withIndex()) floatArrayOf(r[0], r[3], r[2], r[3], r[0], r[1], r[2], r[1]).copyInto(q, i * 8)
                d.setItem(COSName.getPDFName("QuadPoints"), arr(*q))
                val url = ShapeData.str(s.data, "url")
                val pg = ShapeData.int(s.data, "page", -1)
                d.removeItem(COSName.A); d.removeItem(COSName.DEST)
                if (url != null) d.setItem(COSName.A, COSDictionary().apply {
                    setName(COSName.TYPE, "Action"); setName(COSName.S, "URI"); setString(COSName.getPDFName("URI"), url)
                }) else if (pg in 0 until doc.numberOfPages) d.setItem(COSName.DEST, COSArray().apply { add(doc.getPage(pg).cosObject); add(COSName.getPDFName("Fit")) })
            }
            ShapeKind.ATTACH -> {
                d.setName(COSName.NAME, "Paperclip")
                (media[s.id] ?: ShapeData.str(s.data, "src")?.let { media[it] } ?: newFileSpec(s))?.let { media[s.id] = it; d.setItem(FS_KEY, it) }
            }
            ShapeKind.SOUND -> {
                d.setName(COSName.NAME, "Speaker")
                (media[s.id] ?: ShapeData.str(s.data, "src")?.let { media[it] } ?: newSound(s))?.let { media[s.id] = it; d.setItem(SOUND_KEY, it) }
            }
            ShapeKind.REDACT -> {
                val q = FloatArray(s.pts.size * 8)
                for ((i, r) in s.pts.withIndex()) { val x0 = r[0]; val y0 = r[1]; val x1 = r[2]; val y1 = r[3]; floatArrayOf(x0, y1, x1, y1, x0, y0, x1, y0).copyInto(q, i * 8) }
                d.setItem(COSName.getPDFName("QuadPoints"), arr(*q))
                val fc = PdfMarks.rgb(s.fill ?: Color.BLACK)
                d.setItem(COSName.getPDFName("IC"), arr(fc[0], fc[1], fc[2]))
                if (s.text.isNotBlank()) {
                    d.setString(COSName.getPDFName("OverlayText"), s.text)
                    val tc = PdfMarks.rgb(s.textColor)
                    d.setString(COSName.DA, "/Helv ${fmt(s.fontSize)} Tf ${fmt(tc[0])} ${fmt(tc[1])} ${fmt(tc[2])} rg")
                }
                d.setItem(COSName.C, arr(0.9f, 0.1f, 0.1f))
            }
        }
        val ap = appearance(s, PDRectangle(ob[0], ob[1], ob[2] - ob[0], ob[3] - ob[1]))
        d.setItem(COSName.AP, PDAppearanceDictionary().apply { setNormalAppearance(ap) }.cosObject)
        return d
    }

    /** V38: Datei aus dem App-Speicher als eingebettete Datei (PDF-Dateispezifikation) – nur beim ersten Schreiben. */
    private fun newFileSpec(s: Shape): COSBase? {
        val f = ShapeData.str(s.data, "blob")?.let { blobs?.invoke(it) }?.takeIf { it.exists() } ?: run { log("Anhang ohne Datei: ${s.id}"); return null }
        val name = ShapeData.str(s.data, "file") ?: f.name
        val ef = f.inputStream().use { com.tom_roush.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile(doc, it, COSName.FLATE_DECODE) }
        ShapeData.str(s.data, "mime")?.let { ef.subtype = it }
        ef.size = f.length().toInt()
        ef.creationDate = Calendar.getInstance(); ef.modDate = Calendar.getInstance()
        val spec = com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification()
        spec.file = name; spec.fileUnicode = name
        spec.embeddedFile = ef; spec.embeddedFileUnicode = ef
        if (s.text.isNotBlank()) spec.fileDescription = s.text
        return spec.cosObject.also { media[s.id] = it }
    }

    /** V38: Aufnahme (16 Bit, mit Vorzeichen, big-endian, mono) als PDF-Tonobjekt. */
    private fun newSound(s: Shape): COSBase? {
        val f = ShapeData.str(s.data, "blob")?.let { blobs?.invoke(it) }?.takeIf { it.exists() } ?: run { log("Audio ohne Aufnahme: ${s.id}"); return null }
        val st = doc.document.createCOSStream()
        st.setName(COSName.TYPE, "Sound")
        st.setInt(COSName.R, ShapeData.int(s.data, "rate", 22050))
        st.setInt(COSName.getPDFName("C"), 1)
        st.setInt(COSName.getPDFName("B"), 16)
        st.setName(COSName.getPDFName("E"), "Signed")
        st.createOutputStream(COSName.FLATE_DECODE).use { out -> f.inputStream().use { it.copyTo(out) } }
        return st.also { media[s.id] = it }
    }

    /** V38: Tonobjekt bzw. eingebettete Datei einer Anhang-/Audio-Form (zum Abspielen, Öffnen, Exportieren). */
    fun mediaOf(id: String): COSBase? = media[id]

    private fun appearance(s: Shape, rect: PDRectangle): PDAppearanceStream {
        val ap = PDAppearanceStream(doc)
        ap.setBBox(rect)
        ap.setResources(PDResources())
        PDPageContentStream(doc, ap).use { cs ->
            val gs = PDExtendedGraphicsState()
            gs.strokingAlphaConstant = s.opacity
            gs.nonStrokingAlphaConstant = s.opacity
            if (s.highlighter || s.kind == ShapeKind.AREA) gs.blendMode = BlendMode.MULTIPLY
            // V39: Text-Link färbt die Schrift (Aufhellen: Schwarz → Linkfarbe, Weiß bleibt Weiß)
            if (s.kind == ShapeKind.TEXT_LINK) { gs.blendMode = BlendMode.LIGHTEN; gs.strokingAlphaConstant = 1f; gs.nonStrokingAlphaConstant = 1f }
            cs.setGraphicsStateParameters(gs)
            val c = PdfMarks.rgb(s.color)
            cs.setStrokingColor(c[0], c[1], c[2])
            cs.setNonStrokingColor(c[0], c[1], c[2])
            cs.setLineWidth(s.width)
            cs.setLineCapStyle(1); cs.setLineJoinStyle(1)
            val b = s.bounds()
            val dashed = ShapeData.dash(s) == 1 && s.kind != ShapeKind.INK && s.kind != ShapeKind.FREETEXT
            // ausdrücklich setzen: manche Darsteller übernehmen sonst das Strichmuster der vorigen Anmerkung
            if (dashed) { cs.setLineCapStyle(0); cs.setLineDashPattern(Geo.dashPattern(s.width), 0f) } else cs.setLineDashPattern(floatArrayOf(), 0f)
            /** V17: Linienenden (/LE) als Grundformen zeichnen. */
            fun endings(ax: Float, ay: Float, bx: Float, by: Float, ex: Float, ey: Float, fx: Float, fy: Float) {
                val parts = Geo.lineEnding(ShapeData.lineStart(s), ax, ay, bx, by, Geo.endSize(s.width)) + Geo.lineEnding(ShapeData.lineEnd(s), ex, ey, fx, fy, Geo.endSize(s.width))
                if (parts.isEmpty()) return
                if (dashed) cs.setLineDashPattern(floatArrayOf(), 0f)
                for (pt in parts) {
                    val circ = pt.circle
                    if (circ != null) {
                        val e = Geo.ellipse(circ[0] - circ[2], circ[1] - circ[2], circ[0] + circ[2], circ[1] + circ[2])
                        cs.moveTo(e[0][0], e[0][1]); for (q in e) cs.curveTo(q[2], q[3], q[4], q[5], q[6], q[7]); cs.closePath(); cs.stroke()
                        continue
                    }
                    val q = pt.pts; if (q.size < 4) continue
                    cs.moveTo(q[0], q[1]); for (k in 2 until q.size - 1 step 2) cs.lineTo(q[k], q[k + 1])
                    if (pt.closed) cs.closePath()
                    if (pt.filled) cs.fillAndStroke() else cs.stroke()
                }
            }
            fun cloudOutline(v: FloatArray) {
                val arcs = Geo.cloudArcs(v, s.cloudRadius(), false)
                if (arcs.isNotEmpty()) {
                    cs.moveTo(arcs[0][0], arcs[0][1])
                    for (q in arcs) { cs.lineTo(q[0], q[1]); cs.curveTo(q[2], q[3], q[4], q[5], q[6], q[7]) }
                    cs.closePath()
                }
            }
            fun fillThenStroke(path: () -> Unit) {
                val f = s.fill
                if (f != null) { val fc = PdfMarks.rgb(f); cs.setNonStrokingColor(fc[0], fc[1], fc[2]); path(); cs.fill() }
                if (s.width > 0f) { path(); cs.stroke() }
            }
            // V38: Link-Rahmen, Büroklammer, Lautsprecher
            if (s.kind == ShapeKind.LINK) { if (s.width > 0f) { cs.addRect(b[0] + s.width / 2, b[1] + s.width / 2, b[2] - b[0] - s.width, b[3] - b[1] - s.width); cs.stroke() }; return@use }
            if (s.kind == ShapeKind.ATTACH || s.kind == ShapeKind.SOUND) { mediaIcon(cs, b, s.kind == ShapeKind.SOUND); return@use }
            if (s.kind == ShapeKind.TEXT_LINK) { for (r in s.pts) cs.addRect(r[0], r[1], r[2] - r[0], r[3] - r[1]); cs.fill(); return@use }
            if (s.kind == ShapeKind.AUDIO_BTN) { audioButton(cs, b, s); return@use }
            when (s.kind) {
                ShapeKind.INK -> for ((si, st) in s.pts.withIndex()) {
                    if (st.size == 2) { cs.moveTo(st[0], st[1]); cs.lineTo(st[0] + 0.01f, st[1]); cs.stroke(); continue }
                    val prs = ShapeData.pressure(s)?.getOrNull(si)
                    if (prs != null && prs.size * 2 >= st.size) {
                        // V16 Druck: Abschnitte mit eigener Breite
                        for (k in 2 until st.size - 1 step 2) {
                            cs.setLineWidth(max(0.2f, s.width * ShapeData.pressureFactor((prs[k / 2 - 1] + prs[k / 2]) / 2f)))
                            cs.moveTo(st[k - 2], st[k - 1]); cs.lineTo(st[k], st[k + 1]); cs.stroke()
                        }
                        cs.setLineWidth(s.width)
                        continue
                    }
                    cs.moveTo(st[0], st[1])
                    for (k in 2 until st.size - 1 step 2) cs.lineTo(st[k], st[k + 1])
                    cs.stroke()
                }
                ShapeKind.RECT, ShapeKind.ELLIPSE -> if (ShapeData.cloudy(s)) fillThenStroke { cloudOutline(if (s.kind == ShapeKind.ELLIPSE) Geo.ellipsePoly(b, 24) else Geo.rectPoly(b)) }
                else if (s.kind == ShapeKind.RECT) fillThenStroke { cs.addRect(b[0], b[1], b[2] - b[0], b[3] - b[1]) }
                else fillThenStroke {
                    val e = Geo.ellipse(b[0], b[1], b[2], b[3])
                    cs.moveTo(e[0][0], e[0][1]); for (q in e) cs.curveTo(q[2], q[3], q[4], q[5], q[6], q[7]); cs.closePath()
                }
                ShapeKind.LINE, ShapeKind.ARROW -> {
                    val p = s.pts[0]
                    cs.moveTo(p[0], p[1]); cs.lineTo(p[2], p[3]); cs.stroke()
                    endings(p[0], p[1], p[2], p[3], p[2], p[3], p[0], p[1])
                }
                ShapeKind.POLYGON -> fillThenStroke {
                    val v = s.pts[0]; cs.moveTo(v[0], v[1]); for (k in 2 until v.size - 1 step 2) cs.lineTo(v[k], v[k + 1]); cs.closePath()
                }
                ShapeKind.POLYLINE -> {
                    val v = s.pts[0]; cs.moveTo(v[0], v[1]); for (k in 2 until v.size - 1 step 2) cs.lineTo(v[k], v[k + 1]); cs.stroke()
                    val n = v.size
                    if (n >= 4) endings(v[0], v[1], v[2], v[3], v[n - 2], v[n - 1], v[n - 4], v[n - 3])
                }
                ShapeKind.CLOUD -> fillThenStroke {
                    val arcs = Geo.cloudArcs(s.pts[0], s.cloudRadius(), false)
                    if (arcs.isNotEmpty()) {
                        cs.moveTo(arcs[0][0], arcs[0][1])
                        for (q in arcs) { cs.lineTo(q[0], q[1]); cs.curveTo(q[2], q[3], q[4], q[5], q[6], q[7]) }
                        cs.closePath()
                    }
                }
                ShapeKind.FREETEXT -> {
                    val f = s.fill
                    if (f != null) { val fc = PdfMarks.rgb(f); cs.setNonStrokingColor(fc[0], fc[1], fc[2]); cs.addRect(b[0], b[1], b[2] - b[0], b[3] - b[1]); cs.fill() }
                    if (s.width > 0f) { cs.addRect(b[0], b[1], b[2] - b[0], b[3] - b[1]); cs.stroke() }
                    val font = font(s.font)
                    val tc = PdfMarks.rgb(s.textColor)
                    cs.setNonStrokingColor(tc[0], tc[1], tc[2])
                    val pad = 3f + s.width
                    val lines = wrap(s.text, font, s.fontSize, (b[2] - b[0]) - 2 * pad)
                    // V16: Ausrichtung horizontal/vertikal
                    val ha = ShapeData.hAlign(s); val va = ShapeData.vAlign(s)
                    val textH = lines.size * s.fontSize * 1.2f
                    val free = (b[3] - b[1]) - 2 * pad - textH
                    var y = b[3] - pad - s.fontSize * 0.9f - when (va) { 1 -> max(0f, free / 2f); 2 -> max(0f, free); else -> 0f }
                    // V17: Zeichenabstand (/Tc) und erweitertes Textformat (fett: Kontur, kursiv: Scherung, unterstrichen)
                    val tcSp = ShapeData.spacing(s) ?: 0f
                    val bold = ShapeData.bold(s); val italic = ShapeData.italic(s); val under = ShapeData.underline(s)
                    for (ln in lines) {
                        if (y < b[1] - s.fontSize * 0.2f) break
                        val txt = sanitize(ln, font)
                        val lw = (try { font.getStringWidth(txt) / 1000f * s.fontSize } catch (_: Exception) { 0f }) + tcSp * txt.length
                        val x = when (ha) { 1 -> (b[0] + b[2]) / 2f - lw / 2f; 2 -> b[2] - pad - lw; else -> b[0] + pad }
                        cs.beginText(); cs.setFont(font, s.fontSize)
                        if (tcSp != 0f) cs.setCharacterSpacing(tcSp)
                        if (bold) { cs.setRenderingMode(com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode.FILL_STROKE); cs.setStrokingColor(tc[0], tc[1], tc[2]); cs.setLineWidth(s.fontSize * 0.03f) }
                        if (italic) cs.setTextMatrix(com.tom_roush.pdfbox.util.Matrix(1f, 0f, 0.21f, 1f, x, y)) else cs.newLineAtOffset(x, y)
                        cs.showText(txt); cs.endText()
                        if (bold) cs.setLineWidth(s.width)
                        if (under) { cs.setStrokingColor(tc[0], tc[1], tc[2]); cs.setLineWidth(max(0.5f, s.fontSize * 0.06f)); cs.moveTo(x, y - s.fontSize * 0.12f); cs.lineTo(x + lw, y - s.fontSize * 0.12f); cs.stroke(); cs.setLineWidth(s.width) }
                        y -= s.fontSize * 1.2f
                    }
                    ShapeData.callout(s)?.let { cl ->
                        val c2 = PdfMarks.rgb(s.color); cs.setStrokingColor(c2[0], c2[1], c2[2]); cs.setLineWidth(max(1f, s.width))
                        val kx = cl[2]; val ky = cl[3]; val ex = kx.coerceIn(b[0], b[2]); val ey = ky.coerceIn(b[1], b[3])
                        cs.moveTo(ex, ey); cs.lineTo(kx, ky); cs.lineTo(cl[0], cl[1]); cs.stroke()
                        val h = Geo.arrowHead(kx, ky, cl[0], cl[1], max(max(s.width, 1f) * 4f, 7f))
                        cs.moveTo(h[0], h[1]); cs.lineTo(cl[0], cl[1]); cs.lineTo(h[2], h[3]); cs.stroke()
                    }
                }
                ShapeKind.NOTE -> if (ShapeData.noteIcon(s) != "Comment") {
                    // V16: anderes Symbol – gezeichnet wie in der App, als Bild eingebettet
                    val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                    open.pdfreader.ultimate.ui.NoteIcons.draw(android.graphics.Canvas(bmp), ShapeData.noteIcon(s), android.graphics.RectF(0f, 0f, 96f, 96f), s.color)
                    cs.drawImage(LosslessFactory.createFromImage(doc, bmp), b[0], b[1], b[2] - b[0], b[3] - b[1])
                } else {
                    // Sprechblase
                    val x0 = b[0]; val y0 = b[1]; val x1 = b[2]; val y1 = b[3]
                    val h = y1 - y0
                    cs.moveTo(x0 + 2, y1 - 2); cs.lineTo(x1 - 2, y1 - 2); cs.lineTo(x1 - 2, y0 + h * 0.3f); cs.lineTo(x0 + h * 0.45f, y0 + h * 0.3f)
                    cs.lineTo(x0 + h * 0.2f, y0 + 2); cs.lineTo(x0 + h * 0.25f, y0 + h * 0.3f); cs.lineTo(x0 + 2, y0 + h * 0.3f); cs.closePath()
                    cs.fill()
                    cs.setStrokingColor(1f, 1f, 1f); cs.setLineWidth(1.2f)
                    for (k in 0..2) { val yy = y1 - 6.5f - k * 3.6f; cs.moveTo(x0 + 6, yy); cs.lineTo(x1 - 6, yy); cs.stroke() }
                }
                ShapeKind.CARET -> {
                    val cx = (b[0] + b[2]) / 2
                    cs.moveTo(b[0], b[1]); cs.lineTo(cx, b[3]); cs.lineTo(b[2], b[1]); cs.lineTo(cx, b[1] + (b[3] - b[1]) * 0.35f); cs.closePath(); cs.fill()
                }
                ShapeKind.AREA -> { cs.addRect(b[0], b[1], b[2] - b[0], b[3] - b[1]); cs.fill() }
                ShapeKind.IMAGE -> {
                    val name = try { JSONObject(s.data).optString("img") } catch (_: Exception) { "" }
                    val bmp = images?.load(name)
                    if (bmp != null) {
                        val img: PDImageXObject = if (bmp.hasAlpha()) LosslessFactory.createFromImage(doc, bmp) else JPEGFactory.createFromImage(doc, bmp, 0.88f)
                        cs.drawImage(img, b[0], b[1], b[2] - b[0], b[3] - b[1])
                    } else { cs.setStrokingColor(0.6f, 0.6f, 0.6f); cs.addRect(b[0], b[1], b[2] - b[0], b[3] - b[1]); cs.stroke() }
                }
                ShapeKind.STAMP -> {
                    val o = try { JSONObject(s.data) } catch (_: Exception) { JSONObject() }
                    val w = b[2] - b[0]; val h = b[3] - b[1]
                    val fm = o.optString("fill")
                    if (fm.isNotEmpty()) {
                        // V17: Ausfüllzeichen wie Xodo (Strich 10 % der Kastengröße, Gehrungsecken)
                        cs.setLineWidth(max(0.5f, min(w, h) * 0.1f)); cs.setLineJoinStyle(0); cs.setLineCapStyle(0)
                        when (fm) {
                            "check" -> { cs.moveTo(b[0] + w * 0.1f, b[1] + h * 0.5f); cs.lineTo(b[0] + w * 0.333f, b[1] + h * 0.1f); cs.lineTo(b[0] + w * 0.9f, b[1] + h * 0.9f); cs.stroke() }
                            "cross" -> { cs.moveTo(b[0] + w * 0.15f, b[1] + h * 0.15f); cs.lineTo(b[2] - w * 0.15f, b[3] - h * 0.15f); cs.moveTo(b[0] + w * 0.15f, b[3] - h * 0.15f); cs.lineTo(b[2] - w * 0.15f, b[1] + h * 0.15f); cs.stroke() }
                            else -> { val e = Geo.ellipse(b[0] + w * 0.1f, b[1] + h * 0.1f, b[2] - w * 0.1f, b[3] - h * 0.1f); cs.moveTo(e[0][0], e[0][1]); for (q in e) cs.curveTo(q[2], q[3], q[4], q[5], q[6], q[7]); cs.closePath(); cs.fill() }
                        }
                    } else {
                        // V17: Stempel wie Xodo – Verlauf (Streifen), dünner Rand, fett-kursiver Text, Form 0/1/2
                        val title = o.optString("title"); val sub = o.optString("subText")
                        val form = o.optInt("form", 0)
                        val base = if (o.has("bg")) o.optInt("bg") else StampLook.tint(s.color)
                        val outline = StampLook.outline(b[0], b[1], b[2], b[3], form)
                        fun outlinePath() { if (form == 0) roundRect(cs, b[0], b[1], w, h, min(h * 0.16f, 18f)) else { cs.moveTo(outline[0], outline[1]); for (k in 2 until outline.size - 1 step 2) cs.lineTo(outline[k], outline[k + 1]); cs.closePath() } }
                        // Grundfläche einfarbig (Mitte des Verlaufs) – zuverlässig in allen Betrachtern
                        val c0 = PdfMarks.rgb(base); val c1 = PdfMarks.rgb(StampLook.lighter(base))
                        cs.setNonStrokingColor((c0[0] + c1[0]) / 2f, (c0[1] + c1[1]) / 2f, (c0[2] + c1[2]) / 2f)
                        outlinePath(); cs.fill()
                        val bc = PdfMarks.rgb(StampLook.border(s.color, base)); cs.setStrokingColor(bc[0], bc[1], bc[2]); cs.setLineWidth(max(0.6f, h * 0.03f))
                        outlinePath(); cs.stroke()
                        cs.setNonStrokingColor(c[0], c[1], c[2])
                        val tip = if (form == 0) 0f else h * StampLook.TIP
                        val tx0 = b[0] + (if (form == 1) tip else 0f); val tx1 = b[2] - (if (form == 2) tip else 0f)
                        val tw0 = (tx1 - tx0) * 0.86f
                        val fb = font("Sans fett")
                        val hasSub = sub.isNotBlank()
                        var size = h * (if (hasSub) 0.42f else 0.56f)
                        val tw = try { fb.getStringWidth(sanitize(title, fb)) / 1000f } catch (_: Exception) { title.length * 0.6f }
                        if (tw * size > tw0) size = tw0 / max(0.1f, tw)
                        val ty = if (hasSub) b[1] + h * 0.5f else b[1] + (h - size * 0.72f) / 2f
                        val cx = (tx0 + tx1) / 2f
                        cs.beginText(); cs.setFont(fb, size); cs.setTextMatrix(com.tom_roush.pdfbox.util.Matrix(1f, 0f, 0.21f, 1f, cx - tw * size / 2f, ty)); cs.showText(sanitize(title, fb)); cs.endText()
                        if (hasSub) {
                            var ss = h * 0.2f
                            val sw = try { fb.getStringWidth(sanitize(sub, fb)) / 1000f } catch (_: Exception) { sub.length * 0.55f }
                            if (sw * ss > tw0) ss = tw0 / max(0.1f, sw)
                            cs.beginText(); cs.setFont(fb, ss); cs.setTextMatrix(com.tom_roush.pdfbox.util.Matrix(1f, 0f, 0.21f, 1f, cx - sw * ss / 2f, b[1] + h * 0.16f)); cs.showText(sanitize(sub, fb)); cs.endText()
                        }
                    }
                }
                ShapeKind.SIGNATURE -> {
                    val o = try { JSONObject(s.data) } catch (_: Exception) { JSONObject() }
                    val st = o.optJSONArray("strokes")
                    val w = b[2] - b[0]; val h = b[3] - b[1]
                    val image = o.optString("signatureImage")
                    if (image.isNotBlank()) {
                        val bitmap = checkNotNull(images?.load(image)) { tr("Bild der Unterschrift fehlt") }
                        val objectImage = if (bitmap.hasAlpha()) LosslessFactory.createFromImage(doc, bitmap) else JPEGFactory.createFromImage(doc, bitmap, 0.9f)
                        cs.drawImage(objectImage, b[0], b[1], w, h)
                    } else if (st != null && st.length() > 0) {
                        cs.setLineWidth(max(0.4f, s.width * h / 40f))
                        for (i in 0 until st.length()) {
                            val a = st.getJSONArray(i)
                            if (a.length() < 2) continue
                            cs.moveTo(b[0] + a.getDouble(0).toFloat() * w, b[3] - a.getDouble(1).toFloat() * h)
                            if (a.length() == 2) cs.lineTo(b[0] + a.getDouble(0).toFloat() * w + 0.2f, b[3] - a.getDouble(1).toFloat() * h)
                            var k = 2
                            while (k < a.length() - 1) { cs.lineTo(b[0] + a.getDouble(k).toFloat() * w, b[3] - a.getDouble(k + 1).toFloat() * h); k += 2 }
                            cs.stroke()
                        }
                    } else {
                        val text = o.optString("text"); val f = font(o.optString("font", "Serif kursiv"))
                        val tw = try { f.getStringWidth(sanitize(text, f)) / 1000f } catch (_: Exception) { text.length * 0.5f }
                        var size = h * 0.7f
                        if (tw * size > w * 0.96f) size = w * 0.96f / max(0.1f, tw)
                        cs.beginText(); cs.setFont(f, size); cs.newLineAtOffset(b[0] + (w - tw * size) / 2f, b[1] + (h - size * 0.7f) / 2f); cs.showText(sanitize(text, f)); cs.endText()
                    }
                }
                ShapeKind.REDACT -> {
                    cs.setStrokingColor(0.9f, 0.1f, 0.1f); cs.setLineWidth(1f)
                    for (r in s.pts) { cs.addRect(r[0], r[1], r[2] - r[0], r[3] - r[1]); cs.stroke() }
                }
                ShapeKind.LINK, ShapeKind.ATTACH, ShapeKind.SOUND, ShapeKind.TEXT_LINK, ShapeKind.AUDIO_BTN -> {}   // V38–V40: oben gezeichnet
            }
        }
        return ap
    }

    /** V40: Audio-Button – abgerundete Fläche in der Formfarbe, weißes ▶ und Beschriftung (wie ShapeDraw). */
    private fun audioButton(cs: PDPageContentStream, b: FloatArray, s: Shape) {
        val w = b[2] - b[0]; val h = b[3] - b[1]
        val c = PdfMarks.rgb(s.color)
        cs.setNonStrokingColor(c[0], c[1], c[2])
        roundRect(cs, b[0], b[1], w, h, min(h, w) * 0.3f); cs.fill()
        cs.setNonStrokingColor(1f, 1f, 1f)
        val tri = min(h * 0.46f, w * 0.4f)
        val tx = b[0] + min(h * 0.3f, w * 0.18f); val cy = b[1] + h / 2f
        cs.moveTo(tx, cy - tri / 2f); cs.lineTo(tx + tri * 0.87f, cy); cs.lineTo(tx, cy + tri / 2f); cs.closePath(); cs.fill()
        val label = s.text.ifBlank { "" }
        if (label.isNotEmpty() && w > h * 1.4f) {
            val f = PDType1Font.HELVETICA_BOLD
            val txt = sanitize(label, f)
            val x0 = tx + tri * 0.87f + h * 0.22f
            val avail = b[2] - x0 - h * 0.2f
            val tw = try { f.getStringWidth(txt) / 1000f } catch (_: Exception) { txt.length * 0.55f }
            var size = h * 0.42f
            if (tw * size > avail) size = max(3f, avail / max(0.1f, tw))
            cs.beginText(); cs.setFont(f, size); cs.newLineAtOffset(x0, cy - size * 0.35f); cs.showText(txt); cs.endText()
        }
    }

    /** V38: Büroklammer bzw. Lautsprecher im Rechteck [b] (24er-Raster wie das Bildschirmsymbol, y nach oben). */
    private fun mediaIcon(cs: PDPageContentStream, b: FloatArray, sound: Boolean) {
        val u = min(b[2] - b[0], b[3] - b[1]) / 24f
        val ox = (b[0] + b[2]) / 2f - 12f * u; val top = (b[1] + b[3]) / 2f + 12f * u
        fun X(x: Float) = ox + x * u
        fun Y(y: Float) = top - y * u
        cs.setLineWidth(2f * u); cs.setLineCapStyle(1); cs.setLineJoinStyle(1)
        fun arc(cx: Float, cy: Float, r: Float, a0: Float, a1: Float, move: Boolean) {
            val n = 12
            for (k in 0..n) {
                val t = Math.toRadians((a0 + (a1 - a0) * k / n).toDouble())
                val x = X(cx + r * kotlin.math.cos(t).toFloat()); val y = Y(cy + r * kotlin.math.sin(t).toFloat())
                if (k == 0 && move) cs.moveTo(x, y) else cs.lineTo(x, y)
            }
        }
        if (sound) {
            cs.moveTo(X(3f), Y(9f)); cs.lineTo(X(7f), Y(9f)); cs.lineTo(X(12f), Y(4.5f)); cs.lineTo(X(12f), Y(19.5f)); cs.lineTo(X(7f), Y(15f)); cs.lineTo(X(3f), Y(15f)); cs.closePath(); cs.fill()
            arc(13.5f, 12f, 3.5f, -50f, 50f, true); cs.stroke()
            arc(15.5f, 12f, 5.5f, -50f, 50f, true); cs.stroke()
        } else {
            cs.moveTo(X(16f), Y(6f)); cs.lineTo(X(16f), Y(16.5f)); arc(12.5f, 16.5f, 3.5f, 0f, 180f, false); cs.lineTo(X(9f), Y(4.5f))
            arc(11.5f, 4.5f, 2.5f, 180f, 360f, false); cs.lineTo(X(14f), Y(15.5f)); arc(12.5f, 15.5f, 1.5f, 0f, 180f, false); cs.lineTo(X(11f), Y(8f))
            cs.stroke()
        }
    }

    private fun roundRect(cs: PDPageContentStream, x: Float, y: Float, w: Float, h: Float, r: Float) {
        val k = 0.5523f * r
        cs.moveTo(x + r, y); cs.lineTo(x + w - r, y); cs.curveTo(x + w - r + k, y, x + w, y + r - k, x + w, y + r)
        cs.lineTo(x + w, y + h - r); cs.curveTo(x + w, y + h - r + k, x + w - r + k, y + h, x + w - r, y + h)
        cs.lineTo(x + r, y + h); cs.curveTo(x + r - k, y + h, x, y + h - r + k, x, y + h - r)
        cs.lineTo(x, y + r); cs.curveTo(x, y + r - k, x + r - k, y, x + r, y); cs.closePath()
    }

    /** Bild aus dem Darstellungsstrom einer fremden/umgezogenen Bild-Anmerkung holen. */
    private fun extractImage(d: COSDictionary): Bitmap? = try {
        val ap = PDAnnotation.createAnnotation(d).appearance?.normalAppearance?.appearanceStream
        // V17: auch in verschachtelten Formularen suchen (Xodo legt das Bild in /Fm1 ab)
        fun find(res: PDResources?, depth: Int): Bitmap? {
            if (res == null || depth > 6) return null
            for (n in res.xObjectNames) {
                when (val x = try { res.getXObject(n) } catch (_: Exception) { null }) {
                    is PDImageXObject -> return x.image
                    is com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject -> find(x.resources, depth + 1)?.let { return it }
                    else -> {}
                }
            }
            return null
        }
        find(ap?.resources, 0)
    } catch (e: Exception) { log("Bild nicht lesbar: $e"); null }

    /** V17: Strichfarbe aus dem Darstellungsstrom eines Ausfüllzeichens (sonst null = Schwarz). */
    private fun apStrokeColor(d: COSDictionary): Int? = try {
        val ap = PDAnnotation.createAnnotation(d).appearance?.normalAppearance?.appearanceStream
        fun scan(f: com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject?, depth: Int): Int? {
            if (f == null || depth > 6) return null
            val txt = f.contentStream.createInputStream().use { String(it.readBytes(), Charsets.ISO_8859_1) }
            Regex("""([\d.]+)\s+([\d.]+)\s+([\d.]+)\s+RG""").findAll(txt).lastOrNull()?.let { m ->
                val (r, g, b) = m.destructured
                if (txt.contains(" l") || txt.contains("\rS") || txt.contains("\nS")) return Color.rgb((r.toFloat() * 255).toInt(), (g.toFloat() * 255).toInt(), (b.toFloat() * 255).toInt())
            }
            val res = f.resources ?: return null
            for (n in res.xObjectNames) (try { res.getXObject(n) } catch (_: Exception) { null } as? com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject)?.let { sub -> scan(sub, depth + 1)?.let { return it } }
            return null
        }
        val res = ap?.resources
        var col: Int? = null
        if (res != null) for (n in res.xObjectNames) { (try { res.getXObject(n) } catch (_: Exception) { null } as? com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject)?.let { col = col ?: scan(it, 1) } }
        col
    } catch (_: Exception) { null }

    fun font(name: String): PDFont = fontCache.getOrPut(name) {
        try {
            fonts(name)?.use { PDType0Font.load(doc, it, true) } ?: PDType1Font.HELVETICA
        } catch (e: Exception) { log("Schrift „$name“ nicht ladbar: $e"); PDType1Font.HELVETICA }
    }

    private fun sanitize(s: String, f: PDFont): String {
        val sb = StringBuilder()
        for (ch in s) {
            val ok = try { f.encode(ch.toString()); true } catch (_: Exception) { false }
            sb.append(if (ok) ch else '?')
        }
        return sb.toString()
    }

    companion object {
        val HANDLED = setOf("Ink", "Square", "Circle", "Line", "Polygon", "PolyLine", "FreeText", "Text", "Caret", "Stamp", "Redact", "Link", "FileAttachment", "Sound")
        /** V38: nur eigene (Kennung „lmk“ in LMData) werden gelesen und selbst gezeichnet; fremde bleiben, wie sie sind. */
        val MEDIA_SUBTYPES = setOf("Link", "FileAttachment", "Sound")
        val FS_KEY: COSName = COSName.getPDFName("FS")
        val SOUND_KEY: COSName = COSName.getPDFName("Sound")
        fun ownMedia(d: COSDictionary) = d.getString(KEY_DATA)?.contains("\"lmk\"") == true
        val KEY_DATA: COSName = COSName.getPDFName("LMData")
        /** V34: Betreff (/Subj) von Spoilern. */
        const val SPOILER_SUBJECT = "Spoiler"
        /** V17: Xodo-Unterschrift als Stempel mit Bild. */
        val SIG_STAMP: COSName = COSName.getPDFName("pdftronSignatureStamp")

        /** V17: Ausfüllzeichen nach /Name (Xodo/Acrobat). */
        fun fillMarkOf(d: COSDictionary): String? = when (d.getNameAsString(COSName.NAME)) {
            "FILL_CHECK" -> "check"; "FILL_CROSS" -> "cross"; "FILL_DOT" -> "dot"; else -> null
        }

        /** V17: Stempel, die die App selbst liest und zeichnet (eigene, Ausfüllzeichen, Xodo-Unterschriften). */
        fun importsStamp(d: COSDictionary) = d.containsKey(KEY_DATA) || fillMarkOf(d) != null || d.containsKey(SIG_STAMP)

        /** V14: Messdaten (eigene + /IT wie andere Betrachter) und Messwert als Inhalt. */
        fun measureMeta(d: COSDictionary, s: Shape) {
            val info = Measure.info(s)
            if (info == null) { d.removeItem(KEY_DATA); return }
            d.setString(KEY_DATA, s.data)
            d.setName(COSName.getPDFName("IT"), when (info.first) { "dist" -> "LineDimension"; "perim" -> "PolyLineDimension"; else -> "PolygonDimension" })
            Measure.label(s)?.let { d.setString(COSName.CONTENTS, it) }
        }
        val KEY_HIGHLIGHTER: COSName = COSName.getPDFName("LMHighlighter")
        val KEY_FONT: COSName = COSName.getPDFName("LMFont")

        fun fmt(v: Float) = String.format(java.util.Locale.US, "%.3f", v).trimEnd('0').trimEnd('.')

        private fun cal(ms: Long, fb: Calendar) = if (ms <= 0) fb else Calendar.getInstance().apply { timeInMillis = ms }

        /** Zeilenumbruch nach Breite (für Textfelder). */
        fun wrap(text: String, font: PDFont, size: Float, maxW: Float): List<String> {
            val out = ArrayList<String>()
            fun w(s: String) = try { font.getStringWidth(s) / 1000f * size } catch (_: Exception) { s.length * size * 0.5f }
            for (para in text.split('\n')) {
                var line = ""
                for (word in para.split(' ')) {
                    val cand = if (line.isEmpty()) word else "$line $word"
                    if (w(cand) <= maxW || line.isEmpty()) line = cand else { out.add(line); line = word }
                }
                out.add(line)
            }
            return out
        }

        @Suppress("unused") private fun u(b: COSBase?, s: COSString?, f: COSFloat?) = min(0, 0)
    }
}
