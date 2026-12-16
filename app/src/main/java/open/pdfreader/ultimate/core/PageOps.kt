package open.pdfreader.ultimate.core

import open.pdfreader.ultimate.i18n.tr
import android.graphics.Bitmap
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFCloneUtility
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDPageLabelRange
import com.tom_roush.pdfbox.pdmodel.common.PDPageLabels
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDNonTerminalField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTerminalField
import java.io.File
import java.io.OutputStream
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID

/** Seiten organisieren, zusammenführen, aufteilen, Seitenbezeichnungen und Gliederung. */
object PageOps {

    sealed class Src {
        data class Own(val index: Int) : Src()
        data class Blank(val w: Float, val h: Float) : Src()
        data class Other(val file: File, val index: Int, val label: String) : Src()
        data class Image(val file: File) : Src()
    }

    /** Eine Seite im neuen Dokument: Quelle, zusätzliche Drehung (90er-Schritte), optionaler Zuschnitt (Benutzerraum). */
    data class Item(val src: Src, val rotate: Int = 0, val crop: FloatArray? = null, val id: String = UUID.randomUUID().toString(), val uncrop: Boolean = false)

    class Stats { var pages = 0; var removed = 0; var duplicated = 0; var inserted = 0; var rotated = 0; var cropped = 0
        override fun toString() = tr("{1} Seiten (entfernt {2}, verdoppelt {3}, eingefügt {4}, gedreht {5}, zugeschnitten {6})", pages, removed, duplicated, inserted, rotated, cropped) }

    /** Seitenfolge nach Plan neu aufbauen (Dokument wird verändert). clean = Verweise auf entfernte Seiten restlos entfernen. */
    fun apply(doc: PDDocument, plan: List<Item>, permanentCrop: Boolean = false, clean: Boolean = false,
              image: (File) -> Bitmap? = { null }, log: (String) -> Unit = {}): Stats {
        val st = Stats()
        val originals = doc.pages.toList()
        for (p in originals) materialize(p)
        val others = HashMap<File, PDDocument>()
        val used = HashSet<Int>()
        val newPages = ArrayList<PDPage>()
        try {
            for (it in plan) {
                val page: PDPage = when (val s = it.src) {
                    is Src.Own -> {
                        val p = originals.getOrNull(s.index) ?: continue
                        if (used.add(s.index)) p else { st.duplicated++; duplicate(p) }
                    }
                    is Src.Blank -> { st.inserted++; PDPage(PDRectangle(s.w, s.h)) }
                    is Src.Other -> {
                        val od = others.getOrPut(s.file) { PDDocument.load(s.file, MemoryUsageSetting.setupMixed(64L * 1024 * 1024)) }
                        st.inserted++
                        import(doc, od.getPage(s.index))
                    }
                    is Src.Image -> {
                        val bmp = image(s.file) ?: continue
                        st.inserted++
                        imagePage(doc, bmp)
                    }
                }
                if (it.rotate % 360 != 0) { page.rotation = ((page.rotation + it.rotate) % 360 + 360) % 360; st.rotated++ }
                if (it.uncrop) { page.cropBox = page.mediaBox; st.cropped++ }
                it.crop?.let { c ->
                    val r = PDRectangle(minOf(c[0], c[2]), minOf(c[1], c[3]), kotlin.math.abs(c[2] - c[0]), kotlin.math.abs(c[3] - c[1]))
                    page.cropBox = r
                    if (permanentCrop) { page.mediaBox = r; page.cosObject.removeItem(COSName.TRIM_BOX); page.cosObject.removeItem(COSName.BLEED_BOX); page.cosObject.removeItem(COSName.ART_BOX) }
                    st.cropped++
                }
                newPages.add(page)
            }
            st.removed = originals.indices.count { it !in used }
            setPages(doc, newPages)
            cleanup(doc, newPages, st.removed > 0 || clean, log)
        } finally {
            others.values.forEach { try { it.close() } catch (_: Exception) {} }
        }
        st.pages = newPages.size
        log("Seiten neu aufgebaut: $st")
        return st
    }

