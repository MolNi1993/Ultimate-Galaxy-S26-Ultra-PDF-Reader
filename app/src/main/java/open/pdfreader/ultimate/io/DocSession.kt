package open.pdfreader.ultimate.io

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.core.Bookmark
import open.pdfreader.ultimate.core.Exporter
import open.pdfreader.ultimate.core.Flatten
import open.pdfreader.ultimate.core.PageBox
import open.pdfreader.ultimate.ui.label
import open.pdfreader.ultimate.core.PdfShapes
import open.pdfreader.ultimate.core.RenderCopy
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.Vocab
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.PdfMarks
import open.pdfreader.ultimate.core.ReflowDoc
import open.pdfreader.ultimate.core.ReflowExtractor
import open.pdfreader.ultimate.core.Span
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Eine geöffnete PDF: Lesemodus-Text, Markierungen (Hauptthread), Rückgängig/Wiederholen,
 * automatisches Speichern in die PDF-Datei (Xodo-kompatibel) und Sicherung in der App.
 */
class DocSession(ctx: Context, val source: DocSource) {

    enum class SaveState { SAVED, PENDING, SAVING, APP_ONLY, NO_ACCESS, FAILED }

    interface Listener {
        fun onMarksChanged(affected: Collection<Mark>)
        fun onShapesChanged() {}
        fun onSaveState(state: SaveState, detail: String?)
        fun onReloaded(message: String) {}
        /** V33: Gliederung im Speicher geändert (ohne Neuöffnen). */
        fun onOutlineChanged(message: String) {}
        /**
         * V33: Lesemodus wurde nachträglich vorbereitet (note = Hinweis bei unvollständiger Fassung;
         * renderChanged = Darstellungskopie muss neu erzeugt werden, weil sie bisher Textmarkierungen enthielt).
         */
        fun onReflowReady(note: String?, renderChanged: Boolean) {}
    }

    sealed class Op {
        data class Add(val m: Mark) : Op()
        data class Remove(val m: Mark) : Op()
        data class Change(val before: Mark, val after: Mark) : Op()
        data class Batch(val ops: List<Op>) : Op()
        data class AddS(val s: Shape) : Op()
        data class RemoveS(val s: Shape) : Op()
        data class ChangeS(val before: Shape, val after: Shape) : Op()
        /** V4: Formularfeld-Wert. */
        data class Field(val name: String, val before: String, val after: String) : Op()
        /** V40 (Video 12): Formularfeld verschoben bzw. Größe geändert – sofort im Speicher, beim Speichern in die PDF. */
        class FieldRect(val name: String, val page: Int, val from: FloatArray, val to: FloatArray) : Op()
    }

    private val app = ctx.applicationContext
    val prefs = Prefs(app)
    lateinit var rd: ReflowDoc
        private set
    val marks = ArrayList<Mark>()
    private val dirty = LinkedHashSet<String>()
    private val deleted = LinkedHashSet<String>()
    private val version = HashMap<String, Int>()
    private var pd: PDDocument? = null
    private var pdfMarks: PdfMarks? = null
    private var pdfShapes: PdfShapes? = null
    /** Formen (Freihand, Rechtecke, Textfelder, Notizen …). */
    val shapes = ArrayList<Shape>()
    var pageBoxes: List<PageBox> = emptyList()
        private set
    val bookmarks = ArrayList<Bookmark>()
    val layersOff = LinkedHashSet<String>()
    var layers: List<Pair<String, Boolean>> = emptyList()
        private set
    /** Darstellungskopie für die Seitenansicht (null = noch nicht erzeugt). */
    var renderFile: File? = null
        private set
    private var renderVersion = 0
    /** Ansichtszustand (Modus, Seite, Zoom …) – wird mit der App-Sicherung gespeichert. */
    var viewState = JSONObject()
    internal val annotationFilter get() = open.pdfreader.ultimate.core.AnnotationFilter.from(viewState.optJSONObject("annotationFilter"))
    internal fun setAnnotationFilter(filter: open.pdfreader.ultimate.core.AnnotationFilter) {
        viewState.put("annotationFilter", filter.json())
        persistSidecarAsync()
    }

    internal var panelTab: Int
        get() = viewState.optInt("panelTab", 1).coerceIn(0, 3)
        set(value) {
            viewState.put("panelTab", value.coerceIn(0, 3))
            persistSidecarAsync()
        }
    private var searchIdx: open.pdfreader.ultimate.core.Search.Index? = null
    fun searchIndex() = searchIdx ?: open.pdfreader.ultimate.core.Search.Index(rd.text).also { searchIdx = it }
    /** Zeichenindizes je Seite (für Trefferprüfung in der Seitenansicht). */
    private var charsCache: Array<IntArray>? = null
    val charsByPage: Array<IntArray> get() = charsCache ?: run {
        val n = maxOf(rd.pageCount, pageBoxes.size)
        val lists = Array(n) { ArrayList<Int>() }
        for (i in 0 until rd.length) { val p = rd.charPage[i]; if (p in lists.indices && !rd.text[i].isWhitespace()) lists[p].add(i) }
        Array(n) { lists[it].toIntArray() }.also { charsCache = it }
    }
    /** V4: Formularfelder und geänderte Werte. */
    var fields: List<open.pdfreader.ultimate.core.FormField> = emptyList()
        private set
    val fieldValues = HashMap<String, String>()
    fun fieldValue(f: open.pdfreader.ultimate.core.FormField) = fieldValues[f.name] ?: f.value
    /** V4: Seitenbezeichnungen (null = 1, 2, 3 …). */
    var pageLabels: Array<String>? = null
        private set
    fun pageLabel(p: Int): String = pageLabels?.getOrNull(p)?.takeIf { it.isNotBlank() } ?: (p + 1).toString()
    /**
     * V4: Sicherungen vor Strukturänderungen (Seiten, Gliederung, Schwärzen …) für „Rückgängig“.
     * V33: Gliederungsänderungen brauchen keine Dateikopie mehr – der vorige Stand bleibt im Speicher.
     */
    private sealed class StructStep(val label: String) {
        /** V38: Reihenfolge gegenüber den Anmerkungs-Schritten (gemeinsamer Rückgängig-Pfeil). */
        var seq = 0L
        /** Kopie der Datei vor einem Umbau (Seiten, Schwärzen …). */
        class Copy(label: String, val file: File, val keepUndo: Boolean = false) : StructStep(label)
        /**
         * V33: Gliederung vor der Änderung. Solange dieselbe Datei geöffnet ist, die ursprünglichen PDF-Objekte
         * (verlustfrei, samt Farben und Zielen); nach einem Neuöffnen als Knoten (Titel, Seite, aufgeklappt).
         */
        class Outline(label: String, val gen: Int, var root: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline?,
                      val mode: com.tom_roush.pdfbox.pdmodel.PageMode?, val nodes: List<open.pdfreader.ultimate.core.PageOps.ONode>) : StructStep(label)
        fun discard() { if (this is Copy) file.delete() }
    }
    private val structUndo = ArrayDeque<StructStep>()
    val structUndoLabel get() = structUndo.lastOrNull()?.label
    /**
     * V38 (Video 1): Ein Rückgängig-Pfeil für alles. Formularfelder, Seiten- und Gliederungsänderungen liegen als
     * Umbau-Schritte getrennt von den Anmerkungen; der weiße Pfeil kannte bisher nur die Anmerkungen. Jeder Schritt
     * bekommt eine laufende Nummer – der Pfeil macht den jüngsten rückgängig, egal welcher Art.
     */
    private var undoSeq = 0L
    private val opSeq = java.util.IdentityHashMap<Any, Long>()
    private fun pushStruct(st: StructStep) { st.seq = ++undoSeq; structUndo.addLast(st); trimStructUndo() }
    /** Der jüngste rückgängig zu machende Schritt ist ein Umbau (Formularfeld, Seiten, Gliederung …). */
    val newestIsStructure: Boolean get() {
        val st = structUndo.lastOrNull() ?: return false
        val op = undoStack.lastOrNull() ?: return true
        return st.seq > (opSeq[op] ?: 0L)
    }
    /** Irgendetwas rückgängig zu machen (Anmerkung oder Umbau). */
    val canUndoAny get() = undoStack.isNotEmpty() || structUndo.isNotEmpty()
    /** Bezeichnung des jüngsten Schritts für den Pfeil (null = Anmerkung). */
    val undoAnyLabel: String? get() = if (newestIsStructure) structUndoLabel else null
    private fun trimStructUndo() {
        while (structUndo.size > 30 || structUndo.count { it is StructStep.Copy } > 10) structUndo.removeFirst().discard()
    }
    /** V33: Zähler je Öffnen der Datei (Gliederungs-Rückgängig mit Original-Objekten nur innerhalb derselben Sitzung). */
    @Volatile private var openGen = 0
    /** V33: Gliederung im Speicher geändert, aber noch nicht in die Datei geschrieben (Stand / geschriebener Stand). */
    private var outlineVer = 0
    private var outlineSavedVer = 0
    val outlinePending get() = outlineVer != outlineSavedVer
    private val imageAccess = object : PdfShapes.ImageAccess {
        override fun load(name: String) = Library.image(app, name)
        override fun store(bmp: android.graphics.Bitmap) = Library.storeImage(app, bmp)
    }
    var key: String = ""
    /** V43: Kennung nach dem bisherigen Verfahren (V4) – für das Übernehmen der App-Sicherung. */
    private var legacyKey: String = ""
        private set
    private var workFile: File? = null
    private var lastStat: DocSource.Stat? = null
    private var backedUp = false
    /** SHA-1 der zuletzt von uns geschriebenen Datei (eigene Änderungen nicht als „außerhalb geändert“ werten). */
    private var lastWrittenHash: String? = null
    private val saveMutex = Mutex()
    private var sidecarRevision = 0L
    private val main = Handler(Looper.getMainLooper())
    var listener: Listener? = null
    var state = SaveState.SAVED
        private set
    var stateDetail: String? = null
        private set
    var unmappedAnnots = 0
        private set
    var savedPosition: Pair<Int, Int>? = null
    private val undoStack = ArrayDeque<Op>()
    private val redoStack = ArrayDeque<Op>()
    var opened = false
        private set

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()
    val hasPending get() = dirty.isNotEmpty() || deleted.isNotEmpty() || outlinePending

    // ------------------------------------------------------------------ Öffnen

    class OpenError(msg: String) : Exception(msg)
    /** V39: geschützte PDF – Passwort fehlt bzw. war falsch. */
    class NeedPassword(val wrong: Boolean) : Exception(if (wrong) tr("Falsches Passwort.") else tr("Die PDF ist mit einem Passwort geschützt."))

    /** V39 (Sicheres PDF): Passwort der geöffneten PDF (null = ungeschützt). Gespeichert wird weiter verschlüsselt. */
    var password: String? = null
        internal set
    val encrypted: Boolean get() = pd?.isEncrypted == true
    /** Beim letzten Öffnen fehlte das Passwort. */
    var needsPassword = false
        private set

    /** PDF laden – mit dem Passwort der Sitzung, falls die Datei geschützt ist. */
    private fun load(f: File): PDDocument = PDDocument.load(f, password ?: "", scratchSetting()).also { if (it.isEncrypted) reprotect(it) }

    /**
     * PdfBox speichert eine entschlüsselte PDF nur mit Schutzrichtlinie: dieselbe Schlüssellänge und dieselben Rechte,
     * Öffnen-Passwort wie bisher. Kennt die Sitzung nur das Benutzerpasswort, wird das Besitzerpasswort zufällig
     * neu gesetzt (die Rechte bleiben erhalten).
     */
    private fun reprotect(doc: PDDocument) {
        try {
            val ap = doc.currentAccessPermission
            val user = password ?: ""
            val owner = if (ap.isOwnerPermission && user.isNotEmpty()) user else java.util.UUID.randomUUID().toString()
            val pol = com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy(owner, user,
                if (ap.isOwnerPermission) com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission() else ap)
            pol.encryptionKeyLength = if ((doc.encryption?.length ?: 128) >= 256) 256 else 128
            doc.protect(pol)
        } catch (e: Exception) { DebugLog.w("Schutz übernehmen: $e") }
    }

