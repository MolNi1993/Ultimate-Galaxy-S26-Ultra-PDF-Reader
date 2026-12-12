package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ListPopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.Attachments
import open.pdfreader.ultimate.core.ReflowDoc
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.Blobs
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSession
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * V40: Suchverlauf und Löschen-X im Suchfeld (Punkte 7, 8), „Gehe zu Seite“ über die Seitenanzeige (Punkt 9),
 * Ausrichten von Formularfeldern an Textzeilen (Punkt 5) und das Werkzeug „Audio-Button“ (Punkt 10).
 */
class V40Ui(private val a: ReaderActivity) {

    private val ui get() = a.v4.ui

    // ================================================================== Suche: Verlauf und X (Punkte 7, 8)

    private var historyPopup: ListPopupWindow? = null
    /** Für Tests: zuletzt angezeigte Verlaufseinträge (null = Liste nicht offen). */
    var shownHistory: List<String>? = null
        private set

    fun setupSearch() {
        val et = a.findViewById<EditText>(R.id.searchText)
        val clear = a.findViewById<ImageButton>(R.id.searchClear)
        clear.setOnClickListener { clearSearchField() }
        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                clear.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                if (!filling) showHistory(s?.toString().orEmpty())
            }
        })
        et.setOnFocusChangeListener { _, has -> if (has) showHistory(et.text.toString()) else hideHistory() }
        et.setOnClickListener { showHistory(et.text.toString()) }
    }

    /** X: Suchbegriff löschen, Treffer zurücksetzen – die Suchleiste bleibt offen, die Tastatur kommt. */
    fun clearSearchField() {
        val et = a.findViewById<EditText>(R.id.searchText)
        filling = true; et.setText(""); filling = false
        a.clearSearchHits()
        et.requestFocus()
        (a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(et, 0)
        showHistory("")
    }

    /** Begriff nach dem Suchen vorn in den Verlauf (höchstens 30, ohne Doppelte; Groß/klein egal). */
    fun remember(q: String) {
        val t = q.trim()
        if (t.isEmpty()) return
        a.prefs.searchHistory = listOf(t) + a.prefs.searchHistory.filter { !it.equals(t, ignoreCase = true) }
    }

    private var filling = false

    /** Verlauf unter dem Suchfeld: passende frühere Begriffe (beginnend mit bzw. enthaltend das Getippte). */
    fun showHistory(prefix: String) {
        val et = a.findViewById<EditText>(R.id.searchText)
        if (a.findViewById<View>(R.id.searchBar).visibility != View.VISIBLE) { hideHistory(); return }
        val p = prefix.trim()
        val all = a.prefs.searchHistory
        val items = (if (p.isEmpty()) all else all.filter { it.startsWith(p, true) } + all.filter { !it.startsWith(p, true) && it.contains(p, true) })
            .filter { !it.equals(p, ignoreCase = true) }.take(8)
        if (items.isEmpty()) { hideHistory(); return }
        val rows = items.map { "🕘  $it" } + listOf(tr("Verlauf löschen"))
        val pop = historyPopup ?: ListPopupWindow(a).also { historyPopup = it }
        pop.anchorView = et
        pop.setAdapter(ArrayAdapter(a, android.R.layout.simple_list_item_1, rows))
        pop.width = max(et.width, ui.dp(260f))
        pop.isModal = false
        pop.inputMethodMode = ListPopupWindow.INPUT_METHOD_NEEDED
        pop.setOnItemClickListener { _, _, pos, _ ->
            if (pos >= items.size) { a.prefs.searchHistory = emptyList(); hideHistory(); return@setOnItemClickListener }
            pick(items[pos])
        }
        shownHistory = items
        if (!pop.isShowing) try { pop.show() } catch (_: Exception) {} else pop.show()
    }

    /** Eintrag aus dem Verlauf: ins Suchfeld übernehmen und gleich suchen. */
    fun pick(q: String) {
        val et = a.findViewById<EditText>(R.id.searchText)
        hideHistory()
        filling = true; et.setText(q); et.setSelection(q.length); filling = false
        DebugLog.i("Suchverlauf: „$q“")
        a.runSearch(q)
    }

    fun hideHistory() { historyPopup?.let { if (it.isShowing) it.dismiss() }; shownHistory = null }

    // ================================================================== Gehe zu Seite (Punkt 9, Video 9)

    /** Wie Xodo: Seitenanzeige antippen → „Gehe zu Seite“, Seitenzahl (1 - n), Ziffern-Tastatur, OK springt. */
    var lastGoto: androidx.appcompat.app.AlertDialog? = null
        private set

    fun gotoPageDialog() {
        val s = a.session ?: return
        val n = if (a.pageMode) a.pages.pageCount.coerceAtLeast(1) else s.rd.pageCount.coerceAtLeast(1)
        val et = TextInputEditText(a).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_GO
            setImeActionLabel(tr("Öffnen"), EditorInfo.IME_ACTION_GO)
            isSingleLine = true
        }
        val til = TextInputLayout(a).apply { hint = tr("Seitenzahl (1 - {1})", n); addView(et) }
        val box = android.widget.FrameLayout(a).apply { setPadding(ui.dp(22f), ui.dp(8f), ui.dp(22f), 0); addView(til) }
        val dlg = MaterialAlertDialogBuilder(a).setTitle(tr("Gehe zu Seite")).setView(box)
            .setNegativeButton(tr("ABBRECHEN"), null)
            .setPositiveButton("OK", null)
            .create()
        fun go() {
            val p = et.text?.toString()?.trim()?.toIntOrNull()
            if (p == null || p < 1 || p > n) { til.error = tr("Bitte eine Seite von 1 bis {1} eingeben", n); return }
            dlg.dismiss()
            DebugLog.i("Gehe zu Seite $p")
            a.goToPage(p - 1)
        }
        et.setOnEditorActionListener { _, _, _ -> go(); true }
        dlg.setOnShowListener { dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { go() } }
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        lastGoto = dlg
        dlg.show()
        et.requestFocus()
    }

    // ================================================================== Ausrichten an Textzeilen (Punkt 5)

    /** Textzeile einer Seite: Grundlinie, Ober-/Unterkante, Textteile (x-Bereiche, durch große Lücken getrennt). */
    class Line(val base: Float, val top: Float, val bottom: Float, val runs: List<FloatArray>)

    private var lineCache: Triple<ReflowDoc, Int, List<Line>>? = null

    fun linesOf(s: DocSession, page: Int): List<Line> {
        val rd = s.rd
        lineCache?.let { (r, p, l) -> if (r === rd && p == page) return l }
        val idx = s.charsByPage.getOrNull(page) ?: return emptyList()
        val byLine = LinkedHashMap<Int, ArrayList<Int>>()
        for (i in idx) {
            val g = rd.geoms.getOrNull(rd.charGeom[i]) ?: continue
            if (abs(g.dy) > 0.15f || g.dx < 0.9f) continue   // nur waagrechte Zeilen
            byLine.getOrPut(rd.charLine[i]) { ArrayList() }.add(i)
        }
        val out = ArrayList<Line>()
        for (chars in byLine.values) {
            if (chars.isEmpty()) continue
            val ys = chars.map { rd.charY[it] }.sorted()
            val base = ys[ys.size / 2]
            var asc = 0f; var desc = 0f
            for (i in chars) { val g = rd.geoms[rd.charGeom[i]]; asc = max(asc, g.asc); desc = min(desc, g.desc) }
            if (asc <= 0f) asc = 8f
            if (desc >= 0f) desc = -asc * 0.25f
            val fs = asc - desc
            // Füllzeichen („……“, „____“, „----“ ab drei Zeichen) gelten als Lücke zum Ausfüllen
            val sorted = chars.sortedBy { rd.charX[it] }
            val filler = BooleanArray(sorted.size)
            var k = 0
            while (k < sorted.size) {
                val ch = rd.text[sorted[k]]
                if (ch == '.' || ch == '_' || ch == '…' || ch == '-') {
                    var e = k
                    while (e + 1 < sorted.size && rd.text[sorted[e + 1]] == ch) e++
                    if (e - k >= 2 || ch == '…') for (q in k..e) filler[q] = true
                    k = e + 1
                } else k++
            }
            val runs = ArrayList<FloatArray>()
            var cur: FloatArray? = null
            for ((q, i) in sorted.withIndex()) {
                if (filler[q]) { cur = null; continue }
                val x0 = rd.charX[i]; val x1 = x0 + rd.charW[i]
                val c = cur
                if (c != null && x0 - c[1] <= max(fs * 1.1f, 5f)) c[1] = max(c[1], x1)
                else { cur = floatArrayOf(x0, x1); runs.add(cur) }
            }
            if (runs.isNotEmpty()) out.add(Line(base, base + asc, base + desc, runs))
        }
        lineCache = Triple(rd, page, out)
        return out
    }

    /**
     * Feld [r] (Benutzerraum) zwischen zwei Textteilen einer Zeile (oder hinter dem letzten): senkrecht auf die Zeile
     * (Mitte des Textbands), waagrecht mit kleinem Abstand an den Text davor bzw. danach, sofern nahe. Rückgabe: neues
     * Rechteck und Hilfslinie [x0, y, x1] auf der Grundlinie.
     */
    fun snapFieldRect(page: Int, r: FloatArray): Pair<FloatArray, FloatArray>? {
        if (!a.prefs.fieldSnap) return null
        val s = a.session ?: return null
        if (!s.reflowReady) return null
        val h = r[3] - r[1]; val w = r[2] - r[0]
        val cy = (r[1] + r[3]) / 2f; val cx = (r[0] + r[2]) / 2f
        var best: Line? = null; var bestDy = Float.MAX_VALUE
        var left: FloatArray? = null; var right: FloatArray? = null
        for (ln in linesOf(s, page)) {
            val band = ln.top - ln.bottom
            val lc = (ln.top + ln.bottom) / 2f
            val dy = abs(cy - lc)
            if (dy > max(max(band * 0.75f, h * 0.6f), 5f)) continue
            if (ln.runs.any { cx > it[0] && cx < it[1] }) continue          // Mitte liegt auf Text
            val lft = ln.runs.lastOrNull { it[1] <= cx }
            val rgt = ln.runs.firstOrNull { it[0] >= cx }
            if (lft == null && rgt == null) continue
            // nur in der Nähe der Zeile (nicht weit links bzw. rechts davon)
            if (lft == null && rgt != null && rgt[0] - r[2] > 40f) continue
            if (rgt == null && lft != null && r[0] - lft[1] > 120f) continue
            if (dy < bestDy) { best = ln; bestDy = dy; left = lft; right = rgt }
        }
        val ln = best ?: return null
        val lc = (ln.top + ln.bottom) / 2f
        var x0 = r[0]
        val pad = 3f
        val l = left; val rt = right
        val gapW = (rt?.get(0) ?: Float.MAX_VALUE) - (l?.get(1) ?: -Float.MAX_VALUE) - 2 * pad
        if (gapW >= w) {
            if (l != null && x0 < l[1] + pad + 14f) x0 = l[1] + pad
            else if (rt != null && rt[0] - (x0 + w) < pad + 14f) x0 = rt[0] - pad - w
        } else if (l != null) x0 = l[1] + pad
        val nr = floatArrayOf(x0, lc - h / 2f, x0 + w, lc + h / 2f)
        val gx0 = l?.get(0) ?: nr[0]; val gx1 = rt?.get(1) ?: nr[2]
        return nr to floatArrayOf(min(gx0, nr[0]), ln.base, max(gx1, nr[2]))
    }

    // ================================================================== Audio-Button (Punkt 10)

    /** Für Tests: zuletzt angezeigte Auswahl (Audio-Anhänge) bzw. zuletzt abgespielter Button. */
    var lastChoices: List<Attachments.Item> = emptyList()
        private set
    var lastChooser: androidx.appcompat.app.AlertDialog? = null
        private set
    var lastPlayed: Pair<String, Attachments.Item>? = null
        private set

    /** Werkzeug: Stelle antippen bzw. Rahmen aufziehen → Audio wählen → Button erscheint (ausgewählt). */
    fun placeAudioButton(page: Int, rect: FloatArray?, at: FloatArray) {
        val s = a.session ?: return
        // vorhandener Button an der Stelle → auswählen statt neu
        s.shapes.firstOrNull { it.kind == ShapeKind.AUDIO_BTN && it.page == page && it.distance(at[0], at[1]) <= 0f }?.let { a.selectShape(it); return }
        val b = s.pageBoxes[page]
        val r = rect?.takeIf { it[2] - it[0] >= 12f && it[3] - it[1] >= 10f } ?: run {
            val bw = 96f; val bh = 24f
            val x0 = (at[0] - bw / 2).coerceIn(b.llx, max(b.llx, b.urx - bw)); val y0 = (at[1] - bh / 2).coerceIn(b.lly, max(b.lly, b.ury - bh))
            floatArrayOf(x0, y0, x0 + bw, y0 + bh)
        }
        chooseAudioFor(s, null) { data, label ->
            val st = a.styles.get(Tool.AUDIO_BTN)
            val now = System.currentTimeMillis()
            val sh = Shape(PageView.newId(), ShapeKind.AUDIO_BTN, page, listOf(r), st.color, opacity = st.opacity, width = 1f,
                text = label, author = a.prefs.author, created = now, modified = now, data = data)
            s.addShape(sh)
            a.selectShape(sh)
            DebugLog.i("Audio-Button „$label“ S.${page + 1}")
            if (!a.prefs.continuousAnnot) { a.activeTool = null; a.buildToolRow(); a.updateUi() }
        }
    }

    /** Ausgewählten Button mit einem anderen Audio verknüpfen. */
    fun chooseAudio(sh: Shape) {
        val s = a.session ?: return
        chooseAudioFor(s, sh) { data, label ->
            val cur = s.shape(sh.id) ?: return@chooseAudioFor
            val keepLabel = cur.text.isNotBlank() && cur.text != ShapeData.str(cur.data, "auto")
            s.updateShape(cur, cur.copy(data = data, text = if (keepLabel) cur.text else label))
            a.selectShape(s.shape(sh.id) ?: return@chooseAudioFor)
        }
    }

    /**
     * Auswahl: alle Audio-Anhänge der PDF (eingebettete Dateien, Anhang-/Ton-Anmerkungen, Aufnahmen) und „Audiodatei vom
     * Gerät …“. [done] bekommt LMData und eine Beschriftung.
     */
    private fun chooseAudioFor(s: DocSession, sh: Shape?, done: (String, String) -> Unit) {
        a.lifecycleScope.launch {
            if (s.hasPending) s.save(force = true)   // eigene Aufnahmen/Anhänge zuerst in die PDF
            val items = try { s.attachments().filter { it.isAudio } } catch (_: Exception) { emptyList() }
            if (a.session !== s || a.isFinishing) return@launch
            lastChoices = items
            val labels = items.map { "${a.attach.label(it)}${if (it.anyPage >= 0) "  · S. ${s.pageLabel(it.anyPage)}" else ""}" } + listOf(tr("Audiodatei vom Gerät …"))
            val curRef = sh?.let { ShapeData.str(it.data, "ref") }
            val dlg = MaterialAlertDialogBuilder(a).setTitle(if (sh == null) tr("Audio-Button: Audio wählen") else tr("Audio wählen"))
                .setItems(labels.toTypedArray()) { d, i ->
                    d.dismiss()
                    if (i < items.size) {
                        val it = items[i]
                        val label = a.attach.label(it).take(40)
                        done(ShapeData.with("", "lmk" to "abtn", "ref" to it.name, "refKind" to it.kind.name, "refPage" to it.page, "auto" to label), label)
                    } else pickDeviceAudio(done)
                }
                .setNegativeButton(tr("Abbrechen"), null)
                .apply { if (items.isEmpty()) setMessage(tr("Diese PDF hat noch keine Audio-Anhänge – eine Audiodatei vom Gerät wählen.")) }
                .create()
            if (items.isEmpty()) {
                // ohne Anhänge: gleich die Dateiauswahl (Liste wäre nur ein Eintrag)
                dlg.setButton(android.app.AlertDialog.BUTTON_POSITIVE, tr("Datei wählen …")) { _, _ -> pickDeviceAudio(done) }
            }
            lastChooser = dlg
            dlg.show()
            DebugLog.i("Audio-Button: ${items.size} Audio-Anhänge zur Wahl${curRef?.let { ", bisher „$it“" } ?: ""}")
        }
    }

    private fun pickDeviceAudio(done: (String, String) -> Unit) {
        a.filePicked = { uri -> a.lifecycleScope.launch { importAudio(uri)?.let { (data, label) -> done(data, label) } } }
        a.pickFile.launch(arrayOf("audio/*"))
    }

    /** Audiodatei in den App-Speicher kopieren → LMData des Buttons (Datei wird beim Speichern am Button eingebettet). */
    suspend fun importAudio(uri: android.net.Uri): Pair<String, String>? = withContext(Dispatchers.IO) {
        try {
            var name = tr("Audio")
            if (uri.scheme == "file") name = java.io.File(uri.path!!).name
            else a.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0)?.let { name = it } }
            val ext = name.substringAfterLast('.', "mp3")
            val mime = (if (uri.scheme == "file") null else a.contentResolver.getType(uri)) ?: Attachments.MIME_BY_EXT[ext.lowercase()] ?: "audio/mpeg"
            val blob = Blobs.create(a, ext) { f -> (if (uri.scheme == "file") java.io.File(uri.path!!).inputStream() else a.contentResolver.openInputStream(uri))!!.use { i -> f.outputStream().use { i.copyTo(it) } } }
            val label = name.substringBeforeLast('.').ifBlank { name }.take(40)
            ShapeData.with("", "lmk" to "abtn", "blob" to blob, "file" to Attachments.safe(name), "mime" to mime, "auto" to label) to label
        } catch (e: Exception) {
            DebugLog.e("Audio-Button: Datei", e)
            withContext(Dispatchers.Main) { Toast.makeText(a, tr("Audiodatei konnte nicht gelesen werden."), Toast.LENGTH_LONG).show() }
            null
        }
    }

    /** Button antippen: verknüpftes Audio abspielen; spielt es schon, anhalten. */
    fun playButton(sh: Shape) {
        val s = a.session ?: return
        if (a.pages.playingButton == sh.id && a.attach.isPlaying) { a.attach.stop(); return }
        a.lifecycleScope.launch {
            val item = resolve(s, sh)
            if (a.session !== s) return@launch
            if (item == null) {
                Toast.makeText(a, tr("Das verknüpfte Audio wurde nicht gefunden – Button lange drücken → „Audio wählen“."), Toast.LENGTH_LONG).show()
                return@launch
            }
            lastPlayed = sh.id to item
            DebugLog.i("Audio-Button: spielt „${item.name}“")
            a.pages.playingButton = sh.id
            a.attach.play(s, item) { if (a.pages.playingButton == sh.id) a.pages.playingButton = null }
        }
    }

    /** Verknüpftes Audio suchen: Anhang nach Name (und Art/Seite) bzw. die eigene Datei des Buttons. */
    suspend fun resolve(s: DocSession, sh: Shape): Attachments.Item? {
        val ref = ShapeData.str(sh.data, "ref") ?: return try { s.mediaItem(sh) } catch (_: Exception) { null }
        val kind = ShapeData.str(sh.data, "refKind")
        val page = ShapeData.int(sh.data, "refPage", -2)
        val list = try { s.attachments() } catch (_: Exception) { emptyList() }
        return list.firstOrNull { it.name == ref && it.kind.name == kind && it.page == page }
            ?: list.firstOrNull { it.name == ref && it.isAudio }
            ?: list.firstOrNull { it.name.equals(ref, ignoreCase = true) }
    }

    /** Beschriftung ändern (leer = nur ▶). */
    fun labelDialog(sh: Shape) {
        val s = a.session ?: return
        val et = ui.edit(sh.text, tr("Beschriftung"), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val box = android.widget.FrameLayout(a).apply { setPadding(ui.dp(20f), ui.dp(8f), ui.dp(20f), 0); addView(et) }
        MaterialAlertDialogBuilder(a).setTitle(tr("Beschriftung des Buttons")).setView(box)
            .setPositiveButton("OK") { _, _ ->
                val cur = s.shape(sh.id) ?: return@setPositiveButton
                s.updateShape(cur, cur.copy(text = et.text.toString().trim(), data = ShapeData.with(cur.data, "auto" to "")))
                s.shape(sh.id)?.let { a.selectShape(it) }
            }
            .setNegativeButton(tr("Abbrechen"), null).show()
        et.requestFocus()
    }
}