    /** Geerbte Seitenattribute direkt in die Seite übernehmen (vor dem Umbau des Seitenbaums). */
    private fun materialize(p: PDPage) {
        try {
            val d = p.cosObject
            if (!d.containsKey(COSName.RESOURCES)) p.resources?.let { p.resources = it }
            if (!d.containsKey(COSName.MEDIA_BOX)) p.mediaBox = p.mediaBox
            if (!d.containsKey(COSName.CROP_BOX)) p.cropBox = p.cropBox
            if (!d.containsKey(COSName.ROTATE)) p.rotation = p.rotation
        } catch (_: Exception) {}
    }

    /**
     * V45 (Punkt 2): Gelöschte Seiten endgültig aus der Datei entfernen. PDFBox schreibt beim Speichern alle Objekte, die
     * noch irgendwo verwiesen werden – eine gelöschte Seite blieb so in der Datei, wenn z. B. die Startansicht
     * (/OpenAction), eine Schaltfläche oder ein anderes Objekt auf sie zeigte. Und Bilder/Schriften gelöschter Seiten
     * blieben erhalten, wenn sich die Seiten ein gemeinsames Ressourcen-Verzeichnis teilten (häufig bei Scans).
     * Hier: alle Verweise auf die entfernten Seiten kappen und gemeinsam genutzte Ressourcen der übrigen Seiten auf das
     * beschränken, was ihr Inhalt wirklich verwendet.
     */
    fun purgeRemoved(doc: PDDocument, removed: List<COSDictionary>, log: (String) -> Unit = {}) {
        if (removed.isEmpty()) return
        val gone = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()).apply { addAll(removed) }
        fun deref(b: com.tom_roush.pdfbox.cos.COSBase?): com.tom_roush.pdfbox.cos.COSBase? = if (b is COSObject) b.`object` else b
        fun isGone(b: com.tom_roush.pdfbox.cos.COSBase?) = deref(b).let { it != null && it in gone }
        /** Ziel-Array, das auf eine entfernte Seite zeigt ([Seite /XYZ …]). */
        fun deadDest(b: com.tom_roush.pdfbox.cos.COSBase?) = (deref(b) as? COSArray)?.let { a -> a.size() > 0 && isGone(a.get(0)) } == true
        var cut = 0
        val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val stack = ArrayDeque<com.tom_roush.pdfbox.cos.COSBase>()
        stack.add(doc.document.trailer)
        while (stack.isNotEmpty()) {
            val b = deref(stack.removeLast()) ?: continue
            if (b in gone || !seen.add(b)) continue
            when (b) {
                is COSDictionary -> {
                    for (k in b.keySet().toList()) {
                        if (k == COSName.PARENT) continue
                        val v = b.getItem(k)
                        if (isGone(v) || deadDest(v)) { b.removeItem(k); cut++; continue }
                        if (v != null) stack.add(v)
                    }
                }
                is COSArray -> {
                    var i = 0
                    while (i < b.size()) {
                        val v = b.get(i)
                        if (isGone(v) || deadDest(v)) { b.remove(i); cut++; continue }
                        if (v != null) stack.add(v)
                        i++
                    }
                }
                else -> {}
            }
        }
        if (cut > 0) log("Verweise auf gelöschte Seiten entfernt: $cut")
        // gemeinsam genutzte Ressourcen
        val shared = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        for (r in removed) (deref(r.getItem(COSName.RESOURCES)) as? COSDictionary)?.let { res ->
            shared.add(res)
            for (k in res.keySet()) (deref(res.getItem(k)) as? COSDictionary)?.let { shared.add(it) }
        }
        var pruned = 0
        for (p in doc.pages) {
            val res = deref(p.cosObject.getItem(COSName.RESOURCES)) as? COSDictionary ?: continue
            val touches = res in shared || res.keySet().any { k -> deref(res.getItem(k)).let { it != null && it in shared } }
            if (!touches) continue
            if (pruneResources(p, res)) pruned++
        }
        if (pruned > 0) log("Ressourcen von $pruned Seite(n) auf das Verwendete beschränkt")
    }

    /** Ressourcen einer Seite auf die im Inhalt verwendeten Namen beschränken (neues Verzeichnis, Original unberührt). */
    private fun pruneResources(p: PDPage, res: COSDictionary): Boolean {
        val used = HashMap<COSName, HashSet<COSName>>()
        fun use(cat: COSName, n: Any?) { if (n is COSName) used.getOrPut(cat) { HashSet() }.add(n) }
        try {
            val parser = com.tom_roush.pdfbox.pdfparser.PDFStreamParser(p)
            parser.parse()
            val args = ArrayList<Any?>()
            for (t in parser.tokens) {
                if (t !is com.tom_roush.pdfbox.contentstream.operator.Operator) { args.add(t); continue }
                when (t.name) {
                    "Do" -> use(COSName.XOBJECT, args.lastOrNull())
                    "Tf" -> use(COSName.FONT, args.firstOrNull())
                    "gs" -> use(COSName.EXT_G_STATE, args.lastOrNull())
                    "cs", "CS" -> use(COSName.COLORSPACE, args.lastOrNull())
                    "scn", "SCN" -> use(COSName.PATTERN, args.lastOrNull())
                    "sh" -> use(COSName.SHADING, args.lastOrNull())
                    "BDC", "DP" -> use(COSName.PROPERTIES, args.getOrNull(1))
                    "BI" -> t.imageParameters?.let { ip -> use(COSName.COLORSPACE, ip.getItem(COSName.CS) ?: ip.getItem(COSName.COLORSPACE)) }
                }
                args.clear()
            }
        } catch (_: Exception) { return false }
        val out = COSDictionary()
        for (k in res.keySet()) {
            val v = res.getDictionaryObject(k)
            if (v is COSDictionary && k in setOf(COSName.XOBJECT, COSName.FONT, COSName.EXT_G_STATE, COSName.COLORSPACE, COSName.PATTERN, COSName.SHADING, COSName.PROPERTIES)) {
                val names = used[k] ?: continue
                val sub = COSDictionary()
                for (n in names) v.getItem(n)?.let { sub.setItem(n, it) }
                if (sub.size() > 0) out.setItem(k, sub)
            } else out.setItem(k, res.getItem(k))
        }
        p.cosObject.setItem(COSName.RESOURCES, out)
        return true
    }

    /** Kopie einer eigenen Seite: Inhalt/Ressourcen gemeinsam, Anmerkungen als eigene Objekte mit neuer Kennung. */
    private fun duplicate(p: PDPage): PDPage {
        val d = COSDictionary(p.cosObject)
        d.removeItem(COSName.PARENT)
        val np = PDPage(d)
        val annots = COSArray()
        val src = p.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray
        if (src != null) for (i in 0 until src.size()) {
            val a = src.getObject(i) as? COSDictionary ?: continue
            if (a.getCOSName(COSName.SUBTYPE)?.name == "Popup" || a.getCOSName(COSName.SUBTYPE)?.name == "Widget") continue
            val c = COSDictionary(a)
            c.setItem(COSName.P, d)
            c.removeItem(COSName.getPDFName("Popup"))
            c.getString(COSName.NM)?.let { c.setString(COSName.NM, it + "-k" + UUID.randomUUID().toString().take(6)) }
            annots.add(c)
        }
        d.setItem(COSName.ANNOTS, annots)
        return np
    }

    /** Seite aus anderer PDF tief kopieren (ohne Verweise auf deren Seitenbaum). */
    private fun import(doc: PDDocument, src: PDPage): PDPage {
        materialize(src)
        val sd = src.cosObject
        sd.removeItem(COSName.PARENT)
        sd.removeItem(COSName.getPDFName("StructParents"))
        val annots = sd.getDictionaryObject(COSName.ANNOTS) as? COSArray
        if (annots != null) {
            val keep = COSArray()
            for (i in 0 until annots.size()) {
                val a = annots.getObject(i) as? COSDictionary ?: continue
                val sub = a.getCOSName(COSName.SUBTYPE)?.name
                if (sub == "Widget" || sub == "Popup") continue
                if (sub == "Link" && (a.containsKey(COSName.DEST) || (a.getDictionaryObject(COSName.A) as? COSDictionary)?.getCOSName(COSName.S)?.name == "GoTo")) continue
                a.removeItem(COSName.P); a.removeItem(COSName.getPDFName("Popup")); a.removeItem(COSName.PARENT)
                keep.add(a)
            }
            sd.setItem(COSName.ANNOTS, keep)
        }
        val cloned = PDFCloneUtility(doc).cloneForNewDocument(sd) as COSDictionary
        val np = PDPage(cloned)
        (cloned.getDictionaryObject(COSName.ANNOTS) as? COSArray)?.let { a -> for (i in 0 until a.size()) (a.getObject(i) as? COSDictionary)?.setItem(COSName.P, cloned) }
        return np
    }

    /** Bild als neue Seite (lange Seite = 842 pt). */
    fun imagePage(doc: PDDocument, bmp: Bitmap): PDPage {
        val ratio = bmp.width.toFloat() / bmp.height
        val (w, h) = if (ratio >= 1f) 842f to 842f / ratio else 842f * ratio to 842f
        val page = PDPage(PDRectangle(w, h))
        val img = if (bmp.hasAlpha()) LosslessFactory.createFromImage(doc, bmp) else JPEGFactory.createFromImage(doc, bmp, 0.9f)
        PDPageContentStream(doc, page).use { it.drawImage(img, 0f, 0f, w, h) }
        return page
    }

    /** Seitenbaum flach neu setzen. */
    private fun setPages(doc: PDDocument, pages: List<PDPage>) {
        val root = doc.documentCatalog.cosObject.getDictionaryObject(COSName.PAGES) as COSDictionary
        val kids = COSArray()
        for (p in pages) { p.cosObject.setItem(COSName.PARENT, root); kids.add(p.cosObject) }
        root.setItem(COSName.KIDS, kids)
        root.setInt(COSName.COUNT, pages.size)
        // geerbte Attribute am Wurzelknoten sind jetzt in jeder Seite → am Wurzelknoten entfernen
        root.removeItem(COSName.RESOURCES); root.removeItem(COSName.MEDIA_BOX); root.removeItem(COSName.CROP_BOX); root.removeItem(COSName.ROTATE)
    }

    /** Verweise auf nicht mehr vorhandene Seiten entfernen (Gliederung, Links, Formularfelder, Strukturbaum). */
    private fun cleanup(doc: PDDocument, pages: List<PDPage>, removed: Boolean, log: (String) -> Unit) {
        val set = pages.map { it.cosObject }.toHashSet()
        fun target(dest: Any?): COSDictionary? = when (dest) {
            is PDPageDestination -> dest.page?.cosObject
            else -> null
        }
        // V44 (3): benannte Ziele (z. B. LaTeX/hyperref: GoTo „art02.1“) vor dem Entfernen der Namensliste in
        // Seitenziele umwandeln – sonst verlieren Gliederung und Links nach dem Löschen von Seiten ihr Ziel
        // (Gliederung ausgegraut). Liefert das aufgelöste Seitenziel oder null.
        val catalog = doc.documentCatalog
        var resolvedNames = 0
        fun named(d: Any?): PDPageDestination? = (d as? PDNamedDestination)?.let {
            try { catalog.findNamedDestinationPage(it) } catch (_: Exception) { null }
        }
        // Gliederung
        try {
            catalog.documentOutline?.let { o ->
                fun walk(n: PDOutlineNode) {
                    for (it in n.children().toList()) {
                        var d = try { it.destination ?: (it.action as? PDActionGoTo)?.destination } catch (_: Exception) { null }
                        if (removed && d is PDNamedDestination) {
                            val pd = named(d)
                            if (pd != null && pd.page?.cosObject in set) { it.action = null; it.destination = pd; resolvedNames++ }
                            d = pd
                        }
                        val t = target(d)
                        if (t != null && t !in set) { it.destination = null; it.action = null }
                        walk(it)
                    }
                }
                walk(o)
            }
        } catch (e: Exception) { log("Gliederung: $e") }
        // interne Links auf entfernte Seiten
        for (p in pages) try {
            val list = p.annotations
            val keep = list.filter { a ->
                if (a !is PDAnnotationLink) return@filter true
                var d = try { a.destination ?: (a.action as? PDActionGoTo)?.destination } catch (_: Exception) { null }
                if (removed && d is PDNamedDestination) {
                    val pd = named(d)
                    if (pd != null && pd.page?.cosObject in set) { a.action = null; a.destination = pd; resolvedNames++ }
                    d = pd ?: return@filter false
                }
                val t = target(d)
                t == null || t in set
            }
            if (keep.size != list.size) p.annotations = keep
        } catch (_: Exception) {}
        if (resolvedNames > 0) log("Benannte Ziele aufgelöst: $resolvedNames")
        // Formularfelder ohne Widget auf vorhandenen Seiten
        try {
            val form = doc.documentCatalog.acroForm
            if (form != null) {
                val widgets = HashSet<COSDictionary>()
                for (p in pages) try { p.annotations.forEach { if (it.subtype == "Widget") widgets.add(it.cosObject) } } catch (_: Exception) {}
                fun prune(fields: List<com.tom_roush.pdfbox.pdmodel.interactive.form.PDField>): List<com.tom_roush.pdfbox.pdmodel.interactive.form.PDField> = fields.mapNotNull { f ->
                    when (f) {
                        is PDTerminalField -> { val w = f.widgets.filter { it.cosObject in widgets }; if (w.isEmpty()) null else { if (w.size != f.widgets.size) f.widgets = w; f } }
                        is PDNonTerminalField -> { val k = prune(f.children); if (k.isEmpty()) null else { f.children = k; f } }
                        else -> f
                    }
                }
                if (removed) form.fields = prune(form.fields)
            }
        } catch (e: Exception) { log("Formular: $e") }
        if (removed) {
            val cat = doc.documentCatalog.cosObject
            if (cat.containsKey(COSName.STRUCT_TREE_ROOT)) { cat.removeItem(COSName.STRUCT_TREE_ROOT); cat.removeItem(COSName.MARK_INFO); log("Strukturbaum entfernt (verwies auf gelöschte Seiten)") }
            cat.removeItem(COSName.getPDFName("Threads"))
            cat.removeItem(COSName.DESTS)
            (cat.getDictionaryObject(COSName.NAMES) as? COSDictionary)?.removeItem(COSName.DESTS)
        }
    }

    // ---------------------------------------------------------------- Neue Dokumente

    fun newDocument(w: Float, h: Float, count: Int): PDDocument {
        val d = PDDocument()
        repeat(count.coerceIn(1, 500)) { d.addPage(PDPage(PDRectangle(w, h))) }
        d.documentInformation.creator = open.pdfreader.ultimate.BuildConfig.APP_NAME
        return d
    }

    /**
     * V45 (Punkt 4): Gliederung beim Zusammenführen (Einstellungen › Gliederung).
     * KEEP = unverändert übernehmen, NONE = keine Gliederung, FILES = je Datei ein oberster Punkt (Dateiname) mit der
     * Gliederung der Datei darunter, FILES_NUM = ebenso mit „01. “ vor dem Dateinamen, NUM = nur „01“, „02“ …
     */
    enum class MergeOutline(val key: String) {
        KEEP("keep"), NONE("none"), FILES("files"), FILES_NUM("files_num"), NUM("num");
        companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } ?: KEEP }
    }

    /** Titel des obersten Gliederungspunkts für Datei Nr. [i] (0-basiert) aus [count] Dateien. */
    fun mergeTitle(mode: MergeOutline, i: Int, count: Int, name: String): String {
        val digits = maxOf(2, count.toString().length)
        val num = (i + 1).toString().padStart(digits, '0')
        val base = name.removeSuffix(".pdf").removeSuffix(".PDF")
        return when (mode) { MergeOutline.FILES_NUM -> "$num. $base"; MergeOutline.NUM -> num; else -> base }
    }

    /** Mehrere PDFs zusammenführen (Gliederungen und Formulare werden übernommen). */
    fun merge(files: List<File>, out: OutputStream, log: (String) -> Unit = {}) = merge(files, files.map { it.name }, MergeOutline.KEEP, out, log)

    /** V45: Zusammenführen in der gewählten Reihenfolge, Gliederung nach [mode]; [names] = Dateinamen vor dem Zusammenführen. */
    fun merge(files: List<File>, names: List<String>, mode: MergeOutline, out: OutputStream, log: (String) -> Unit = {}) {
        val mem = MemoryUsageSetting.setupMixed(128L * 1024 * 1024)
        val srcs = ArrayList<PDDocument>()
        try {
            PDDocument(mem).use { dest ->
                val m = PDFMergerUtility()
                val starts = ArrayList<Int>()
                val tops = ArrayList<Int>()
                fun topCount() = try { dest.documentCatalog.documentOutline?.children()?.count() ?: 0 } catch (_: Exception) { 0 }
                for (f in files) {
                    val src = PDDocument.load(f, mem); srcs.add(src)
                    starts.add(dest.numberOfPages)
                    val before = topCount()
                    m.appendDocument(dest, src)
                    tops.add(topCount() - before)
                }
                when (mode) {
                    MergeOutline.KEEP -> {}
                    MergeOutline.NONE -> { dest.documentCatalog.documentOutline = null; log("Gliederung beim Zusammenführen entfernt") }
                    else -> {
                        val all = readOutline(dest)
                        var k = 0
                        val nodes = files.indices.map { i ->
                            val kids = all.subList(k.coerceAtMost(all.size), (k + tops[i]).coerceAtMost(all.size)).toMutableList(); k += tops[i]
                            ONode(mergeTitle(mode, i, files.size, names.getOrElse(i) { files[i].name }), starts[i], kids, open = false)
                        }
                        writeOutline(dest, nodes)
                        log("Gliederung: je Datei ein oberster Punkt (${mode.key})")
                    }
                }
                dest.documentInformation.creator = open.pdfreader.ultimate.BuildConfig.APP_NAME
                dest.save(out)
            }
        } finally { srcs.forEach { try { it.close() } catch (_: Exception) {} } }
        log("Zusammengeführt: ${files.size} Dateien")
    }

    /** Teil eines Dokuments (Seitenindizes in Reihenfolge) als neue Datei schreiben. */
    fun extract(src: File, indices: List<Int>, out: OutputStream, log: (String) -> Unit = {}) {
        PDDocument.load(src, MemoryUsageSetting.setupMixed(96L * 1024 * 1024)).use { d ->
            apply(d, indices.map { Item(Src.Own(it)) }, clean = true, log = log)
            d.save(out)
        }
    }

    /** Seitenangaben wie „1-3, 5, 8-“ (1-basiert) → Indizes. */
    fun parseRanges(spec: String, count: Int): List<Int>? {
        val out = ArrayList<Int>()
        for (part in spec.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }) {
            val m = Regex("""^(\d*)\s*[-–]\s*(\d*)$""").find(part)
            if (m != null) {
                val a = m.groupValues[1].toIntOrNull() ?: 1
                val b = m.groupValues[2].toIntOrNull() ?: count
                if (a < 1 || b > count || a > b) return null
                for (i in a..b) out.add(i - 1)
            } else {
                val n = part.toIntOrNull() ?: return null
                if (n < 1 || n > count) return null
                out.add(n - 1)
            }
        }
        return out.takeIf { it.isNotEmpty() }
    }

    // ---------------------------------------------------------------- Seitenbezeichnungen

    /** Nummerierungsbereich: ab Seite (0-basiert), Stil (D, r, R, a, A oder leer), Präfix, Startnummer. */
    data class LabelRange(val start: Int, val style: String?, val prefix: String, val first: Int)

    fun labelRanges(doc: PDDocument): List<LabelRange> {
        val pl = try { doc.documentCatalog.pageLabels } catch (_: Exception) { null } ?: return emptyList()
        val out = ArrayList<LabelRange>()
        for (i in 0 until doc.numberOfPages) pl.getPageLabelRange(i)?.let { r -> out.add(LabelRange(i, r.style, r.prefix ?: "", r.start)) }
        return out
    }

    fun labels(doc: PDDocument): Array<String>? = try { doc.documentCatalog.pageLabels?.labelsByPageIndices } catch (_: Exception) { null }

    fun setLabelRanges(doc: PDDocument, ranges: List<LabelRange>) {
        if (ranges.isEmpty()) { doc.documentCatalog.pageLabels = null; doc.documentCatalog.cosObject.removeItem(COSName.PAGE_LABELS); return }
        val pl = PDPageLabels(doc)
        val sorted = ranges.sortedBy { it.start }.distinctBy { it.start }.let { if (it.first().start != 0) listOf(LabelRange(0, PDPageLabelRange.STYLE_DECIMAL, "", 1)) + it else it }
        for (r in sorted) {
            val item = PDPageLabelRange()
            if (!r.style.isNullOrEmpty()) item.style = r.style
            if (r.prefix.isNotEmpty()) item.prefix = r.prefix
            item.start = r.first.coerceAtLeast(1)
            pl.setLabelItem(r.start, item)
        }
        doc.documentCatalog.pageLabels = pl
    }

    /** Bezeichnung nach Bereich berechnen (Vorschau ohne PDF). */
    fun labelFor(ranges: List<LabelRange>, page: Int): String {
        val r = ranges.filter { it.start <= page }.maxByOrNull { it.start } ?: return (page + 1).toString()
        val n = r.first + (page - r.start)
        val num = when (r.style) {
            "D" -> n.toString()
            "r" -> roman(n).lowercase()
            "R" -> roman(n)
            "a" -> letters(n).lowercase()
            "A" -> letters(n)
            else -> ""
        }
        return r.prefix + num
    }

    fun roman(n0: Int): String {
        var n = n0.coerceIn(1, 3999)
        val v = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val s = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        val sb = StringBuilder()
        for (i in v.indices) while (n >= v[i]) { sb.append(s[i]); n -= v[i] }
        return sb.toString()
    }

    private fun letters(n: Int): String {
        val k = (n - 1).coerceAtLeast(0)
        val ch = 'A' + (k % 26)
        return ch.toString().repeat(k / 26 + 1)
    }

    // ---------------------------------------------------------------- Gliederung (Outline)

    class ONode(
        var title: String,
        var page: Int,
        val children: MutableList<ONode> = ArrayList(),
        val open: Boolean = false,
        val originalIndex: Int = -1,
        val originalPage: Int = -1,
        /**
         * V46: Lage des Ziels auf der Seite (pt von der Oberkante der CropBox), z. B. die Überschrift eines Artikels mitten
         * auf der Seite (automatische Gliederung). null = Seitenanfang. Gilt nur, solange [page] nicht geändert wurde.
         */
        var yFromTop: Float? = null,
    )

    internal fun outlineItems(root: PDOutlineNode) = sequence {
        val seen = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
        val pending = ArrayDeque<Pair<PDOutlineItem, Int>>()
        root.firstChild?.let { pending.addLast(it to 0) }
        while (pending.isNotEmpty()) {
            val (item, depth) = pending.removeLast()
            if (!seen.add(item.cosObject)) continue
            yield(item to depth)
            item.nextSibling?.let { pending.addLast(it to depth) }
            item.firstChild?.let { pending.addLast(it to depth + 1) }
        }
    }

    fun readOutline(doc: PDDocument): MutableList<ONode> {
        val root = try { doc.documentCatalog.documentOutline } catch (_: Exception) { null } ?: return ArrayList()
        val nodes = ArrayList<ONode>()
        val levels = ArrayList<MutableList<ONode>>().apply { add(nodes) }
        for ((index, entry) in outlineItems(root).withIndex()) {
            val (item, depth) = entry
            val page = try {
                item.findDestinationPage(doc)?.let(doc.pages::indexOf)
                    ?: ((item.destination ?: (item.action as? PDActionGoTo)?.destination) as? PDPageDestination)?.pageNumber
                    ?: -1
            } catch (_: Exception) { -1 }
            while (levels.size > depth + 1) levels.removeAt(levels.lastIndex)
            // V46: Lage des Ziels (/XYZ top) merken – bleibt so auch bei „Rückgängig“ und beim Umschreiben erhalten
            val yTop = try {
                val dest = item.destination ?: (item.action as? PDActionGoTo)?.destination
                if (page >= 0 && dest is com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination && dest.top >= 0)
                    (doc.getPage(page).cropBox.upperRightY - dest.top).takeIf { it > 0f } else null
            } catch (_: Exception) { null }
            val node = ONode(item.title.orEmpty(), page, open = item.isNodeOpen, originalIndex = index, originalPage = page, yFromTop = yTop)
            levels[depth].add(node)
            levels.add(node.children)
        }
        return nodes
    }

    class Pruned(val nodes: List<ONode>, val removed: Int)

    /**
     * V49 (Punkt 19b): Gliederungspunkte entfernen, die auf eine der Seiten [gone] zeigen. Ihre Unterpunkte auf erhaltenen
     * Seiten rücken an ihre Stelle.
     */
    fun pruneOutline(nodes: List<ONode>, gone: Set<Int>): Pruned {
        var removed = 0
        fun walk(l: List<ONode>): List<ONode> {
            val out = ArrayList<ONode>()
            for (n in l) {
                val kids = walk(n.children)
                if (n.page in gone) { removed++; out.addAll(kids) }
                else { n.children.clear(); n.children.addAll(kids); out.add(n) }
            }
            return out
        }
        val res = walk(nodes)
        return Pruned(res, removed)
    }

    fun writeOutline(doc: PDDocument, nodes: List<ONode>) {
        if (nodes.isEmpty()) { doc.documentCatalog.documentOutline = null; return }
        val previous = doc.documentCatalog.documentOutline
        val originals = previous?.let { outlineItems(it).map { (item, _) -> item.cosObject }.toList() }.orEmpty()
        val structure = setOf(COSName.TITLE, COSName.PARENT, COSName.PREV, COSName.NEXT, COSName.FIRST, COSName.LAST, COSName.COUNT)
        val outline = PDDocumentOutline()
        fun add(parent: PDOutlineNode, n: ONode) {
            val item = PDOutlineItem()
            val original = originals.getOrNull(n.originalIndex)
            item.title = if (original != null) n.title else n.title.ifBlank { tr("(ohne Titel)") }
            val keepTarget = original != null && n.page == n.originalPage
            original?.entrySet()?.forEach { (key, value) ->
                if (key !in structure && (keepTarget || (key != COSName.DEST && key != COSName.A))) {
                    item.cosObject.setItem(key, value)
                }
            }
            if (!keepTarget && n.page in 0 until doc.numberOfPages) {
                val p = doc.getPage(n.page)
                val d = PDPageXYZDestination()
                d.page = p
                // V46: neue Punkte (z. B. automatische Gliederung) zeigen auf ihre Überschrift statt auf den Seitenanfang
                val y = n.yFromTop?.takeIf { n.originalIndex < 0 || n.page == n.originalPage }
                d.top = if (y != null) (p.cropBox.upperRightY - y + 1f).coerceIn(p.cropBox.lowerLeftY, p.cropBox.upperRightY).toInt()
                    else p.cropBox.upperRightY.toInt()
                d.left = p.cropBox.lowerLeftX.toInt()
                item.destination = d
            }
            parent.addLast(item)
            for (c in n.children) add(item, c)
            if (n.open && n.children.isNotEmpty()) item.openNode()
        }
        for (n in nodes) add(outline, n)
        outline.openNode()
        doc.documentCatalog.documentOutline = outline
        if (previous == null) doc.documentCatalog.pageMode = com.tom_roush.pdfbox.pdmodel.PageMode.USE_OUTLINES
    }

    @Suppress("unused") private val keep = listOf(COSInteger.ZERO, COSObject::class, PDPageFitWidthDestination::class)
}