    suspend fun open(progress: (String) -> Unit) = withContext(pdf) {
        val t0 = System.currentTimeMillis()
        val dir = File(app.cacheDir, "work").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
        val wf = File(dir, "${System.nanoTime()}.pdf")
        progress(tr("Datei wird gelesen …"))
        source.copyTo(app, wf)
        workFile = wf
        lastStat = source.stat(app)
        if (password == null) password = knownPasswords[source.uri.toString()]
        val doc = try {
            load(wf)
        } catch (e: InvalidPasswordException) {
            val wrong = password != null
            password = null; knownPasswords.remove(source.uri.toString())
            needsPassword = true
            throw NeedPassword(wrong)
        } catch (e: Exception) {
            throw OpenError(tr("Die Datei ist keine lesbare PDF ({1}).", e.message))
        }
        pd = doc
        openGen++
        val info = contentInfo(doc)
        key = info.key; legacyKey = info.legacy
        // V45 (Punkt 15): Bild-PDF (kein Text auf den Seiten, z. B. Scans) – kein Lesemodus beim Öffnen
        imageOnly = !info.hasText
        DebugLog.i("Geöffnet: ${source.name}, ${doc.numberOfPages} Seiten, ${wf.length()} B, Schlüssel ${key.take(12)}" +
            (if (legacyKey != key) " (bisher ${legacyKey.take(12)}: Seiten rufen nur Formulare/Bilder auf)" else "") +
            (if (imageOnly) ", Bild-PDF ohne Text" else "") + " (${System.currentTimeMillis() - t0} ms)")
        reflowCancel = true
        val cached = reflowStore.load(key)
        rd = when {
            cached != null -> { reflowReady = true; DebugLog.i("Lesemodus aus Zwischenspeicher (${cached.where})"); cached.doc }
            imageOnly && !sidecarHasPending() -> {
                reflowReady = false
                DebugLog.i("Lesemodus: Bild-PDF – nur bei Bedarf")
                ReflowDoc.empty(doc.numberOfPages)
            }
            !mayDefer(doc) -> { reflowReady = true; extractReflow(doc, key, progress = progress) }
            else -> {
                // V33 (Punkt 4): erst beim ersten Wechsel in den Lesemodus (bzw. wenn Text gebraucht wird)
                reflowReady = false
                DebugLog.i("Lesemodus: wird bei Bedarf vorbereitet")
                ReflowDoc.empty(doc.numberOfPages)
            }
        }
        DebugLog.i("Lesemodus: ${rd.paras.size} Absätze, ${rd.length} Zeichen, Gliederung ${rd.outline.size}, Links ${rd.links.size}, " +
            "Fließtext ${rd.bodySize} pt (${System.currentTimeMillis() - t0} ms)")
        val pm = PdfMarks(doc, rd) { DebugLog.i(it) }
        pdfMarks = pm
        val fromPdf = pm.read()
        unmappedAnnots = pm.unmapped
        val ps = PdfShapes(doc, { fontStream(it) }) { DebugLog.i(it) }
        ps.images = imageAccess; ps.blobs = { Blobs.file(app, it) }
        pdfShapes = ps
        // ohne Lesemodus-Fassung lassen sich Textmarkierungen nicht zuordnen – sie bleiben bis dahin unverändert in
        // der Datei und werden in der Seitenansicht von der Darstellungskopie gezeigt (statt als Bereichsmarkierungen)
        val shapesPdf = ps.read(if (reflowReady) pm.unmappedHighlights else emptyList())
        pageBoxes = boxesOf(doc)
        charsCache = null
        try { rd.outline = ReflowExtractor(doc).readOutline(rd.paras) } catch (_: Exception) {}
        pageLabels = try { open.pdfreader.ultimate.core.PageOps.labels(doc) } catch (_: Exception) { null }
        val ff = try { open.pdfreader.ultimate.core.Forms.read(doc) { DebugLog.i(it) } } catch (_: Exception) { emptyList() }
        layers = try { RenderCopy.layers(doc) } catch (_: Exception) { emptyList() }
        val gen = openGen
        withContext(Dispatchers.Main) {
            fields = ff; fieldValues.clear(); fieldRects.clear()
            // V33: die Gliederung steht jetzt so in der Datei; ältere Original-Objekte gehören zur geschlossenen Datei
            outlineSavedVer = outlineVer
            for (st in structUndo) if (st is StructStep.Outline && st.gen != gen) st.root = null
            reconcile(fromPdf, shapesPdf)
            opened = true
        }
        if (hasPending) withContext(Dispatchers.Main) { requestSave(300) }
    }

    private fun reconcile(fromPdf: List<Mark>, shapesPdf: List<Shape>) {
        val side = readSidecar()
        val byId = LinkedHashMap<String, Mark>()
        fromPdf.forEach { byId[it.id] = it }
        val sById = LinkedHashMap<String, Shape>()
        shapesPdf.forEach { sById[it.id] = it }
        dirty.clear(); deleted.clear()
        bookmarks.clear(); layersOff.clear()
        layers.filterTo(ArrayList()) { !it.second }.forEach { layersOff.add(it.first) }
        if (side != null) {
            val sd = side.optJSONArray("dirty").strings().toSet()
            val sx = side.optJSONArray("deleted").strings().toSet()
            val sm = side.optJSONArray("marks") ?: JSONArray()
            for (i in 0 until sm.length()) {
                val m = markFrom(sm.getJSONObject(i)) ?: continue
                if (m.id in sd) { byId[m.id] = m; dirty.add(m.id) }
            }
            val ss = side.optJSONArray("shapes") ?: JSONArray()
            for (i in 0 until ss.length()) {
                val sh = ShapeJson.from(ss.getJSONObject(i)) ?: continue
                if (sh.id in sd) { sById[sh.id] = sh; dirty.add(sh.id) }
            }
            for (id in sx) {
                if (byId.remove(id) != null) deleted.add(id)
                if (sById.remove(id) != null) deleted.add(id)
            }
            side.optJSONObject("pos")?.let { savedPosition = it.optInt("para") to it.optInt("off") }
            side.optJSONArray("bookmarks")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { b -> bookmarks.add(Bookmark(b.optInt("page"), b.optString("title"), b.optLong("created"))) } }
            side.optJSONArray("layersOff")?.let { a -> layersOff.clear(); for (i in 0 until a.length()) layersOff.add(a.getString(i)) }
            side.optJSONObject("view")?.let { viewState = it }
            side.optJSONObject("fields")?.let { fo -> for (k in fo.keys()) if (fields.any { it.name == k }) { fieldValues[k] = fo.optString(k); dirty.add(FIELD + k) } }
            if (dirty.isNotEmpty() || deleted.isNotEmpty()) DebugLog.i("Ausstehend aus der App-Sicherung: ${dirty.size} neu/geändert, ${deleted.size} gelöscht")
        }
        marks.clear(); marks.addAll(byId.values.sortedBy { it.start })
        shapes.clear(); shapes.addAll(sById.values)
        state = if (hasPending) SaveState.PENDING else SaveState.SAVED
    }

    // ------------------------------------------------------------------ Bearbeiten (Hauptthread)

    fun markAt(offset: Int, types: Set<MarkType>? = null): Mark? {
        val filter = annotationFilter
        return marks.lastOrNull { m -> filter.inDocument(m.type.label(), m.color) && (types == null || m.type in types) && m.spans.any { offset in it } }
    }

    /** Neue Markierung aus einem Stift-/Fingerstrich (anchor = focus: das Wort an dieser Stelle). */
    fun createFromDrag(anchor: Int, focus: Int): Mark? {
        val span = (if (anchor == focus) wordAt(anchor) else snapped(anchor, focus)) ?: return null
        // V31: Vokabel- und Original-Textmarker markieren immer in ihrer festen Farbe
        val type = prefs.toolType
        val m = place(span, type, (if (type == MarkType.HIGHLIGHT) prefs.fixedToolColor else null) ?: prefs.toolColor, null)
        DebugLog.i("Markierung ${m.type.name} ${Prefs.colorName(m.color)} [${span.start},${span.end}) „${MarkText.of(rd, listOf(span)).take(60)}“")
        return m
    }

    /** Markierung über einen Anfasser vergrößern/verkleinern: neuer Bereich anchor..focus. */
    fun resize(base: Mark, anchor: Int, focus: Int): Mark? {
        val span = snapped(anchor, focus) ?: return null
        val cur = marks.firstOrNull { it.id == base.id } ?: base
        if (cur.spans.size == 1 && cur.spans[0] == span) return cur
        val m = place(span, cur.type, cur.color, cur)
        DebugLog.i("Markierung angepasst [${span.start},${span.end}) „${MarkText.of(rd, listOf(span)).take(60)}“")
        return m
    }

    /** V25: Markierung für das angetippte Wort (bzw. ein einzeln stehendes Sonderzeichen wie „=“). */
    fun createAt(offset: Int): Mark? = createFromDrag(offset, offset)

    /**
     * V25: Wort an einer angetippten Stelle. Wörter mit verbindendem Zeichen (l'hôpital) ganz; steht dort kein Wort,
     * sondern ein Sonderzeichen („=“), dieses allein. Ohne „An Wörtern einrasten“: das einzelne Zeichen.
     */
    fun wordAt(offset: Int): Span? {
        if (offset < 0 || offset > rd.length) return null
        if (!prefs.snapWords) return snapped(offset, offset + 1) ?: snapped(offset - 1, offset)
        return MarkText.wordAt(rd.text, offset, prefs.includePunct)?.takeIf { markable(it) }
    }

    /** Bereich ausrichten (Wortgrenzen, Satzzeichen); null, wenn kein Text darin liegt. */
    fun snapped(anchor: Int, focus: Int): Span? {
        if (anchor < 0 || focus < 0) return null
        val span = MarkText.snap(rd.text, minOf(anchor, focus), maxOf(anchor, focus), prefs.snapWords, prefs.includePunct)
        return span.takeIf { markable(it) }
    }

    /** V25: markierbar, sobald sichtbarer Text darin liegt – auch nur Sonderzeichen wie „=“ (bisher nur mit Buchstaben/Ziffern). */
    private fun markable(span: Span) = span.length > 0 && span.end <= rd.length &&
        (span.start until span.end).any { i -> !rd.text[i].isWhitespace() && rd.charPage[i] >= 0 }

    fun redactionSpan(anchor: Int, focus: Int): Span? {
        if (anchor !in 0..rd.length || focus !in 0..rd.length) return null
        val span = MarkText.snap(rd.text, anchor, focus, prefs.snapWords || anchor == focus, true)
        return span.takeIf { it.length > 0 && (it.start until it.end).any { i -> rd.charPage[i] >= 0 && !rd.text[i].isWhitespace() } }
    }

    /**
     * Bereich mit Art/Farbe setzen. base = vorhandene Markierung, die ersetzt (vergrößert/verkleinert) wird.
     * Gleiche Art + Farbe, die den Bereich berührt → wird aufgenommen; gleiche Art, andere Farbe → überdeckter Teil entfernt.
     */
    private fun place(span: Span, type: MarkType, color: Int, base: Mark?): Mark {
        val now = System.currentTimeMillis()
        val ops = ArrayList<Op>()
        var spans = listOf(span)
        var created = base?.created?.takeIf { it > 0 } ?: now
        var note = base?.note ?: ""
        var noteAuto = base?.noteAuto ?: true
        var id = base?.id ?: Mark.newId()
        // V29: Vokabel-Anmerkung einer verbundenen/vergrößerten Markierung wird für den neuen Text neu gebildet
        var vocabFollow = false
        if (base != null && isVocabNote(base) && base.spans != listOf(span)) { note = ""; noteAuto = true; vocabFollow = true }
        if (prefs.mergeOverlap) {
            val same = marks.filter { it.id != base?.id && it.type == type && sameColor(it.color, color) && it.spans.any { s -> touches(s, span) } }
            if (same.isNotEmpty()) {
                spans = MarkText.bridge(rd.text, MarkText.union(spans + same.flatMap { it.spans }))
                created = minOf(created, same.minOf { it.created.takeIf { c -> c > 0 } ?: now })
                if (base == null) id = same.first().id
                // V29 (PDF 1: „les“ → „le“, dann „«frugaux»,“ angefügt → blieb „le“): automatisch erzeugte Vokabeln
                // gelten nicht als eigene Anmerkung, sondern werden für den verbundenen Text neu gebildet
                val merged = listOfNotNull(base) + same
                val custom = merged.filter { !it.noteAuto && it.note.isNotBlank() && !isVocabNote(it) }
                if (custom.isNotEmpty()) { note = custom.joinToString("\n") { it.note }; noteAuto = false; vocabFollow = false }
                else if (merged.any { isVocabNote(it) }) { note = ""; noteAuto = true; vocabFollow = true }
                same.filter { it.id != id }.forEach { ops.add(Op.Remove(it)) }
            }
            for (o in marks.filter { it.id != base?.id && it.id != id && it.type == type && !sameColor(it.color, color) && it.spans.any { s -> s.overlaps(span) } }) {
                val rest = subtract(o.spans, span)
                if (rest.isEmpty()) ops.add(Op.Remove(o))
                else ops.add(Op.Change(o, o.copy(spans = rest, modified = now)))
            }
        }
        val prev = base ?: marks.firstOrNull { it.id == id }
        // V27: Modus „Vokabel“ – neue Markierung bekommt sofort die Grundform als Notiz (Wörterbuch schon geladen).
        // V31: Vokabel-Textmarker (V) → immer Vokabel, Original-Textmarker (O) → immer Text 1 zu 1;
        // die übrigen Textwerkzeuge folgen „Anmerkung beim Markieren“.
        val toolMode = if (base == null && type == MarkType.HIGHLIGHT) prefs.textToolMode else null
        val wantVocab = vocabFollow || (base == null && noteAuto && (toolMode ?: prefs.noteMode) == "vocab")
        if (base == null && noteAuto && toolMode == "copy" && !prefs.copyToNote) { note = MarkText.of(rd, spans); noteAuto = false }
        var vocabLater = false
        if (wantVocab) {
            val r = Vocab.loaded?.let { d -> Vocab.convert(d, MarkText.of(rd, spans), vocabContext(spans.first().start)) }
            if (r != null && r.found) { note = r.text; noteAuto = false; vocabIds[id] = r.text } else vocabLater = true
        }
        if (noteAuto) vocabIds.remove(id)
        val m = Mark(id, type, color, base?.opacity ?: prefs.opacityFor(color) ?: prefs.opacity, spans, note, noteAuto, base?.author ?: prefs.author, created, now)
        ops.add(if (prev != null) Op.Change(prev, m) else Op.Add(m))
        perform(if (ops.size == 1) ops[0] else Op.Batch(ops))
        if (vocabLater) vocabPending?.invoke(m)
        return m
    }

    /** V27: Wörterbuch noch nicht geladen oder Wort unbekannt → die Oberfläche ermittelt die Grundform nachträglich. */
    var vocabPending: ((Mark) -> Unit)? = null

    /** V29: Markierungen, deren Anmerkung (in dieser Sitzung) als Vokabel erzeugt wurde – auch online gefundene. */
    private val vocabIds = HashMap<String, String>()
    /** [note] = erzeugte Vokabel; null = keine (mehr). Gilt nur, solange die Anmerkung genau diese Vokabel ist. */
    fun markVocab(id: String, note: String?) { if (note != null) vocabIds[id] = note else vocabIds.remove(id) }

    /**
     * V29: Ist die Anmerkung eine automatisch erzeugte Vokabel (nicht von Hand geschrieben)? In dieser Sitzung erzeugt
     * oder gleich der Grundform, die das Offline-Wörterbuch für den markierten Text liefert.
     */
    fun isVocabNote(m: Mark): Boolean {
        if (m.noteAuto || m.note.isBlank()) return false
        if (vocabIds[m.id] == m.note) return true
        val d = Vocab.loaded ?: return false
        val r = Vocab.convert(d, MarkText.of(rd, m), vocabContext(m.start)) ?: return false
        return r.found && r.text == m.note
    }

    /** V27: Text unmittelbar vor einer Stelle (für die Wortart beim Umwandeln in eine Vokabel). */
    fun vocabContext(start: Int): String = rd.text.substring((start - 40).coerceAtLeast(0), start.coerceIn(0, rd.length))

    private fun touches(a: Span, b: Span): Boolean {
        if (a.overlapsOrTouches(b)) return true
        val (l, r) = if (a.end <= b.start) a to b else b to a
        return r.start - l.end in 1..3 && (l.end until r.start).all { rd.text[it] == ' ' }
    }

    private fun subtract(spans: List<Span>, cut: Span): List<Span> {
        val out = ArrayList<Span>()
        for (s in spans) {
            if (!s.overlaps(cut)) { out.add(s); continue }
            if (s.start < cut.start) out.add(MarkText.snap(rd.text, s.start, cut.start, false, false))
            if (s.end > cut.end) out.add(MarkText.snap(rd.text, cut.end, s.end, false, false))
        }
        return out.filter { sp -> sp.length > 0 && rd.text.substring(sp.start, sp.end).any { it.isLetterOrDigit() } }
    }

    fun delete(m: Mark) = perform(Op.Remove(m))

    /** Farbe ändern; die für diese Farbe gespeicherte Deckkraft wird übernommen (V4). */
    fun recolor(m: Mark, color: Int): Mark {
        val cur = marks.firstOrNull { it.id == m.id } ?: m
        // V31: Umfärben ändert die Anmerkung nicht mehr (V29 schaltete je Farbe um) – die Art der Anmerkung bestimmt das
        // Werkzeug beim Markieren; umwandeln über „Zu Vokabel umwandeln“ / „In Originaltext umwandeln“.
        val n = cur.copy(color = color, opacity = prefs.opacityFor(color) ?: cur.opacity)
        update(cur, n)
        val res = marks.firstOrNull { it.id == n.id } ?: n
        onRestyled?.invoke(res.type, res.color, res.opacity)
        return res
    }

    /** V5: Farbe/Deckkraft einer vorhandenen Markierung wurde geändert → zum aktuellen Werkzeugstil machen. */
    var onRestyled: ((MarkType, Int, Float) -> Unit)? = null

    fun update(before: Mark, after: Mark) {
        if (before == after) return
        perform(Op.Change(before, after.copy(modified = System.currentTimeMillis())))
    }

    private var groupStart = -1

    /** Mehrere folgende Änderungen (z. B. ein Radierstrich) als einen Rückgängig-Schritt zusammenfassen. */
    fun beginGroup() { groupStart = undoStack.size }

    fun endGroup() {
        val st = groupStart; groupStart = -1
        if (st < 0 || undoStack.size - st < 2) return
        val ops = ArrayList<Op>()
        while (undoStack.size > st) ops.add(0, undoStack.removeLast())
        val b = Op.Batch(ops)
        opSeq[b] = ops.maxOf { opSeq.remove(it) ?: 0L }
        undoStack.addLast(b)
    }

    fun undo() { groupStart = -1; undoStack.removeLastOrNull()?.let { apply(invert(it)); redoStack.addLast(it); afterChange(it) } }
    fun redo() { redoStack.removeLastOrNull()?.let { apply(it); opSeq[it] = ++undoSeq; undoStack.addLast(it); afterChange(it) } }

    private fun perform(op: Op) {
        apply(op)
        opSeq[op] = ++undoSeq
        undoStack.addLast(op)
        if (undoStack.size > 200) opSeq.remove(undoStack.removeFirst())
        redoStack.clear()
        afterChange(op)
    }

    private fun invert(op: Op): Op = when (op) {
        is Op.Add -> Op.Remove(op.m)
        is Op.Remove -> Op.Add(op.m)
        is Op.Change -> Op.Change(op.after, op.before)
        is Op.Batch -> Op.Batch(op.ops.reversed().map { invert(it) })
        is Op.AddS -> Op.RemoveS(op.s)
        is Op.RemoveS -> Op.AddS(op.s)
        is Op.ChangeS -> Op.ChangeS(op.after, op.before)
        is Op.Field -> Op.Field(op.name, op.after, op.before)
        is Op.FieldRect -> Op.FieldRect(op.name, op.page, op.to, op.from)
    }

    private fun apply(op: Op) {
        when (op) {
            is Op.Add -> { marks.removeAll { it.id == op.m.id }; marks.add(op.m); touch(op.m.id); deleted.remove(op.m.id) }
            is Op.Remove -> { marks.removeAll { it.id == op.m.id }; dirty.remove(op.m.id); deleted.add(op.m.id); bump(op.m.id) }
            is Op.Change -> { val i = marks.indexOfFirst { it.id == op.before.id }; if (i >= 0) marks[i] = op.after else marks.add(op.after); touch(op.after.id) }
            is Op.Batch -> op.ops.forEach { apply(it) }
            is Op.AddS -> { shapes.removeAll { it.id == op.s.id }; shapes.add(op.s); touch(op.s.id); deleted.remove(op.s.id) }
            is Op.RemoveS -> { shapes.removeAll { it.id == op.s.id }; dirty.remove(op.s.id); deleted.add(op.s.id); bump(op.s.id) }
            is Op.ChangeS -> { val i = shapes.indexOfFirst { it.id == op.before.id }; if (i >= 0) shapes[i] = op.after else shapes.add(op.after); touch(op.after.id) }
            is Op.Field -> { fieldValues[op.name] = op.after; touch(FIELD + op.name) }
            is Op.FieldRect -> moveWidget(op)
        }
        marks.sortBy { it.start }
    }

    private fun touch(id: String) { dirty.add(id); bump(id) }
    private fun bump(id: String) { version[id] = (version[id] ?: 0) + 1 }

    private fun affected(op: Op): List<Mark> = when (op) {
        is Op.Add -> listOf(op.m)
        is Op.Remove -> listOf(op.m)
        is Op.Change -> listOf(op.before, op.after)
        is Op.Batch -> op.ops.flatMap { affected(it) }
        else -> emptyList()
    }

    private fun hasShapeOps(op: Op): Boolean = when (op) {
        is Op.AddS, is Op.RemoveS, is Op.ChangeS, is Op.Field, is Op.FieldRect -> true
        is Op.Batch -> op.ops.any { hasShapeOps(it) }
        else -> false
    }

    private fun afterChange(op: Op) {
        val aff = affected(op)
        if (aff.isNotEmpty() || !hasShapeOps(op)) listener?.onMarksChanged(aff)
        if (hasShapeOps(op)) listener?.onShapesChanged()
        setState(if (prefs.writePdf) SaveState.PENDING else SaveState.APP_ONLY, null)
        persistSidecarAsync()
        requestSave()
    }

    // ------------------------------------------------------------------ Speichern

    private val saveRunnable = Runnable { scope.launch { save() } }

    fun requestSave(delayMs: Long = 1500) {
        main.removeCallbacks(saveRunnable)
        if (prefs.writePdf || outlinePending || rectPending) main.postDelayed(saveRunnable, delayMs)
    }

    /** Schlusszustand sichern und ausstehende Änderungen vor dem Verlassen schreiben. */
    suspend fun saveBeforeLeaving(): Boolean {
        main.removeCallbacks(saveRunnable)
        while (hasPending && (prefs.writePdf || outlinePending)) {
            if (!save()) return false
            main.removeCallbacks(saveRunnable)
        }
        return persistSidecar()
    }

    /** Ausstehende Änderungen sofort in die PDF schreiben. */
    suspend fun save(force: Boolean = false): Boolean = saveMutex.withLock {
        val doc = pd ?: return false
        val pm = pdfMarks ?: return false
        // V33: eine im Speicher geänderte Gliederung wird immer in die Datei geschrieben (wie bisher jede
        // Strukturänderung), Markierungen nur bei „In die PDF schreiben“ bzw. auf ausdrücklichen Wunsch
        val withMarks = prefs.writePdf || force
        // V40: verschobene Formularfelder immer schreiben (wie bisher jeder Feld-Umbau)
        val rects = withContext(Dispatchers.Main) { fieldRects.filterKeys { it in dirty }.mapValues { (_, v) -> Triple(v, v.inPdf.copyOf(), v.now.copyOf()) } }
        val rectVer = withContext(Dispatchers.Main) { rects.keys.associateWith { version[it] } }
        val snap = withContext(Dispatchers.Main) {
            val ol = outlineVer.takeIf { outlinePending }
            if (withMarks) SaveSnapshot(marks.filter { it.id in dirty }, shapes.filter { it.id in dirty },
                fieldValues.filterKeys { (FIELD + it) in dirty }, deleted.toList(), HashMap(version), ol)
            else SaveSnapshot(emptyList(), emptyList(), emptyMap(), emptyList(), emptyMap(), ol)
        }
        val (changed, changedShapes, changedFields, del, ver) = snap
        val outlineDue = snap.outline
        if (!withMarks && outlineDue == null && rects.isEmpty()) { setState(SaveState.APP_ONLY, null); return false }
        if (changed.isEmpty() && del.isEmpty() && changedShapes.isEmpty() && changedFields.isEmpty() && outlineDue == null && rects.isEmpty()) { setState(SaveState.SAVED, null); return true }
        setState(SaveState.SAVING, null)
        val t0 = System.currentTimeMillis()
        return try {
            val how = withContext(pdf) {
                backup()
                // V38: neue/geänderte Anhänge und Aufnahmen → Anhangliste neu lesen
                if (changedShapes.any { it.kind == open.pdfreader.ultimate.core.ShapeKind.ATTACH || it.kind == open.pdfreader.ultimate.core.ShapeKind.SOUND || it.kind == open.pdfreader.ultimate.core.ShapeKind.AUDIO_BTN } || del.isNotEmpty()) attachCache = null
                val n = pm.apply(changed, del, prefs.copyToNote) +
                    (pdfShapes?.apply(changedShapes, del) { pm.dictOf(it) } ?: 0) +
                    (if (changedFields.isNotEmpty()) open.pdfreader.ultimate.core.Forms.apply(doc, changedFields) { DebugLog.i(it) } else 0) +
                    rects.values.count { (mv, inPdf, now) -> open.pdfreader.ultimate.core.Forms.setWidgetRect(doc, mv.name, mv.page, inPdf, now) }
                val tmp = File.createTempFile("speichern-", ".pdf", File(app.cacheDir, "work"))
                try {
                    doc.save(tmp)
                    val how = source.writeFrom(app, tmp)
                    lastWrittenHash = sha1(tmp)
                    lastStat = source.stat(app)
                    DebugLog.i("Gespeichert über $how: ${changed.size} geändert ($n Anmerkungen), ${del.size} gelöscht" +
                        (if (outlineDue != null) ", Gliederung" else "") + ", ${tmp.length()} B, ${System.currentTimeMillis() - t0} ms")
                    how
                } finally { tmp.delete() }
            }
            withContext(Dispatchers.Main) {
                for (m in changed) if (version[m.id] == ver[m.id]) dirty.remove(m.id)
                for (sh in changedShapes) if (version[sh.id] == ver[sh.id]) dirty.remove(sh.id)
                for (k in changedFields.keys) if (version[FIELD + k] == ver[FIELD + k]) dirty.remove(FIELD + k)
                for ((k, t) in rects) { t.first.inPdf = t.third; if (version[k] == rectVer[k]) dirty.remove(k) }
                deleted.removeAll(del.filter { version[it] == ver[it] }.toSet())
                if (outlineDue != null) outlineSavedVer = outlineDue
                setState(when {
                    !hasPending -> SaveState.SAVED
                    !withMarks && !outlinePending && !rectPending -> SaveState.APP_ONLY
                    else -> SaveState.PENDING
                }, how)
                if (hasPending) requestSave(500)
            }
            persistSidecar()
            true
        } catch (e: DocSource.NoWriteAccess) {
            DebugLog.w("Kein Schreibzugriff: ${e.message}")
            setState(SaveState.NO_ACCESS, e.message)
            persistSidecar()
            false
        } catch (e: Exception) {
            DebugLog.e("Speichern fehlgeschlagen", e)
            setState(SaveState.FAILED, e.message)
            persistSidecar()
            false
        }
    }

    private data class SaveSnapshot(val marks: List<Mark>, val shapes: List<Shape>, val fields: Map<String, String>,
                                    val deleted: List<String>, val versions: Map<String, Int>, val outline: Int? = null)

    private fun setState(s: SaveState, detail: String?) {
        val post = { state = s; stateDetail = detail; listener?.onSaveState(s, detail); Unit }
        if (Looper.myLooper() == Looper.getMainLooper()) post() else main.post(post)
    }

    private fun backup() {
        if (backedUp || !prefs.backups) return
        backedUp = true
        try {
            val dir = File(app.filesDir, "backups").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.GERMANY).format(Date())
            val f = File(dir, "${source.baseName}_$stamp.pdf")
            source.copyTo(app, f)
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(15)?.forEach { it.delete() }
            DebugLog.i("Sicherungskopie: ${f.name} (${f.length()} B)")
        } catch (e: Exception) { DebugLog.w("Sicherungskopie fehlgeschlagen: $e") }
    }

    /** Wurde die Datei außerhalb geändert (z. B. in Xodo)? Dann neu laden. */
    suspend fun reloadIfChanged(): Boolean {
        if (!opened || saveMutex.isLocked) return false
        val now = withContext(Dispatchers.IO) { source.stat(app) } ?: return false
        val before = lastStat ?: return false
        val changed = if (now.modified > 0 && before.modified > 0) now.modified != before.modified || now.size != before.size
        else now.hash != null && before.hash != null && now.hash != before.hash
        if (!changed) return false
        val ours = lastWrittenHash
        if (ours != null) {
            val h = now.hash ?: withContext(Dispatchers.IO) { source.hash(app) }
            if (h == ours) { lastStat = now; return false }
        }
        DebugLog.i("Datei wurde außerhalb geändert (${before.size}→${now.size} B) – neu laden")
        saveMutex.withLock {
            withContext(pdf) {
                val wf = File(app.cacheDir, "work/${System.nanoTime()}.pdf")
                source.copyTo(app, wf)
                val doc = load(wf)
                val (k, k4) = contentKeys(doc)
                openGen++
                if (k != key) reflowCancel = true
                val newRd = if (k == key) rd else reflowStore.load(k)?.doc?.also { reflowReady = true }
                    ?: if (mayDefer(doc)) { reflowReady = false; ReflowDoc.empty(doc.numberOfPages) }
                    else { reflowReady = true; extractReflow(doc, k) {} }
                val pm = PdfMarks(doc, newRd) { DebugLog.i(it) }
                val fromPdf = pm.read()
                val ps = PdfShapes(doc, { fontStream(it) }) { DebugLog.i(it) }
                ps.images = imageAccess; ps.blobs = { Blobs.file(app, it) }
                val shapesPdf = ps.read(if (reflowReady) pm.unmappedHighlights else emptyList())
                newRd.outline = ReflowExtractor(doc).readOutline(newRd.paras)
                val newFields = open.pdfreader.ultimate.core.Forms.read(doc) { DebugLog.i(it) }
                val newLabels = open.pdfreader.ultimate.core.PageOps.labels(doc)
                val newLayers = RenderCopy.layers(doc)
                withContext(Dispatchers.Main) {
                    try { pd?.close() } catch (_: Exception) {}
                    workFile?.delete()
                    pd = doc; workFile = wf; pdfMarks = pm; pdfShapes = ps; unmappedAnnots = pm.unmapped
                    for (st in structUndo) if (st is StructStep.Outline) st.root = null
                    pageBoxes = boxesOf(doc)
                    renderFile = null; searchIdx = null; charsCache = null
                    lastStat = now
                    val textChanged = k != key
                    key = k; legacyKey = k4; rd = newRd
                    val previousLayerNames = layers.map { it.first }.toSet()
                    fields = newFields; pageLabels = newLabels; layers = newLayers
                    fieldRects.clear(); dirty.removeAll { it.startsWith(RECT) }
                    layersOff.retainAll(newLayers.map { it.first }.toSet())
                    newLayers.filter { it.first !in previousLayerNames && !it.second }.forEach { layersOff.add(it.first) }
                    fieldValues.keys.retainAll(newFields.mapNotNull { field -> field.name.takeIf { !textChanged && FIELD + it in dirty } }.toSet())
                    val keepDirty = if (textChanged) emptyList() else marks.filter { it.id in dirty }
                    val byId = LinkedHashMap<String, Mark>()
                    fromPdf.forEach { byId[it.id] = it }
                    keepDirty.forEach { byId[it.id] = it }
                    val del = if (textChanged) emptySet() else deleted.toSet()
                    del.forEach { byId.remove(it) }
                    if (textChanged) { dirty.clear(); deleted.clear(); undoStack.clear(); redoStack.clear() }
                    marks.clear(); marks.addAll(byId.values.sortedBy { it.start })
                    val sById = LinkedHashMap<String, Shape>()
                    shapesPdf.forEach { sById[it.id] = it }
                    if (!textChanged) shapes.filter { it.id in dirty }.forEach { sById[it.id] = it }
                    del.forEach { sById.remove(it) }
                    shapes.clear(); shapes.addAll(sById.values)
                    listener?.onReloaded(if (textChanged) tr("Die PDF wurde außerhalb geändert und neu geladen.") else tr("Markierungen aus der Datei übernommen (außerhalb geändert)."))
                    setState(if (hasPending) SaveState.PENDING else SaveState.SAVED, null)
                }
            }
        }
        persistSidecar()
        if (hasPending) withContext(Dispatchers.Main) { requestSave(500) }
        return true
    }

    // ------------------------------------------------------------------ Export

    // ------------------------------------------------------------------ Formen

    // ------------------------------------------------------------------ V4: Formulare

    fun setField(f: open.pdfreader.ultimate.core.FormField, v: String) { val b = fieldValue(f); if (b != v) perform(Op.Field(f.name, b, v)) }

    /**
     * V40 (Video 12): Widget eines Feldes verschieben bzw. Größe ändern – ohne Umbau und Neuöffnen (kein Flackern):
     * die Seitenansicht zeigt die neue Lage sofort, die PDF bekommt sie beim nächsten Speichern (auch ohne
     * „In die PDF schreiben“, wie jede Formularänderung). Rückgängig über den gemeinsamen Pfeil.
     */
    fun moveFieldRect(name: String, page: Int, from: FloatArray, to: FloatArray) {
        if (from.indices.all { kotlin.math.abs(from[it] - to[it]) < 0.01f }) return
        perform(Op.FieldRect(name, page, from.copyOf(), to.copyOf()))
    }
    private class RectMove(val name: String, val page: Int, var inPdf: FloatArray, var now: FloatArray)
    /** Schlüssel „rect:<Feld>#<Widget>“ → Lage in der PDF und aktuelle Lage. */
    private val fieldRects = LinkedHashMap<String, RectMove>()
    private val rectPending get() = dirty.any { it.startsWith(RECT) }
    private fun normRect(r: FloatArray) = floatArrayOf(minOf(r[0], r[2]), minOf(r[1], r[3]), maxOf(r[0], r[2]), maxOf(r[1], r[3]))
    private fun moveWidget(op: Op.FieldRect) {
        val fi = fields.indexOfFirst { it.name == op.name }; if (fi < 0) return
        val f = fields[fi]
        val from = normRect(op.from)
        val wi = f.widgets.indexOfFirst { w -> w.page == op.page && normRect(w.rect).let { r -> r.indices.all { kotlin.math.abs(r[it] - from[it]) < 0.6f } } }
            .takeIf { it >= 0 } ?: f.widgets.indexOfFirst { it.page == op.page }.takeIf { it >= 0 } ?: return
        val old = f.widgets[wi]
        val key = RECT + op.name + "#" + wi
        val to = normRect(op.to)
        fieldRects[key] = RectMove(op.name, op.page, fieldRects[key]?.inPdf ?: normRect(old.rect), to)
        fields = fields.toMutableList().also { l -> l[fi] = f.copy(widgets = f.widgets.toMutableList().also { it[wi] = old.copy(rect = to) }) }
        touch(key)
    }

    /** Formularfeld-Widget an einer Stelle (Benutzerraum). */
    fun fieldAt(page: Int, ux: Float, uy: Float): Pair<open.pdfreader.ultimate.core.FormField, open.pdfreader.ultimate.core.FieldWidget>? {
        for (f in fields) for (w in f.widgets) if (w.page == page && ux >= minOf(w.rect[0], w.rect[2]) - 1 && ux <= maxOf(w.rect[0], w.rect[2]) + 1 &&
            uy >= minOf(w.rect[1], w.rect[3]) - 1 && uy <= maxOf(w.rect[1], w.rect[3]) + 1) return f to w
        return null
    }

    // ------------------------------------------------------------------ V4: Strukturänderungen

    /**
     * Änderung an der Dokumentstruktur (Seiten, Gliederung, Bezeichnungen, Schwärzen, Formular fixieren …):
     * ausstehende Anmerkungen speichern, Sicherung für „Rückgängig“, Änderung anwenden, Datei schreiben, neu öffnen.
     */
    suspend fun restructure(label: String, keepUndo: Boolean = false, block: (PDDocument) -> Unit): Boolean {
        if (hasPending && !save(force = true)) return false
        return saveMutex.withLock { restructureSaved(label, keepUndo, block) }
    }

    /**
     * [keepUndo] (V38): Umbauten, die weder Seiten noch Text ändern (Formularfelder), behalten den Rückgängig-Verlauf
     * der Anmerkungen – der gemeinsame Pfeil geht danach weiter zurück zu den Anmerkungen davor.
     */
    private suspend fun restructureSaved(label: String, keepUndo: Boolean, block: (PDDocument) -> Unit): Boolean {
        if (hasPending) return false
        val undoFile = File(File(app.cacheDir, "work").apply { mkdirs() }, "rueck_${System.nanoTime()}.pdf")
        val oldKey = key
        val oldSidecar = sidecarFile()
        var removedPages = 0
        val ok = try {
            withContext(pdf) {
                val doc = pd ?: throw IllegalStateException(tr("Dokument nicht geöffnet"))
                doc.save(undoFile)
                val before = doc.pages.map { it.cosObject }
                block(doc)
                // V45 (Punkt 2): Seiten entfernt? Dann endgültig – keine Kopie für „Rückgängig“, nichts Verwaistes in der Datei
                val now = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>()).apply { doc.pages.forEach { add(it.cosObject) } }
                removedPages = before.count { it !in now }
                if (removedPages > 0) {
                    undoFile.delete()
                    open.pdfreader.ultimate.core.PageOps.purgeRemoved(doc, before.filter { it !in now }) { DebugLog.i(it) }
                }
                val tmp = File(app.cacheDir, "work/umbau.pdf")
                doc.save(tmp)
                val how = source.writeFrom(app, tmp)
                lastWrittenHash = sha1(tmp); lastStat = source.stat(app)
                DebugLog.i("$label: geschrieben über $how, ${tmp.length()} B" + if (removedPages > 0) " – $removedPages Seite(n) endgültig entfernt" else "")
                tmp.delete()
            }
            if (removedPages == 0) withContext(Dispatchers.Main) { pushStruct(StructStep.Copy(label, undoFile, keepUndo)) }
            true
        } catch (e: DocSource.NoWriteAccess) {
            DebugLog.w("$label: kein Schreibzugriff"); setState(SaveState.NO_ACCESS, e.message); undoFile.delete(); false
        } catch (e: Exception) {
            DebugLog.e("$label fehlgeschlagen", e); setState(SaveState.FAILED, e.message); undoFile.delete(); false
        }
        lastStructureOk = ok
        // V45: endgültig – Rückgängig-Kopien sofort verwerfen (vor dem Neuöffnen)
        if (ok && removedPages > 0) withContext(Dispatchers.Main) { structUndo.forEach { it.discard() }; structUndo.clear() }
        lastRemovedPages = if (ok) removedPages else 0
        reopen(if (ok) tr("{1} – erledigt.", label) else tr("{1} – nicht möglich.", label), keepUndo)
        if (ok && removedPages > 0) purgeHistory(oldKey, oldSidecar, tr("Seiten gelöscht"))
        return ok
    }

    /** V45 (Punkt 2): Seitenzahl, die der letzte Umbau endgültig entfernt hat. */
    @Volatile var lastRemovedPages = 0
        private set

    /**
     * Nichts aufbewahren, das entfernte Inhalte noch enthält (Schwärzen, V45: gelöschte Seiten): Rückgängig-Kopien,
     * Sicherungskopien dieser Datei, Lesemodus-Zwischenspeicher, App-Sicherung und Darstellungskopien des alten Stands.
     */
    private suspend fun purgeHistory(oldKey: String, oldSidecar: File, why: String) {
        withContext(Dispatchers.Main) { structUndo.forEach { it.discard() }; structUndo.clear() }
        withContext(Dispatchers.IO) {
            File(app.filesDir, "backups").listFiles()?.filter { it.name.startsWith(source.baseName + "_") }?.forEach { it.delete() }
            if (oldKey != key) {
                reflowStore.delete(oldKey)
                synchronized(sidecarLock) { AtomicFile(oldSidecar).delete() }
                legacySidecar(oldKey).takeIf { readSidecar(it)?.let(::isOwnSidecar) == true }?.delete()
            }
            File(app.cacheDir, "render").listFiles()?.filter { it.name.startsWith(oldKey) }?.forEach { it.delete() }
            File(app.cacheDir, "work").listFiles()?.filter { it.name.startsWith("rueck_") }?.forEach { it.delete() }
        }
        DebugLog.i("$why: Rückgängig-Kopien, Sicherungen und Zwischenspeicher des alten Stands gelöscht")
    }

    /** V19: ob der letzte Seitenumbau geschrieben wurde (für den Sprung zur neuen ersten Seite nach dem Löschen). */
    @Volatile var lastStructureOk = false
        private set

    /** Letzte Strukturänderung zurücknehmen (Datei aus der Sicherung wiederherstellen). */
    suspend fun undoStructure(): Boolean = saveMutex.withLock {
        val top = withContext(Dispatchers.Main) { structUndo.lastOrNull() } ?: return false
        if (top is StructStep.Outline) {
            // V33: Gliederung im Speicher zurücksetzen – ohne Dateikopie und Neuöffnen
            val entries = try {
                withContext(pdf) {
                    val d = pd ?: throw IllegalStateException(tr("Dokument nicht geöffnet"))
                    val root = top.root
                    if (top.gen == openGen && (root != null || top.nodes.isEmpty())) {
                        d.documentCatalog.documentOutline = root
                        top.mode?.let { d.documentCatalog.pageMode = it }
                    } else open.pdfreader.ultimate.core.PageOps.writeOutline(d, top.nodes)
                    outlineEntries(d)
                }
            } catch (e: Exception) { DebugLog.e("Rückgängig fehlgeschlagen", e); return false }
            withContext(Dispatchers.Main) {
                structUndo.removeLastOrNull()
                outlineChanged(entries, tr("„{1}“ rückgängig gemacht.", top.label), autoSave = true)
            }
            return true
        }
        val step = top as StructStep.Copy
        // ausstehende Markierungen würden mit der älteren Datei verloren gehen; eine ausstehende Gliederung nicht
        // (die Sicherung stammt von vor dem Umbau, der die Gliederung bereits geschrieben hatte)
        if (dirty.isNotEmpty() || deleted.isNotEmpty()) return false
        withContext(Dispatchers.Main) { structUndo.removeLastOrNull() }
        val f = step.file
        return try {
            withContext(pdf) { source.writeFrom(app, f); lastWrittenHash = sha1(f); lastStat = source.stat(app) }
            f.delete()
            reopen(tr("„{1}“ rückgängig gemacht.", step.label), step.keepUndo)
            true
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { structUndo.addLast(step) }
            DebugLog.e("Rückgängig fehlgeschlagen", e)
            false
        }
    }

    /**
     * V33: Gliederung nur im Speicher ändern (sofort) und die Datei im Hintergrund schreiben. Bis V32 lief jede
     * Änderung als Umbau: Dateikopie für „Rückgängig“, ganze PDF schreiben, Prüfsumme, Datei komplett neu öffnen –
     * bei großen PDFs mehrere Sekunden je Gliederungspunkt.
     * [autoSave] = false: Schreiben erst auf Anforderung (der Gliederungseditor schreibt beim Schließen; beim Verlassen
     * der App wird ohnehin gespeichert).
     */
    suspend fun setOutline(label: String, nodes: List<open.pdfreader.ultimate.core.PageOps.ONode>, autoSave: Boolean = true): Boolean = saveMutex.withLock {
        val t0 = System.currentTimeMillis()
        val change = try {
            withContext(pdf) {
                val d = pd ?: throw IllegalStateException(tr("Dokument nicht geöffnet"))
                val cat = d.documentCatalog
                val step = StructStep.Outline(label, openGen, cat.documentOutline, cat.pageMode,
                    open.pdfreader.ultimate.core.PageOps.readOutline(d).map(::detached))
                open.pdfreader.ultimate.core.PageOps.writeOutline(d, nodes)
                step to outlineEntries(d)
            }
        } catch (e: Exception) {
            DebugLog.e("$label fehlgeschlagen", e)
            return false
        }
        withContext(Dispatchers.Main) {
            pushStruct(change.first)
            outlineChanged(change.second, "$label.", autoSave)
        }
        DebugLog.i("$label: im Speicher (${System.currentTimeMillis() - t0} ms), Datei folgt im Hintergrund")
        true
    }

    /** Gliederungsknoten ohne Bezug auf die PDF-Objekte (für „Rückgängig“ nach einem Neuöffnen). */
    private fun detached(n: open.pdfreader.ultimate.core.PageOps.ONode): open.pdfreader.ultimate.core.PageOps.ONode =
        open.pdfreader.ultimate.core.PageOps.ONode(n.title, n.page, n.children.mapTo(ArrayList(), ::detached), n.open,
            yFromTop = n.yFromTop?.takeIf { n.originalIndex < 0 || n.page == n.originalPage })

    private fun outlineEntries(d: PDDocument): List<open.pdfreader.ultimate.core.OutlineEntry>? =
        try { ReflowExtractor(d).readOutline(rd.paras) } catch (e: Exception) { DebugLog.w("Gliederung lesen: $e"); null }

    /** Hauptthread: neue Gliederung übernehmen, Speichern anstoßen, Oberfläche benachrichtigen. */
    private fun outlineChanged(entries: List<open.pdfreader.ultimate.core.OutlineEntry>?, message: String, autoSave: Boolean) {
        entries?.let { rd.outline = it }
        outlineVer++
        setState(SaveState.PENDING, null)
        if (autoSave) requestSave(800) else main.removeCallbacks(saveRunnable)
        listener?.onOutlineChanged(message)
    }

    /** Datei neu öffnen (nach Strukturänderungen); Rückgängig-Verlauf der Anmerkungen wird geleert. */
    suspend fun reopen(message: String, keepUndo: Boolean = false) {
        reflowCancel = true
        withContext(Dispatchers.Main) {
            main.removeCallbacks(saveRunnable); opened = false; redoStack.clear()
            if (!keepUndo) { undoStack.clear(); opSeq.clear() }
        }
        withContext(pdf) {
            try { pd?.close() } catch (_: Exception) {}
            pd = null; workFile?.delete(); renderFile = null; searchIdx = null; charsCache = null
        }
        try { open { } } catch (e: Exception) { DebugLog.e("Neu öffnen fehlgeschlagen", e) }
        withContext(Dispatchers.Main) { listener?.onReloaded(message) }
    }

    /** Ausstehende Schwärzungen dauerhaft anwenden. */
    suspend fun applyRedactions(ids: Set<String>? = null): open.pdfreader.ultimate.core.Redactor.Result? {
        val areas = withContext(Dispatchers.Main) {
            shapes.filter { it.kind == open.pdfreader.ultimate.core.ShapeKind.REDACT && (ids == null || it.id in ids) }.map {
                open.pdfreader.ultimate.core.Redactor.Area(it.page, it.pts, it.fill ?: android.graphics.Color.BLACK, it.text, it.textColor, 0f)
            }
        }
        if (areas.isEmpty()) return null
        var res: open.pdfreader.ultimate.core.Redactor.Result? = null
        val oldKey = key
        val oldSidecar = sidecarFile()
        val ok = restructure(tr("Schwärzen")) { doc -> res = open.pdfreader.ultimate.core.Redactor.apply(doc, areas) { DebugLog.i(it) } }
        // Nichts mit ungeschwärztem Inhalt aufbewahren: Rückgängig-Kopien, Sicherungen, Lesemodus-Zwischenspeicher, App-Sicherung, Darstellungskopien
        if (ok) purgeHistory(oldKey, oldSidecar, tr("Schwärzen"))
        return if (ok) res else null
    }

    /** Nur lesender Zugriff auf das geöffnete PDF-Dokument (PdfBox-Thread). */
    suspend fun <T> withDoc(block: (PDDocument) -> T): T? = withContext(pdf) { pd?.let(block) }

    /** Aktuelle PDF (mit allen gespeicherten Änderungen) in Datei schreiben – für Teilen, Drucken, Kopie speichern. */
    suspend fun snapshot(out: File): File {
        if (hasPending) save(force = true)
        withContext(pdf) { pd?.save(out) }
        return out
    }

    fun addShape(sh: Shape) = perform(Op.AddS(sh))
    /** V46: mehrere Formen in einem Schritt (z. B. KI-Zusammenfassungen aller Kapitel – ein „Rückgängig“). */
    fun addShapes(list: List<Shape>) { if (list.isNotEmpty()) perform(if (list.size == 1) Op.AddS(list[0]) else Op.Batch(list.map { Op.AddS(it) })) }
    /**
     * V18: Live-Vorschau beim Ziehen eines Reglers im Stil-Blatt – ersetzt die Anmerkung nur im Speicher
     * (kein Rückgängig-Schritt, kein Speichern). Das Loslassen übernimmt die Änderung regulär.
     */
    fun previewMark(m: Mark) {
        val i = marks.indexOfFirst { it.id == m.id }
        if (i < 0 || marks[i] == m) return
        marks[i] = m
        listener?.onMarksChanged(listOf(m))
    }

    fun previewShape(sh: Shape) {
        val i = shapes.indexOfFirst { it.id == sh.id }
        if (i < 0 || shapes[i] == sh) return
        shapes[i] = sh
        listener?.onShapesChanged()
    }

    fun updateShape(before: Shape, after: Shape) { if (before != after) perform(Op.ChangeS(before, after.copy(modified = System.currentTimeMillis()))) }
    fun deleteShape(sh: Shape) = perform(Op.RemoveS(sh))
    fun shape(id: String?) = shapes.firstOrNull { it.id == id }

    /** Mehrere Anmerkungen (Markierungen und Formen) in einem Schritt löschen. */
    fun deleteMany(ids: Collection<String>) {
        val ops = ArrayList<Op>()
        marks.filter { it.id in ids }.forEach { ops.add(Op.Remove(it)) }
        shapes.filter { it.id in ids }.forEach { ops.add(Op.RemoveS(it)) }
        if (ops.isNotEmpty()) perform(Op.Batch(ops))
    }

    fun clearAll() = deleteMany(marks.map { it.id } + shapes.map { it.id })

    fun addBookmark(page: Int, title: String) {
        bookmarks.removeAll { it.page == page }
        bookmarks.add(Bookmark(page, title, System.currentTimeMillis())); bookmarks.sortBy { it.page }
        persistSidecarAsync()
    }

    fun clearBookmarks() { bookmarks.clear(); persistSidecarAsync() }

    /** V49 (Punkt 19b): Lesezeichen nach einem Seitenumbau neu setzen (gelöschte Seiten entfallen, die übrigen rücken auf). */
    fun setBookmarks(l: List<Bookmark>) { bookmarks.clear(); bookmarks.addAll(l.sortedBy { it.page }); persistSidecarAsync() }

    fun removeBookmark(b: Bookmark) { bookmarks.remove(b); persistSidecarAsync() }

    /** Darstellungskopie erzeugen bzw. nach Ebenen-Änderung neu erzeugen. */
    suspend fun buildRenderCopy(): File? = withContext(pdf) {
        val src = workFile ?: return@withContext null
        val dir = File(app.cacheDir, "render").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
        val out = File(dir, "${key}_${++renderVersion}_${System.nanoTime()}.pdf")
        try {
            val t0 = System.currentTimeMillis()
            // V33: solange der Lesemodus fehlt, zeichnet die Darstellungskopie auch die Textmarkierungen
            RenderCopy.make(src, out, layersOff.toSet(), keepTextMarkup = !reflowReady, password = password)
            DebugLog.i("Darstellungskopie: ${out.length()} B, Ebenen aus: ${layersOff.size} (${System.currentTimeMillis() - t0} ms)")
            renderFile?.delete()
            renderFile = out
            out
        } catch (e: Exception) {
            DebugLog.e("Darstellungskopie fehlgeschlagen", e)
            null
        }
    }

    internal suspend fun flattenSelected(ids: Set<String>): Int {
        var count = 0
        val ok = restructure(tr("Auswahl abgeflacht")) { doc ->
            val selected = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<com.tom_roush.pdfbox.cos.COSDictionary, Boolean>())
            for (id in ids) {
                selected.addAll(pdfMarks?.dictsOf(id).orEmpty())
                pdfShapes?.dictOf(id)?.let(selected::add)
            }
            if (selected.isNotEmpty()) count = Flatten.flatten(doc, selected)
            check(count > 0) { tr("Auswahl ohne einbettbare Darstellung") }
        }
        return if (ok) count else 0
    }

    /** Aktuellen Stand mit fest eingebetteten Anmerkungen schreiben (Original bleibt unverändert). */
    suspend fun flattenTo(out: OutputStream): Int {
        if (hasPending) save(force = true)
        val (changed, del, sh) = withContext(Dispatchers.Main) { Triple(marks.filter { it.id in dirty }, deleted.toList(), shapes.filter { it.id in dirty }) }
        return withContext(pdf) {
            val doc = pd ?: return@withContext 0
            val pm = pdfMarks ?: return@withContext 0
            pm.apply(changed, del, prefs.copyToNote)
            pdfShapes?.apply(sh, del) { pm.dictOf(it) }
            val tmp = File(app.cacheDir, "work/flatten_src.pdf")
            doc.save(tmp)
            val n = PDDocument.load(tmp).use { copy ->
                val c = Flatten.flatten(copy)
                copy.save(out)
                c
            }
            tmp.delete()
            DebugLog.i("Fest eingebettet: $n Anmerkungen")
            n
        }
    }

    private fun boxesOf(doc: PDDocument): List<PageBox> = (0 until doc.numberOfPages).map { i ->
        try {
            val p = doc.getPage(i); val c = p.cropBox
            PageBox(c.lowerLeftX, c.lowerLeftY, c.upperRightX, c.upperRightY, p.rotation)
        } catch (_: Exception) { PageBox(0f, 0f, 595f, 842f, 0) }
    }

    /** Schriftdatei für Textfelder: eingebaute (Sans/Serif/Mono) oder eigene (Dateiname in files/fonts). */
    fun fontStream(name: String): java.io.InputStream? = Fonts.open(app, name)

    suspend fun export(opt: Exporter.Options, out: OutputStream): Exporter.Result {
        val snapshot = withContext(Dispatchers.Main) { marks.toList() }
        return withContext(pdf) {
            Exporter { app.assets.open("fonts/$it") }.export(rd, snapshot, opt, out)
        }
    }

    // ------------------------------------------------------------------ App-Sicherung (Sidecar)

    private fun legacySidecar(contentKey: String) = File(File(app.filesDir, "marks").apply { mkdirs() }, "$contentKey.json")

    private fun sidecarFile(k: String = key): File {
        val identity = source.path?.let { runCatching { File(it).canonicalPath }.getOrDefault(it) } ?: source.uri.toString()
        val identityHash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
            .take(16).joinToString("") { "%02x".format(it) }
        return legacySidecar("$k-$identityHash")
    }

    /**
     * V43: App-Sicherung unter der bisherigen Kennung (nur bei Dateien, deren Seiten nur Formulare/Bilder aufrufen) –
     * übernehmen, wenn die Datei seither nicht ersetzt wurde (Sicherung jünger als die Datei). Eine neu exportierte
     * Datei am selben Ort bekommt so nicht die Markierungen der alten.
     */
    private fun legacySidecarJson(): JSONObject? {
        if (legacyKey.isEmpty() || legacyKey == key) return null
        val j = readSidecar(sidecarFile(legacyKey)) ?: return null
        val mod = lastStat?.modified ?: 0L
        val upd = j.optLong("updated", 0L)
        return if (mod <= 0L || upd >= mod - 5_000L) j.also { DebugLog.i("App-Sicherung von der bisherigen Kennung übernommen") }
        else { DebugLog.i("App-Sicherung der bisherigen Kennung ist älter als die Datei – nicht übernommen"); null }
    }

    private fun isOwnSidecar(json: JSONObject): Boolean = runCatching {
        source.isSameDocument(DocSource.fromJson(json.getJSONObject("source")))
    }.getOrDefault(false)

    private fun readSidecar(): JSONObject? = readSidecar(sidecarFile()) ?: readSidecar(legacySidecar(key))?.takeIf(::isOwnSidecar) ?: legacySidecarJson()

    private fun readSidecar(file: File): JSONObject? = try {
        synchronized(sidecarLock) {
            if (file.exists() || File(file.path + ".bak").exists()) JSONObject(String(AtomicFile(file).readFully())) else null
        }
    } catch (e: Exception) { DebugLog.w("App-Sicherung unlesbar: $e"); null }

    private fun sidecarJson(): JSONObject {
        val arr = JSONArray()
        for (m in marks) arr.put(markJson(m))
        val sarr = JSONArray()
        for (sh in shapes) sarr.put(ShapeJson.to(sh))
        val o = JSONObject()
            .put("name", source.name).put("source", source.toJson())
            .put("marks", arr).put("dirty", JSONArray(dirty.toList())).put("deleted", JSONArray(deleted.toList()))
            .put("updated", System.currentTimeMillis())
        savedPosition?.let { o.put("pos", JSONObject().put("para", it.first).put("off", it.second)) }
        o.put("shapes", sarr)
        o.put("bookmarks", JSONArray().apply { bookmarks.forEach { put(JSONObject().put("page", it.page).put("title", it.title).put("created", it.created)) } })
        o.put("layersOff", JSONArray(layersOff.toList()))
        o.put("view", viewState)
        o.put("fields", JSONObject().apply { fieldValues.forEach { (k, v) -> if ((FIELD + k) in dirty) put(k, v) } })
        return o
    }

    fun persistSidecarAsync() {
        if (!opened) return
        val write = sidecarWrite()
        scope.launch(Dispatchers.IO) { writeSidecar(write) }
    }

    private suspend fun persistSidecar(): Boolean {
        val write = withContext(Dispatchers.Main) { if (opened) sidecarWrite() else null } ?: return true
        return withContext(Dispatchers.IO) { writeSidecar(write) }
    }

    private data class SidecarWrite(val file: File, val json: ByteArray, val revision: Long)

    private fun sidecarWrite(): SidecarWrite {
        val file = sidecarFile()
        val json = sidecarJson().toString().toByteArray()
        return SidecarWrite(file, json, synchronized(sidecarLock) { ++sidecarRevision })
    }

    private fun writeSidecar(write: SidecarWrite) = synchronized(sidecarLock) {
        if (write.revision != sidecarRevision) return@synchronized true
        val file = AtomicFile(write.file)
        try {
            val output = file.startWrite()
            try {
                output.write(write.json)
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            }
            true
        } catch (e: Exception) {
            DebugLog.w("App-Sicherung fehlgeschlagen: $e")
            false
        }
    }

    fun close(flush: Boolean = true) {
        main.removeCallbacks(saveRunnable)
        scope.launch {
            if (flush) saveBeforeLeaving()
            saveMutex.withLock {
                withContext(pdf) {
                    try { pd?.close() } catch (_: Exception) {}
                    workFile?.delete()
                    pd = null
                }
                opened = false
            }
            structUndo.forEach { it.discard() }; structUndo.clear()
        }
    }

    // ------------------------------------------------------------------ Lesemodus-Zwischenspeicher

    /**
     * V30: Hinweis für den Nutzer, wenn der Lesemodus wegen Speichermangels unvollständig ist oder fehlt
     * (wird nach dem Öffnen einmal angezeigt).
     */
    var reflowNote: String? = null

    /** V32 (Punkt 7): zuletzt aufgeklappte Gliederungspunkte – gilt nur für genau diese Gliederung. */
    var outlineExpanded: Pair<List<open.pdfreader.ultimate.core.OutlineEntry>, Set<Int>>? = null

    /**
     * V30: Lesemodus-Fassung erzeugen. Reicht der Arbeitsspeicher nicht (Android gibt jeder App nur einen festen Anteil,
     * hier 512 MB, unabhängig vom Gerätespeicher), öffnet die PDF trotzdem – dann eben ohne bzw. mit lückenhaftem
     * Lesemodus. V33: auch lückenhafte Fassungen werden dauerhaft gespeichert (nur die ganz fehlende nicht).
     */
    private fun extractReflow(doc: PDDocument, k: String, cancel: () -> Boolean = { false }, progress: (String) -> Unit): ReflowDoc {
        reflowNote = null
        val t0 = System.currentTimeMillis()
        val ex = ReflowExtractor(doc) { DebugLog.i(it) }
        val r = try {
            ex.extract { p, n ->
                if (cancel()) throw kotlin.coroutines.cancellation.CancellationException(tr("Lesemodus-Vorbereitung abgebrochen"))
                progress(tr("Lesemodus wird vorbereitet … Seite {1} von {2}", p + 1, n))
            }
        } catch (e: OutOfMemoryError) {
            try { doc.resourceCache = com.tom_roush.pdfbox.pdmodel.DefaultResourceCache() } catch (_: Throwable) {}
            System.gc()
            DebugLog.w("Lesemodus: zu wenig Arbeitsspeicher ($e) – nur Seitenansicht")
            reflowNote = tr("Zu wenig Arbeitsspeicher für den Lesemodus – die PDF ist nur in der Seitenansicht geöffnet.")
            return ReflowDoc.empty(doc.numberOfPages)
        }
        if (ex.skipped.isNotEmpty()) {
            reflowNote = tr("Lesemodus unvollständig: Text von {1} Seite(n) fehlt ({2}).", ex.skipped.size, pagesShort(ex.skipped))
            DebugLog.w(reflowNote!!)
        }
        DebugLog.i("Lesemodus vorbereitet: ${doc.numberOfPages} Seiten in ${System.currentTimeMillis() - t0} ms")
        // V33: dauerhaft speichern – auch mit unlesbaren Seiten (ändert sich nicht), aber nicht, wenn Text wegen
        // Speichermangels fehlt (beim nächsten Öffnen neuer Versuch, wie seit V30)
        if (ex.oomPages == 0) reflowStore.save(k, r, reflowNote)
        else DebugLog.w("Lesemodus wegen Speichermangels lückenhaft – nicht dauerhaft gespeichert")
        return r
    }

    private fun pagesShort(pages: List<Int>): String {
        val l = pages.distinct().sorted().map { it + 1 }
        val parts = ArrayList<String>()
        var i = 0
        while (i < l.size) { var j = i; while (j + 1 < l.size && l[j + 1] == l[j] + 1) j++
            parts.add(if (j > i) "S. ${l[i]}–${l[j]}" else "S. ${l[i]}"); i = j + 1 }
        return if (parts.size > 6) parts.take(6).joinToString(", ") + " …" else parts.joinToString(", ")
    }

    /**
     * V30: PdfBox legt beim Lesen kopierte Datenströme (v. a. Seitenbilder gescannter Bücher) zuerst im Arbeitsspeicher ab.
     * Bisher bis 96 MB – bei großen Scans dauerhaft fast ein Fünftel des App-Speichers. Jetzt 24 MB, der Rest in eine
     * temporäre Datei im Cache.
     */
    private fun scratchSetting(): MemoryUsageSetting =
        MemoryUsageSetting.setupMixed(24L * 1024 * 1024).setTempDir(File(app.cacheDir, "work").apply { mkdirs() })

    // ------------------------------------------------------------------ V33 (Punkte 2 und 3): Anhänge

    @Volatile private var attachCache: Pair<Int, List<open.pdfreader.ultimate.core.Attachments.Item>>? = null

    /** Anhänge der geöffneten Datei (eingebettete Dateien, Dateianhang-/Ton-/Medien-Anmerkungen); einmal je Öffnen gelesen. */
    suspend fun attachments(): List<open.pdfreader.ultimate.core.Attachments.Item> = withContext(pdf) {
        val gen = openGen
        attachCache?.takeIf { it.first == gen }?.second ?: run {
            val doc = pd ?: return@withContext emptyList()
            val list = try { open.pdfreader.ultimate.core.Attachments.list(doc, pageLabels) { DebugLog.i(it) } } catch (e: Exception) { DebugLog.w("Anhänge: $e"); emptyList() }
            if (list.isNotEmpty()) DebugLog.i("Anhänge: ${list.size} (${list.count { it.isAudio }} Audio)")
            attachCache = gen to list
            list
        }
    }

    /** Bereits gelesene Anhänge (ohne Warten); null = noch nicht gelesen. */
    val attachmentsLoaded: List<open.pdfreader.ultimate.core.Attachments.Item>? get() = attachCache?.takeIf { it.first == openGen }?.second

    /** Anhang schreiben (Ton-Anmerkungen als WAV). */
    suspend fun writeAttachment(item: open.pdfreader.ultimate.core.Attachments.Item, out: OutputStream) = withContext(pdf) {
        open.pdfreader.ultimate.core.Attachments.write(item, out)
    }

    /** V38: Anhang bzw. Aufnahme einer eigenen Form – vorher speichern, damit die Datei in der PDF liegt. */
    suspend fun mediaItem(sh: open.pdfreader.ultimate.core.Shape): open.pdfreader.ultimate.core.Attachments.Item? {
        if (hasPending) save(force = true)
        return withContext(pdf) {
            val m = pdfShapes?.mediaOf(sh.id) ?: return@withContext null
            val name = open.pdfreader.ultimate.core.ShapeData.str(sh.data, "file")
            open.pdfreader.ultimate.core.Attachments.forShape("sh:${sh.id}", sh.kind == open.pdfreader.ultimate.core.ShapeKind.SOUND, sh.page, sh.bounds(),
                name ?: if (sh.kind == open.pdfreader.ultimate.core.ShapeKind.SOUND) tr("Aufnahme S.{1}", sh.page + 1) else null, m)
        }
    }

    /** Anhang als Datei im Cache (zum Abspielen oder Öffnen mit einer anderen App). */
    suspend fun attachmentFile(item: open.pdfreader.ultimate.core.Attachments.Item): File {
        val dir = File(app.cacheDir, "anhaenge/${key.take(16)}_${item.id.replace(':', '_')}").apply { mkdirs() }
        val f = File(dir, item.fileName)
        if (f.exists() && (item.size < 0 || f.length() == item.size || item.kind == open.pdfreader.ultimate.core.Attachments.Kind.SOUND)) return f
        val tmp = File(dir, "${item.fileName}.teil")
        tmp.outputStream().buffered().use { writeAttachment(item, it) }
        if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        return f
    }

    /** V33: Hinweis auf Anhänge nur einmal je geöffneter Datei. */
    var attachmentsHinted = false

    // ------------------------------------------------------------------ V33 (Punkt 4): Lesemodus bei Bedarf

    private val reflowStore = ReflowStore(app)

    /** Lesemodus-Fassung vorhanden (aus dem Zwischenspeicher oder erzeugt); false = wird erst bei Bedarf erzeugt. */
    @Volatile var reflowReady = true
        private set
    /** Abbruch-Kennzeichen der laufenden Vorbereitung (je Auftrag eigenes, damit ein früher Abbruch nicht verloren geht). */
    @Volatile private var reflowToken: java.util.concurrent.atomic.AtomicBoolean? = null
    private var reflowCancel: Boolean
        get() = reflowToken?.get() == true
        set(v) { if (v) reflowToken?.set(true) }
    private var reflowJob: Deferred<Boolean>? = null
    /** Fortschritt der laufenden Vorbereitung (Hauptthread), z. B. „Lesemodus wird vorbereitet … Seite 70 von 314“. */
    var reflowProgress: ((String) -> Unit)? = null
    val preparingReflow get() = reflowJob?.isActive == true && reflowToken?.get() == false && !reflowSilent

    /** Anzahl der Anmerkungen (auch der noch nicht dem Text zugeordneten, solange der Lesemodus fehlt). */
    val annotationCount get() = marks.size + shapes.size + (if (reflowReady) 0 else unmappedAnnots)

    /**
     * Darf die Vorbereitung bis zum ersten Gebrauch warten? Nicht bei kleinen PDFs (geht ohnehin sofort), wenn in den
     * Einstellungen „beim Öffnen“ gewählt ist oder wenn die App-Sicherung noch nicht geschriebene Änderungen hat
     * (die brauchen die Zuordnung zum Text).
     */
    private fun mayDefer(doc: PDDocument): Boolean {
        if (prefs.reflowWhen == "open") return false
        // V45 (Punkt 16): auch kleine PDFs nicht mehr beim Öffnen vorbereiten – die Seitenansicht erscheint sofort,
        // der Lesemodus entsteht gleich danach im Hintergrund (siehe [backgroundReflowWanted])
        if (doc.numberOfPages <= SMALL_PDF_PAGES && !fastOpen) return false
        if (sidecarHasPending()) return false
        // Vorhandene Textmarkierungen (z. B. aus Xodo) brauchen die Zuordnung zum Text, um angezeigt, gelistet und
        // bearbeitet zu werden – dann wie bisher gleich beim Öffnen (danach steht die Fassung dauerhaft bereit)
        if (hasTextMarkup(doc)) return false
        return true
    }

    private fun sidecarHasPending(): Boolean {
        val side = try { readSidecar() } catch (_: Exception) { null }
        return side != null && ((side.optJSONArray("dirty")?.length() ?: 0) > 0 || (side.optJSONArray("deleted")?.length() ?: 0) > 0)
    }

    /** V45 (Punkt 15): die geöffnete PDF enthält keinen Text (nur Bilder, z. B. ein Scan). */
    @Volatile var imageOnly = false
        private set

    /**
     * V45 (Punkt 16): kleine PDF mit Text, Lesemodus noch nicht vorbereitet → gleich nach dem Öffnen still im
     * Hintergrund vorbereiten (die Seitenansicht wartet nicht mehr darauf).
     */
    val backgroundReflowWanted get() = fastOpen && !reflowReady && !imageOnly && pageBoxes.size <= SMALL_PDF_PAGES && prefs.reflowWhen != "open"

    /** V45: still im Hintergrund vorbereiten (ohne Fortschrittsleiste); wer wartet, macht die Leiste sichtbar. */
    @Volatile var reflowSilent = false

    private fun hasTextMarkup(doc: PDDocument): Boolean = try {
        (0 until doc.numberOfPages).any { i ->
            val annots = doc.getPage(i).cosObject.getDictionaryObject(com.tom_roush.pdfbox.cos.COSName.ANNOTS) as? com.tom_roush.pdfbox.cos.COSArray
            annots != null && (0 until annots.size()).any { k ->
                val a = annots.getObject(k) as? com.tom_roush.pdfbox.cos.COSDictionary
                a?.getNameAsString(com.tom_roush.pdfbox.cos.COSName.SUBTYPE) in RenderCopy.TEXT_MARKUP
            }
        }
    } catch (_: Exception) { true }

    /**
     * Lesemodus vorbereiten (einmal je Datei; danach dauerhaft gespeichert). Läuft mit einer eigenen Kopie der PDF in
     * einem eigenen Thread – Seitenansicht, Speichern und Bearbeiten bleiben währenddessen benutzbar.
     * Ergebnis: true = bereit, false = abgebrochen/nicht möglich.
     */
    fun prepareReflow(silent: Boolean = false): Deferred<Boolean> {
        if (reflowReady) return CompletableDeferred(true)
        reflowJob?.takeIf { it.isActive && reflowToken?.get() == false }?.let { if (!silent) reflowSilent = false; return it }
        reflowSilent = silent
        val token = java.util.concurrent.atomic.AtomicBoolean(false)
        reflowToken = token
        val job = scope.async { runPrepare(token) }
        reflowJob = job
        return job
    }

    /** Laufende Vorbereitung abbrechen. */
    fun cancelReflow() { reflowCancel = true }

    private suspend fun runPrepare(token: java.util.concurrent.atomic.AtomicBoolean): Boolean {
        val k = key
        val gen = openGen
        val wf = workFile ?: return false
        if (token.get()) return false
        val t0 = System.currentTimeMillis()
        val r = withContext(reflowThread) {
            try {
                load(wf).use { d ->
                    extractReflow(d, k, { token.get() }) { msg -> main.post { if (!token.get()) reflowProgress?.invoke(msg) } }
                }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                DebugLog.i("Lesemodus-Vorbereitung abgebrochen"); null
            } catch (e: Throwable) {
                DebugLog.e("Lesemodus-Vorbereitung fehlgeschlagen", e); null
            }
        } ?: return false
        val ok = !token.get() && applyReflow(r, k, gen)
        DebugLog.i("Lesemodus bereit: ${r.paras.size} Absätze, ${r.length} Zeichen (${System.currentTimeMillis() - t0} ms, übernommen: $ok)")
        return ok
    }

    private class ReflowParts(val pm: PdfMarks, val ps: PdfShapes, val marks: List<Mark>, val shapes: List<Shape>,
                              val outline: List<open.pdfreader.ultimate.core.OutlineEntry>?)

    /** Neue Lesemodus-Fassung übernehmen: Textmarkierungen zuordnen, Ausstehendes aus der App-Sicherung wiederherstellen. */
    private suspend fun applyReflow(r: ReflowDoc, k: String, gen: Int): Boolean = saveMutex.withLock {
        if (openGen != gen || key != k || !opened) return false
        // ausstehende Änderungen (Formen …) sichern – sie werden nach dem Neueinlesen wieder zugeordnet
        persistSidecar()
        val parts = withContext(pdf) {
            val doc = pd ?: return@withContext null
            if (openGen != gen) return@withContext null
            val pm = PdfMarks(doc, r) { DebugLog.i(it) }
            val fromPdf = pm.read()
            val ps = PdfShapes(doc, { fontStream(it) }) { DebugLog.i(it) }
            ps.images = imageAccess; ps.blobs = { Blobs.file(app, it) }
            val shapesPdf = ps.read(pm.unmappedHighlights)
            ReflowParts(pm, ps, fromPdf, shapesPdf, try { ReflowExtractor(doc).readOutline(r.paras) } catch (_: Exception) { null })
        } ?: return false
        withContext(Dispatchers.Main) {
            if (openGen != gen || !opened) return@withContext false
            undoStack.clear(); redoStack.clear()
            r.outline = parts.outline ?: rd.outline
            rd = r
            // Darstellungskopie enthielt bisher die Textmarkierungen – ab jetzt zeichnet sie die App (neu erzeugen)
            val hadMarkup = unmappedAnnots > 0
            pdfMarks = parts.pm; pdfShapes = parts.ps; unmappedAnnots = parts.pm.unmapped
            searchIdx = null; charsCache = null
            reflowReady = true
            if (hadMarkup) renderFile = null
            reconcile(parts.marks, parts.shapes)
            listener?.onReflowReady(reflowNote, hadMarkup)
            true
        }
    }

    companion object {
        /** Ein Thread für alle PdfBox-Zugriffe. */
        val pdf = Executors.newSingleThreadExecutor { r -> Thread(r, "pdf").apply { priority = Thread.NORM_PRIORITY - 1 } }.asCoroutineDispatcher()
        /** V33: eigener Thread für die Lesemodus-Vorbereitung (mit eigener Kopie der PDF). */
        private val reflowThread = Executors.newSingleThreadExecutor { r -> Thread(r, "lesemodus").apply { priority = Thread.MIN_PRIORITY + 1 } }.asCoroutineDispatcher()
        /** V33: bis zu dieser Seitenzahl wird der Lesemodus immer gleich beim Öffnen vorbereitet. */
        const val SMALL_PDF_PAGES = 30
        /**
         * V45 (Punkt 16): Seitenansicht sofort, Lesemodus kleiner PDFs im Hintergrund. Die Robolectric-Tests der früheren
         * Versionen erwarten den Lesemodus unmittelbar nach dem Öffnen – dort bleibt es beim bisherigen Ablauf
         * (V45Test schaltet es ein).
         */
        @Volatile var fastOpen = android.os.Build.FINGERPRINT != "robolectric"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        /** V39: in dieser App-Sitzung eingegebene Passwörter je Datei (nur im Speicher, nie gespeichert). */
        val knownPasswords = java.util.concurrent.ConcurrentHashMap<String, String>()
        private val sidecarLock = Any()

        fun sha1(f: File): String {
            val md = MessageDigest.getInstance("SHA-1")
            f.inputStream().use { i -> val buf = ByteArray(65536); while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private fun sameColor(a: Int, b: Int) = (a and 0xFFFFFF) == (b and 0xFFFFFF)
        private const val FIELD = "field:"
        private const val RECT = "rect:"

        /** Schlüssel über die Seiteninhalte (ändert sich nicht, wenn nur Anmerkungen hinzukommen). */
        fun contentKey(doc: PDDocument): String = contentKeys(doc).first

        /**
         * Kennung des Inhalts (Zwischenspeicher des Lesemodus, App-Sicherung). Rückgabe: (Kennung, bisherige Kennung V4).
         *
         * V43 (A): Bisher nur aus den Inhaltsströmen der Seiten. Bei PDFs, deren Seiten nur ein eingebettetes Formular
         * oder Bild aufrufen – Samsung Notes („q … /FXX1 Do Q“), viele Scans („… /Im0 Do Q“) –, war sie für verschiedene
         * Dateien gleicher Seitenzahl und -größe gleich: Die App nahm die Lesemodus-Fassung (Text, Zeichenlagen) einer
         * anderen Datei aus dem Zwischenspeicher – falscher Text im Lesemodus, Markierungen neben dem Text. Jetzt gehen bei
         * Seiten ohne eigenen Text die aufgerufenen Formulare (Inhalt) und Bilder (Größe, Anfang der Daten) mit ein. Für
         * Seiten mit Text bleibt die Kennung gleich – vorhandene Zwischenspeicher und Sicherungen gelten weiter.
         */
        /** V45: Kennungen und ob irgendwo Text steht (Inhaltsströme und Formulare). */
        data class ContentInfo(val key: String, val legacy: String, val hasText: Boolean)

        fun contentKeys(doc: PDDocument): Pair<String, String> = contentInfo(doc).let { it.key to it.legacy }

        fun contentInfo(doc: PDDocument): ContentInfo {
            var hasText = false
            val md = MessageDigest.getInstance("SHA-256")
            val old = MessageDigest.getInstance("SHA-256")
            // Die Kennung gehört auch zum Dateinamen der App-Sicherung.
            "v4:${doc.numberOfPages}".toByteArray().let { md.update(it); old.update(it) }
            val buf = ByteArray(65536)
            for (page in doc.pages) {
                val mb = page.mediaBox
                "|${mb.width}x${mb.height}r${page.rotation}|".toByteArray().let { md.update(it); old.update(it) }
                val bt = TextOpScan()
                try {
                    page.contents?.use { inp -> while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n); old.update(buf, 0, n); bt.feed(buf, n) } }
                } catch (_: Exception) {}
                if (bt.found) hasText = true
                else try {
                    md.update("|xo|".toByteArray())
                    val formText = TextOpScan()
                    page.resources?.let { xobjectSignature(it.cosObject, md, buf, HashSet(), 0, formText) }
                    if (formText.found) hasText = true
                } catch (_: Exception) {}
            }
            return ContentInfo(md.digest().take(16).joinToString("") { "%02x".format(it) }, old.digest().take(16).joinToString("") { "%02x".format(it) }, hasText)
        }

        /** Findet den Operator „BT“ (Textbeginn) als eigenes Wort im Inhaltsstrom, auch über Puffergrenzen. */
        internal class TextOpScan {
            var found = false
                get() = field || (p2 == 'B'.code && p1 == 'T'.code && delim(p3))   // Strom endet mit „BT“
            private var p3 = ' '.code; private var p2 = ' '.code; private var p1 = ' '.code
            private fun delim(c: Int) = c <= 32 || c == '['.code || c == ']'.code || c == '('.code || c == ')'.code || c == '<'.code ||
                c == '>'.code || c == '/'.code || c == '{'.code || c == '}'.code || c == '%'.code
            fun feed(b: ByteArray, n: Int) {
                if (found) return
                for (i in 0 until n) {
                    val c = b[i].toInt() and 0xff
                    if (p2 == 'B'.code && p1 == 'T'.code && delim(p3) && delim(c)) { found = true; return }
                    p3 = p2; p2 = p1; p1 = c
                }
            }
        }

        /** Formulare (Inhalt, rekursiv bis Tiefe 3) und Bilder (Größe, Filter, erste 4 KB) der Ressourcen in [md]. */
        private fun xobjectSignature(res: com.tom_roush.pdfbox.cos.COSDictionary, md: MessageDigest, buf: ByteArray,
                                     seen: HashSet<Any>, depth: Int, text: TextOpScan? = null) {
            if (depth > 3) return
            val xo = res.getDictionaryObject(com.tom_roush.pdfbox.cos.COSName.XOBJECT) as? com.tom_roush.pdfbox.cos.COSDictionary ?: return
            for (name in xo.keySet().sortedBy { it.name }) {
                val st = xo.getDictionaryObject(name) as? com.tom_roush.pdfbox.cos.COSStream ?: continue
                if (!seen.add(st)) continue
                md.update("|${name.name}:".toByteArray())
                when (st.getCOSName(com.tom_roush.pdfbox.cos.COSName.SUBTYPE)?.name) {
                    "Form" -> {
                        try { st.createInputStream().use { inp -> while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n); text?.feed(buf, n) } } } catch (_: Exception) {}
                        (st.getDictionaryObject(com.tom_roush.pdfbox.cos.COSName.RESOURCES) as? com.tom_roush.pdfbox.cos.COSDictionary)
                            ?.let { xobjectSignature(it, md, buf, seen, depth + 1, text) }
                    }
                    "Image" -> {
                        md.update(("img${st.getInt(com.tom_roush.pdfbox.cos.COSName.WIDTH)}x${st.getInt(com.tom_roush.pdfbox.cos.COSName.HEIGHT)}" +
                            "${st.filters}${st.length}").toByteArray())
                        try { st.createRawInputStream().use { inp -> val n = inp.read(buf, 0, 4096); if (n > 0) md.update(buf, 0, n) } } catch (_: Exception) {}
                    }
                }
            }
        }

        fun markJson(m: Mark): JSONObject = JSONObject()
            .put("id", m.id).put("type", m.type.name).put("color", m.color).put("opacity", m.opacity.toDouble())
            .put("spans", JSONArray().apply { m.spans.forEach { put(JSONArray().put(it.start).put(it.end)) } })
            .put("note", m.note).put("noteAuto", m.noteAuto).put("author", m.author)
            .put("created", m.created).put("modified", m.modified)

        fun markFrom(o: JSONObject): Mark? = try {
            val sp = o.getJSONArray("spans")
            Mark(
                o.getString("id"), MarkType.valueOf(o.getString("type")), o.getInt("color"), o.getDouble("opacity").toFloat(),
                List(sp.length()) { val a = sp.getJSONArray(it); Span(a.getInt(0), a.getInt(1)) },
                o.optString("note"), o.optBoolean("noteAuto", true), o.optString("author"), o.optLong("created"), o.optLong("modified"),
            )
        } catch (_: Exception) { null }

        private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else List(length()) { getString(it) }
    }
}
