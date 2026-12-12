package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.core.AutoOutline
import open.pdfreader.ultimate.core.KiPrompts
import open.pdfreader.ultimate.core.KiText
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.core.ReflowDoc
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.KiClient
import java.util.concurrent.atomic.AtomicBoolean

/**
 * V46: KI-Assistent (Mistral) im Leser.
 *
 * - **Gliederung automatisch erstellen** ([autoOutline]): Überschriften offline erkennen, optional mit KI ordnen;
 *   Ergebnis als Entwurf im Gliederungseditor.
 * - **Zusammenfassen als Notiz** ([summarizeCurrent], [summarizeEntry], [summarizeSpan], [summarizeAllDialog]):
 *   Kapitel, Artikel oder markierter Text → Haftnotiz am Anfang des Abschnitts.
 * - **Fragen an das Dokument** ([openPanel]): Chat-Leiste über der unteren Bildschirmhälfte mit Seitenbelegen.
 *
 * Gesendet wird nur Text, nie die PDF. Ohne Schlüssel fragt die App danach; beim ersten Mal erscheint ein Hinweis.
 */
internal class KiAssist(private val a: ReaderActivity) {
    private val ui = UiKit(a)
    private fun dp(v: Float) = ui.dp(v)
    private val prefs get() = a.prefs

    /** Für Tests. */
    var lastDialog: AlertDialog? = null
    var lastSummary: String? = null
    var lastInfo: String? = null
    var lastOutlineNote: String? = null
    var panel: KiAskPanel? = null

    data class Target(val title: String, val start: Int, val end: Int, val page: Int)

    // ================================================================== Vorbereitung

    private fun info(title: String, msg: String) {
        lastInfo = msg
        lastDialog = MaterialAlertDialogBuilder(a).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show()
    }

    /** Schlüssel vorhanden? Sonst eingeben lassen (V47: Mistral und/oder Gemini; Links zu den Konsolen). */
    fun withKey(then: () -> Unit) {
        if (prefs.kiHasKey) { then(); return }
        fun field(v: String, hint: String) = ui.edit(v, hint, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD).apply { isSingleLine = true }
        val mistral = field(prefs.mistralKey, tr("Mistral-API-Schlüssel"))
        val gemini = field(prefs.geminiKey, tr("Gemini-API-Schlüssel"))
        val col = ui.column(24f).apply {
            addView(ui.hint(tr("Der KI-Assistent nutzt Mistral und, wenn Mistral ablehnt (z. B. kostenloses Kontingent aufgebraucht), Google Gemini. Beide Schlüssel sind kostenlos und ohne Kreditkarte: Mistral unter console.mistral.ai → „API Keys“, Gemini unter aistudio.google.com → „Get API key“. Ein Schlüssel genügt.")))
            addView(mistral); addView(gemini)
        }
        val d = MaterialAlertDialogBuilder(a).setTitle(tr("KI-Schlüssel eintragen")).setView(col)
            .setPositiveButton(tr("Speichern"), null).setNegativeButton(tr("Abbrechen"), null).setNeutralButton(tr("Schlüssel holen …"), null).show()
        lastDialog = d
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { v ->
            val pm = androidx.appcompat.widget.PopupMenu(a, v)
            pm.menu.add(0, 0, 0, tr("Mistral-Konsole öffnen")); pm.menu.add(0, 1, 1, tr("Google AI Studio öffnen"))
            pm.setOnMenuItemClickListener { a.openUrl(if (it.itemId == 0) "https://console.mistral.ai/api-keys" else "https://aistudio.google.com/apikey"); true }
            pm.show()
        }
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val mk = mistral.text.toString().trim(); val gk = gemini.text.toString().trim()
            if (mk.length < 16 && gk.length < 16) { (if (prefs.kiProvider == KiClient.GEMINI) gemini else mistral).error = tr("Schlüssel einfügen"); return@setOnClickListener }
            if (mk.length >= 16) prefs.mistralKey = mk
            if (gk.length >= 16) prefs.geminiKey = gk
            d.dismiss()
            if (prefs.kiHasKey) then() else info(tr("KI-Schlüssel"), tr("Für den eingestellten Anbieter fehlt noch der Schlüssel (Einstellungen › KI-Assistent)."))
        }
    }

    /** Wer hat geantwortet (Modell, ggf. warum der andere Anbieter nicht). */
    fun answeredBy(): String = KiClient.label(KiClient.lastModel) + (KiClient.lastSwitchNote?.let { " ($it)" } ?: "")

    private var shownSwitch: String? = null
    /** Einmal je Grund melden, dass ein anderer Anbieter geantwortet hat. */
    fun switchToast() {
        val n = KiClient.lastSwitchNote ?: return
        if (n == shownSwitch) return
        shownSwitch = n
        Toast.makeText(a, tr("{1} – es antwortet {2}.", n, KiClient.label(KiClient.lastModel)), Toast.LENGTH_LONG).show()
    }

    /** Einmaliger Hinweis (was gesendet wird), auf Wunsch Bestätigung vor jeder Anfrage. */
    private fun notice(then: () -> Unit) {
        // V47: Hinweis auch einmal, sobald ein Gemini-Schlüssel eingetragen ist
        val geminiNew = prefs.geminiKey.isNotBlank() && !prefs.sp.getBoolean("ki_notice_gemini", false)
        if (!prefs.kiNoticeShown || geminiNew) {
            lastDialog = MaterialAlertDialogBuilder(a).setTitle(tr("KI-Assistent (Mistral, Gemini)"))
                .setMessage(tr("Für diese Funktion sendet die App Text aus der PDF an Mistral bzw. (wenn Mistral ablehnt) an Google Gemini – nur Text, nie die Datei. Im kostenlosen Mistral-Tarif darf Mistral Anfragen standardmäßig zur Verbesserung seiner Modelle nutzen (abschaltbar in der Mistral-Konsole unter „Privacy“); im kostenlosen Gemini-Tarif darf Google Eingaben zur Produktverbesserung nutzen, auch Menschen können sie lesen.\n\nEinstellungen › KI-Assistent: Anbieter, Schlüssel, Modell, Sprache, Länge."))
                .setPositiveButton(tr("Verstanden")) { _, _ -> prefs.kiNoticeShown = true; if (prefs.geminiKey.isNotBlank()) prefs.sp.edit().putBoolean("ki_notice_gemini", true).apply(); then() }
                .setNegativeButton(tr("Abbrechen"), null).show()
            return
        }
        if (prefs.kiConfirmEach) {
            lastDialog = MaterialAlertDialogBuilder(a).setTitle(tr("An die KI senden?")).setMessage(tr("Der benötigte Text der PDF wird an Mistral bzw. Gemini gesendet."))
                .setPositiveButton(tr("Senden")) { _, _ -> then() }.setNegativeButton(tr("Abbrechen"), null).show()
            return
        }
        then()
    }

    /** Text vorhanden, Schlüssel da, Hinweis gesehen, Lesemodus-Text vorbereitet → [then]. */
    fun ready(what: String, needKey: Boolean = true, then: (DocSession) -> Unit) {
        val s = a.session ?: return
        if (s.imageOnly) { info(what, tr("Diese PDF enthält keinen Text (z. B. ein Scan ohne Texterkennung). Der KI-Assistent braucht den Text der PDF.")); return }
        val go = {
            a.withReadingText(what) {
                val s2 = a.session
                if (s2 == null || s2.rd.length == 0) info(what, tr("In dieser PDF wurde kein Text gefunden."))
                else then(s2)
            }
        }
        if (needKey) withKey { notice(go) } else go()
    }

    /** Erste Textstelle der aktuell sichtbaren Seite bzw. des sichtbaren Absatzes. */
    fun currentOffset(s: DocSession): Int =
        if (a.pageMode) KiText.pageStart(s.rd, a.currentPage())
        else s.rd.paras.getOrNull(a.lm.findFirstVisibleItemPosition().coerceAtLeast(0))?.start ?: 0

    private fun pagesLabel(rd: ReflowDoc, start: Int, end: Int): String {
        val p0 = rd.pageAt(start)
        // letzte Seite: letzter Absatz im Bereich, der keine Kopf- oder Fußzeile (kleine Schrift) ist
        val p1 = rd.paras.lastOrNull { it.start < end && it.end > start && it.kind != open.pdfreader.ultimate.core.ParaKind.SMALL }?.page
            ?: rd.pageAt((end - 1).coerceAtLeast(start))
        return if (p1 > p0) "S. ${p0 + 1}–${p1 + 1}" else "S. ${p0 + 1}"
    }

    // ================================================================== Zusammenfassen

    /** Text eines Abschnitts für die Zusammenfassung (bei sehr langen Abschnitten gleichmäßig verteilte Auszüge). */
    private fun summaryText(rd: ReflowDoc, t: Target, budget: Int = 100_000): Pair<String, Boolean> =
        if (t.end - t.start <= budget) rd.text.substring(t.start, t.end).trim() to false
        else KiText.select(rd, t.start, t.end, "", budget).joinToString("\n[…]\n") { rd.text.substring(it.start, it.end).trim() } to true

    private fun summarize(rd: ReflowDoc, t: Target, len: String, cancel: AtomicBoolean, onDelta: ((String) -> Unit)?): String {
        val (text, short) = summaryText(rd, t)
        val msgs = listOf(
            KiClient.Msg("system", KiPrompts.summarySystem(prefs.kiLang, len, prefs.kiSummaryExtra)),
            KiClient.Msg("user", KiPrompts.summaryUser(t.title, pagesLabel(rd, t.start, t.end), text, short)),
        )
        return KiClient.chat(prefs.kiConfig(), msgs, temperature = 0.25, cancel = cancel, onDelta = onDelta).trim()
    }

    /** Haftnotiz am Anfang des Abschnitts (links neben der ersten Zeile, sonst oben links auf der Seite). */
    fun noteFor(s: DocSession, offset: Int, page0: Int, text: String): Shape {
        val rd = s.rd
        var page = page0
        var x = Float.NaN; var yTop = Float.NaN
        val o = offset.coerceIn(0, (rd.length - 1).coerceAtLeast(0))
        for (i in o until minOf(rd.length, o + 400)) {
            val p = rd.charPage[i]
            if (p >= 0 && !rd.text[i].isWhitespace()) {
                page = p; x = rd.charX[i] - 26f
                yTop = rd.charY[i] + 14f
                break
            }
        }
        val box = s.pageBoxes.getOrNull(page)
        if (box != null) {
            if (x.isNaN() || yTop.isNaN()) { x = box.llx + 12f; yTop = box.ury - 12f }
            x = x.coerceIn(box.llx + 2f, box.urx - 24f)
            yTop = yTop.coerceIn(box.lly + 24f, box.ury - 2f)
        } else if (x.isNaN()) { x = 12f; yTop = 780f }
        val now = System.currentTimeMillis()
        return Shape(java.util.UUID.randomUUID().toString(), ShapeKind.NOTE, page, listOf(floatArrayOf(x, yTop - 22f, x + 22f, yTop)),
            prefs.kiNoteColor, opacity = 1f, text = text, author = tr("KI (") + KiClient.label(KiClient.lastModel).substringBefore(' ').let { if (it == tr("KI")) "Mistral" else it } + ")", created = now, modified = now,
            data = ShapeData.with("", "icon" to "Note"))
    }

    private fun noteText(title: String, summary: String) =
        (if (title.isNotBlank()) tr("KI-Zusammenfassung: {1}\n\n", title) else tr("KI-Zusammenfassung\n\n")) + summary

    /** „Aktuelles Kapitel zusammenfassen“ (⋮ › KI-Assistent). */
    fun summarizeCurrent() = ready(tr("Zusammenfassen")) { s ->
        val off = currentOffset(s)
        val sec = KiText.sectionAt(s.rd, off)
        if (sec != null && sec.length > 0) { summaryDialog(Target(sec.title, sec.start, sec.end, sec.page)); return@ready }
        // keine Gliederung: aktuelle Seite, ganzes Dokument oder Gliederung erstellen
        val page = a.currentPage()
        val items = arrayOf(tr("Aktuelle Seite ({1})", page + 1), tr("Ganzes Dokument"), tr("Gliederung automatisch erstellen …"))
        lastDialog = MaterialAlertDialogBuilder(a).setTitle(tr("Kein Kapitel an dieser Stelle"))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> { val r = KiText.pageRange(s.rd, page); summaryDialog(Target(tr("Seite {1}", page + 1), r.first, r.last + 1, page)) }
                    1 -> summaryDialog(Target(s.source.baseName, 0, s.rd.length, 0))
                    else -> a.v4.org.outlineEditor(auto = true)
                }
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    /** Gliederungspunkt (Index in der Gliederung des Dokuments) zusammenfassen. */
    fun summarizeEntry(outlineIndex: Int) = ready(tr("Zusammenfassen")) { s ->
        val sec = KiText.sections(s.rd).firstOrNull { it.index == outlineIndex }
        if (sec == null || sec.length <= 0) { info(tr("Zusammenfassen"), tr("Zu diesem Gliederungspunkt gehört kein Text.")); return@ready }
        summaryDialog(Target(sec.title, sec.start, sec.end, sec.page))
    }

    /** Markierten Text zusammenfassen (Auswahlmenü). */
    fun summarizeSpan(sp: Span) = ready(tr("Zusammenfassen")) { s ->
        val st = sp.start.coerceIn(0, s.rd.length); val en = sp.end.coerceIn(st, s.rd.length)
        if (en - st < 20) { info(tr("Zusammenfassen"), tr("Bitte einen längeren Text markieren.")); return@ready }
        summaryDialog(Target("", st, en, s.rd.pageAt(st)))
    }

    /** Vorschau: Länge wählen, Ergebnis ansehen, als Notiz einfügen, kopieren oder an eine KI-App übergeben. */
    private fun summaryDialog(t: Target) {
        val s = a.session ?: return
        val rd = s.rd
        var cancel = AtomicBoolean(false)
        var result: String? = null
        val col = ui.column(24f)
        col.addView(Xo.text(a, (if (t.title.isNotBlank()) t.title + " · " else tr("Markierter Text · ")) + pagesLabel(rd, t.start, t.end), 14f, Xo.TEXT2, lines = 2))
        val chips = ChipGroup(a).apply { isSingleSelection = true; isSelectionRequired = true }
        for ((k, label) in KiPrompts.LENGTHS) chips.addView(Chip(a).apply {
            text = label; isCheckable = true; tag = k; id = View.generateViewId(); isChecked = k == prefs.kiSummaryLen
        })
        col.addView(chips)
        val body = TextView(a).apply { textSize = 16f; setTextColor(Xo.TEXT); setTextIsSelectable(true); setLineSpacing(0f, 1.15f) }
        val status = Xo.text(a, "", 13f, Xo.TEXT2, lines = 3)
        val maxH = (a.resources.displayMetrics.heightPixels * 0.45f).toInt()
        val sc = object : ScrollView(a) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
        }.apply { addView(body); isVerticalScrollBarEnabled = true; minimumHeight = dp(96f) }
        col.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
        col.addView(status)
        val d = MaterialAlertDialogBuilder(a).setTitle(tr("Zusammenfassung")).setView(col)
            .setPositiveButton(tr("Notiz einfügen"), null).setNegativeButton(tr("Schließen"), null).setNeutralButton(tr("Mehr …"), null).show()
        lastDialog = d
        val ok = d.getButton(AlertDialog.BUTTON_POSITIVE)
        fun run() {
            cancel.set(true)
            val c = AtomicBoolean(false); cancel = c
            result = null; ok.isEnabled = false
            body.text = ""; status.text = tr("Die KI fasst zusammen …")
            val len = prefs.kiSummaryLen
            a.lifecycleScope.launch {
                try {
                    val r = withContext(Dispatchers.IO) { summarize(rd, t, len, c) { part -> a.runOnUiThread { if (!c.get()) body.text = part } } }
                    if (c.get()) return@launch
                    result = r; lastSummary = r
                    body.text = r; status.text = tr("Fertig · ") + answeredBy()
                    ok.isEnabled = true
                    switchToast()
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (!c.get()) { status.text = tr("Fehler: {1}", e.message); DebugLog.w("KI-Zusammenfassung: $e") }
                }
            }
        }
        chips.setOnCheckedStateChangeListener { g, ids ->
            val k = ids.firstOrNull()?.let { g.findViewById<Chip>(it)?.tag as? String } ?: return@setOnCheckedStateChangeListener
            if (k != prefs.kiSummaryLen) { prefs.kiSummaryLen = k; run() }
        }
        ok.setOnClickListener {
            val r = result ?: return@setOnClickListener
            val sess = a.session ?: return@setOnClickListener
            val note = noteFor(sess, t.start, t.page, noteText(t.title, r))
            sess.addShape(note)
            DebugLog.i("KI-Zusammenfassung als Notiz auf S. ${note.page + 1}")
            d.dismiss()
            Snackbar.make(anchor(), tr("Notiz auf Seite {1} eingefügt", note.page + 1), 3500).setAction(tr("Anzeigen")) { a.goToPage(note.page) }.show()
        }
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { v ->
            val pm = androidx.appcompat.widget.PopupMenu(a, v)
            pm.menu.add(0, 0, 0, tr("Neu erzeugen"))
            pm.menu.add(0, 1, 1, tr("Kopieren"))
            pm.menu.add(0, 2, 2, tr("An ChatGPT übergeben"))
            pm.menu.add(0, 3, 3, tr("An Claude übergeben"))
            pm.menu.add(0, 4, 4, tr("An Gemini übergeben"))
            pm.setOnMenuItemClickListener { mi ->
                when (mi.itemId) {
                    0 -> run()
                    1 -> result?.let { copy(it); Toast.makeText(a, tr("Kopiert"), Toast.LENGTH_SHORT).show() }
                    else -> {
                        val app = listOf(TextActions.AiApp.CHATGPT_APP, TextActions.AiApp.CLAUDE_APP, TextActions.AiApp.GEMINI_APP)[mi.itemId - 2]
                        val (txt, _) = summaryText(rd, t, 150_000)
                        handoff(app, KiPrompts.summarySystem(prefs.kiLang, prefs.kiSummaryLen, prefs.kiSummaryExtra) + "\n\n" +
                            KiPrompts.summaryUser(t.title, pagesLabel(rd, t.start, t.end), txt, false))
                    }
                }
                true
            }
            pm.show()
        }
        d.setOnDismissListener { cancel.set(true) }
        run()
    }

    /** „Kapitel zusammenfassen …“: Ebene wählen, dann alle Punkte dieser Ebene als Notizen. */
    fun summarizeAllDialog() = ready(tr("Kapitel zusammenfassen")) { s ->
        val secs = KiText.sections(s.rd)
        if (secs.isEmpty()) {
            lastDialog = MaterialAlertDialogBuilder(a).setTitle(tr("Keine Gliederung"))
                .setMessage(tr("Zum Zusammenfassen aller Kapitel braucht die PDF eine Gliederung. Soll sie automatisch erstellt werden?"))
                .setPositiveButton(tr("Gliederung erstellen")) { _, _ -> a.v4.org.outlineEditor(auto = true) }
                .setNegativeButton(tr("Abbrechen"), null).show()
            return@ready
        }
        val levels = secs.map { it.level }.distinct().sorted().take(3)
        val counts = levels.associateWith { lv -> secs.count { it.level == lv } }
        val def = levels.firstOrNull { (counts[it] ?: 0) >= 2 } ?: levels.first()
        val col = ui.column(24f)
        col.addView(ui.hint(tr("Je Gliederungspunkt entsteht eine Haftnotiz am Anfang des Abschnitts. Alle Notizen lassen sich mit einem „Rückgängig“ wieder entfernen.")))
        val rg = RadioGroup(a)
        for ((i, lv) in levels.withIndex()) rg.addView(RadioButton(a).apply {
            id = 1000 + lv; text = tr("Ebene {1} ({2} {3})", i + 1, counts[lv], if (counts[lv] == 1) tr("Punkt") else tr("Punkte")); isChecked = lv == def
        })
        col.addView(rg)
        col.addView(ui.label(tr("Länge")))
        val rl = RadioGroup(a).apply { orientation = RadioGroup.HORIZONTAL }
        for ((k, label) in KiPrompts.LENGTHS) rl.addView(RadioButton(a).apply { id = View.generateViewId(); text = label; tag = k; isChecked = k == prefs.kiSummaryLen })
        col.addView(rl)
        lastDialog = MaterialAlertDialogBuilder(a).setTitle(tr("Kapitel zusammenfassen")).setView(ui.scroll(col))
            .setPositiveButton(tr("Starten")) { _, _ ->
                val lv = rg.checkedRadioButtonId - 1000
                rl.findViewById<RadioButton>(rl.checkedRadioButtonId)?.tag?.let { prefs.kiSummaryLen = it as String }
                summarizeSections(secs.filter { it.level == lv && it.length > 0 })
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    /** Mehrere Abschnitte nacheinander zusammenfassen; Ergebnis in einem Schritt als Notizen (einmal „Rückgängig“). */
    fun summarizeSections(list: List<KiText.Section>) {
        val s = a.session ?: return
        if (list.isEmpty()) return
        val rd = s.rd
        val c = AtomicBoolean(false)
        val col = ui.column(24f)
        val msg = Xo.text(a, tr("Kapitel 1 von {1} …", list.size), 15f, Xo.TEXT, lines = 3)
        val bar = LinearProgressIndicator(a).apply { max = list.size; progress = 0; isIndeterminate = false }
        col.addView(msg); col.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) })
        val d = MaterialAlertDialogBuilder(a).setTitle(tr("Kapitel werden zusammengefasst")).setView(col).setCancelable(false)
            .setNegativeButton(tr("Abbrechen")) { _, _ -> c.set(true) }.show()
        lastDialog = d
        val len = prefs.kiSummaryLen
        a.lifecycleScope.launch {
            val notes = ArrayList<Shape>()
            var error: String? = null
            for ((i, sec) in list.withIndex()) {
                if (c.get()) break
                msg.text = tr("Kapitel {1} von {2}: {3}", i + 1, list.size, sec.title.take(80))
                bar.progress = i
                try {
                    val t = Target(sec.title, sec.start, sec.end, sec.page)
                    val r = withContext(Dispatchers.IO) { summarize(rd, t, len, c, null) }
                    if (c.get()) break
                    a.session?.takeIf { it === s }?.let { notes.add(noteFor(it, sec.start, sec.page, noteText(sec.title, r))) }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (!c.get()) { error = e.message; DebugLog.w("KI-Zusammenfassung ${sec.title}: $e") }
                    break
                }
            }
            if (d.isShowing) d.dismiss()
            if (a.session === s && notes.isNotEmpty()) s.addShapes(notes)
            switchToast()
            lastSummary = notes.lastOrNull()?.text
            val text = when {
                error != null -> tr("Abgebrochen: {1} – {2} von {3} Notizen eingefügt", error, notes.size, list.size)
                c.get() -> tr("Abgebrochen – {1} von {2} Notizen eingefügt", notes.size, list.size)
                else -> tr("{1} {2} eingefügt", notes.size, if (notes.size == 1) tr("Notiz") else tr("Notizen"))
            }
            lastInfo = text
            val sb = Snackbar.make(anchor(), text, 6000)
            if (notes.isNotEmpty()) sb.setAction(tr("Rückgängig")) { a.session?.takeIf { it === s }?.undo() }
            sb.show()
        }
    }

    // ================================================================== Gliederung automatisch

    /**
     * Optionen wählen (mit/ohne KI, Ebenen, Umgang mit vorhandener Gliederung), erkennen und das Ergebnis an [done]
     * übergeben (Knoten, Modus, Meldung). [existing] = Zahl der vorhandenen Gliederungspunkte.
     */
    fun autoOutline(existing: Int, done: (MutableList<PageOps.ONode>, AutoOutline.Mode, String) -> Unit) {
        val s = a.session ?: return
        if (s.imageOnly) { info(tr("Gliederung automatisch erstellen"), tr("Diese PDF enthält keinen Text (z. B. ein Scan ohne Texterkennung).")); return }
        val col = ui.column(24f)
        col.addView(ui.label(tr("Erkennung")))
        val src = RadioGroup(a)
        val local = RadioButton(a).apply { id = View.generateViewId(); text = tr("Nur auf dem Gerät – schnell, es wird nichts gesendet") }
        val withKi = RadioButton(a).apply { id = View.generateViewId(); text = tr("Mit KI verfeinern (Mistral/Gemini) – genauer; gesendet werden nur die erkannten Überschriftenzeilen") }
        src.addView(local); src.addView(withKi)
        (if (prefs.kiOutlineAi) withKi else local).isChecked = true
        col.addView(src)
        col.addView(ui.label(tr("Ebenen")))
        val depth = RadioGroup(a).apply { orientation = RadioGroup.HORIZONTAL }
        for (n in 1..3) depth.addView(RadioButton(a).apply { id = 2000 + n; text = "$n"; isChecked = n == prefs.kiOutlineDepth })
        col.addView(depth)
        var modeGroup: RadioGroup? = null
        if (existing > 0) {
            col.addView(ui.label(tr("Vorhandene Gliederung ({1} {2})", existing, if (existing == 1) tr("Punkt") else tr("Punkte"))))
            modeGroup = RadioGroup(a).apply {
                addView(RadioButton(a).apply { id = 3000; text = tr("Nur Lücken füllen (Seiten ohne Gliederungspunkt)"); isChecked = true })
                addView(RadioButton(a).apply { id = 3001; text = tr("Ersetzen") })
                addView(RadioButton(a).apply { id = 3002; text = tr("Anhängen") })
            }
            col.addView(modeGroup)
        }
        col.addView(ui.hint(tr("Das Ergebnis erscheint als Entwurf im Gliederungseditor. Prüfen, bei Bedarf bearbeiten, dann „Fertig“.")))
        lastDialog = MaterialAlertDialogBuilder(a).setTitle(tr("Gliederung automatisch erstellen")).setView(ui.scroll(col))
            .setPositiveButton(tr("Erstellen")) { _, _ ->
                val useKi = withKi.isChecked
                val dp = (depth.checkedRadioButtonId - 2000).coerceIn(1, 3)
                prefs.sp.edit().putBoolean("ki_outline_ai", useKi).putString("ki_outline_depth", dp.toString()).apply()
                val mode = when (modeGroup?.checkedRadioButtonId) { 3001 -> AutoOutline.Mode.REPLACE; 3002 -> AutoOutline.Mode.APPEND; null -> AutoOutline.Mode.REPLACE; else -> AutoOutline.Mode.GAPS }
                runAutoOutline(useKi, dp, mode, done)
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    fun runAutoOutline(useKi: Boolean, depth: Int, mode: AutoOutline.Mode, done: (MutableList<PageOps.ONode>, AutoOutline.Mode, String) -> Unit) {
        val go: (DocSession) -> Unit = { s ->
            val rd = s.rd
            val c = AtomicBoolean(false)
            val msg = Xo.text(a, tr("Überschriften werden erkannt …"), 15f, Xo.TEXT, lines = 3)
            val prog = MaterialAlertDialogBuilder(a).setTitle(tr("Gliederung automatisch erstellen"))
                .setView(ui.column(24f).apply { addView(msg); addView(LinearProgressIndicator(a).apply { isIndeterminate = true },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) }) })
                .setCancelable(false).setNegativeButton(tr("Abbrechen")) { _, _ -> c.set(true) }.show()
            lastDialog = prog
            a.lifecycleScope.launch {
                val all = withContext(Dispatchers.Default) { AutoOutline.candidates(rd) }
                val base = withContext(Dispatchers.Default) { AutoOutline.levels(all, depth) }
                if (c.get()) return@launch
                if (base.isEmpty()) {
                    if (prog.isShowing) prog.dismiss()
                    info(tr("Gliederung automatisch erstellen"), tr("Es wurden keine Überschriften erkannt (keine größere oder fette Schrift, keine Nummerierung). Einträge lassen sich im Gliederungseditor mit „Hinzufügen“ von Hand anlegen."))
                    return@launch
                }
                var result = base
                var note = tr("{1} {2} erkannt (ohne KI)", base.size, if (base.size == 1) tr("Eintrag") else tr("Einträge"))
                if (useKi) {
                    val (lines, sent) = AutoOutline.prompt(all)
                    msg.text = tr("Die KI ordnet {1} mögliche Überschriften …", sent.size)
                    try {
                        val json = withContext(Dispatchers.IO) {
                            KiClient.chat(prefs.kiConfig(), listOf(KiClient.Msg("system", AutoOutline.systemPrompt(depth)), KiClient.Msg("user", lines)),
                                json = true, temperature = 0.1, cancel = c)
                        }
                        if (c.get()) return@launch
                        val applied = AutoOutline.applyKi(sent, json, depth)
                        if (applied != null && applied.isNotEmpty()) { result = applied; note = tr("{1} {2} (mit KI geordnet)", applied.size, if (applied.size == 1) tr("Eintrag") else tr("Einträge")); switchToast() }
                        else note = tr("Die KI-Antwort war nicht verwendbar – Ergebnis ohne KI ({1} Einträge)", base.size)
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        if (c.get()) return@launch
                        note = tr("KI nicht erreichbar ({1}) – Ergebnis ohne KI ({2} Einträge)", e.message, base.size)
                        DebugLog.w("KI-Gliederung: $e")
                    }
                }
                if (prog.isShowing) prog.dismiss()
                if (c.get() || a.session !== s) return@launch
                lastOutlineNote = note
                DebugLog.i("Gliederung automatisch: $note")
                done(AutoOutline.toNodes(AutoOutline.entries(result)), mode, note)
            }
        }
        ready(tr("Gliederung automatisch erstellen"), needKey = useKi, then = go)
    }

    // ================================================================== Fragen an das Dokument

    data class Scope(val kind: Kind, val label: String, val start: Int, val end: Int) {
        enum class Kind { DOC, CHAPTER, PAGE, SELECTION }
    }

    fun scopes(s: DocSession, selection: Span?): List<Scope> {
        val rd = s.rd
        val out = ArrayList<Scope>()
        out.add(Scope(Scope.Kind.DOC, tr("Ganzes Dokument"), 0, rd.length))
        KiText.sectionAt(rd, currentOffset(s))?.takeIf { it.length > 0 }?.let { out.add(Scope(Scope.Kind.CHAPTER, tr("Kapitel: {1}", it.title.take(60)), it.start, it.end)) }
        val page = a.currentPage()
        KiText.pageRange(rd, page).takeIf { !it.isEmpty() }?.let { out.add(Scope(Scope.Kind.PAGE, tr("Seite {1}", page + 1), it.first, it.last + 1)) }
        if (selection != null && selection.end > selection.start) out.add(Scope(Scope.Kind.SELECTION, tr("Markierter Text"), selection.start, selection.end))
        return out
    }

    /** Chat-Leiste öffnen ([span] = markierter Text als Bereich, [outlineIndex] = Kapitel aus der Gliederung). */
    fun openPanel(span: Span? = null, outlineIndex: Int? = null) = ready(tr("Fragen an das Dokument")) { s ->
        val list = scopes(s, span)
        val start = when {
            span != null -> list.last()
            outlineIndex != null -> KiText.sections(s.rd).firstOrNull { it.index == outlineIndex }?.let { Scope(Scope.Kind.CHAPTER, tr("Kapitel: {1}", it.title.take(60)), it.start, it.end) } ?: list.first()
            else -> list.first()
        }
        panel?.close()
        panel = KiAskPanel(a, this, s, start, span).also { it.show() }
    }

    // ================================================================== Übergabe, Hilfen

    fun copy(text: String) =
        (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(tr("KI"), text))

    /** Text an ChatGPT, Claude oder Gemini übergeben (eigene App des Nutzers; liegt zusätzlich in der Zwischenablage). */
    fun handoff(app: TextActions.AiApp, text: String) {
        val t = if (text.length > 180_000) text.take(180_000) + "\n[…]" else text
        copy(t)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t)
        DebugLog.i("KI-Übergabe an ${app.label}: ${t.length} Zeichen")
        try {
            a.startActivity(Intent(send).setPackage(app.pkg))
            Toast.makeText(a, tr("An {1} übergeben – der Text liegt auch in der Zwischenablage.", app.label), Toast.LENGTH_LONG).show()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(a, tr("{1}-App nicht gefunden – der Text liegt in der Zwischenablage.", app.label), Toast.LENGTH_LONG).show()
            try { a.startActivity(Intent.createChooser(send, tr("Übergeben an"))) } catch (_: Exception) {}
        }
    }

    fun anchor(): View = if (a.pageMode) a.pages else a.reader

    /** Zu einer Seite springen; passt ein Satz der Seite zur Aussage, leuchtet er kurz auf. */
    fun jump(page: Int, claim: String) {
        val s = a.session ?: return
        val r = KiText.bestSentence(s.rd, page, claim)
        if (r == null) { a.goToPage(page); return }
        val sp = Span(r.first, r.last + 1)
        if (a.pageMode) {
            a.scrollToOffset(r.first)
            a.pages.currentHit = sp
            a.pages.postDelayed({ if (a.pages.currentHit == sp) a.pages.currentHit = null }, 1800)
        } else a.scrollToOffset(r.first, sp to 0x88FFD54F.toInt())
    }

    /** Minimales Markdown der Antworten (**fett**, # Überschrift) in Formatierung umwandeln; Seitenbelege anklickbar. */
    fun render(answer: String, pageCount: Int, onCite: (Int, String) -> Unit): CharSequence {
        val sb = SpannableStringBuilder()
        val bold = ArrayList<IntRange>()
        for ((li, raw) in answer.lines().withIndex()) {
            if (li > 0) sb.append('\n')
            var line = raw
            val heading = Regex("^#{1,6}\\s+").find(line)
            if (heading != null) line = line.substring(heading.range.last + 1)
            if (line.startsWith("- ") || line.startsWith("* ")) line = "• " + line.substring(2)
            val base = sb.length
            if (heading != null) bold.add(base until base + line.replace("**", "").length)
            var i = 0
            while (i < line.length) {
                val k = line.indexOf("**", i)
                if (k < 0) { sb.append(line.substring(i)); break }
                val e = line.indexOf("**", k + 2)
                if (e < 0) { sb.append(line.substring(i)); break }
                sb.append(line.substring(i, k))
                val bs = sb.length
                sb.append(line.substring(k + 2, e))
                bold.add(bs until sb.length)
                i = e + 2
            }
        }
        for (r in bold) if (!r.isEmpty()) sb.setSpan(StyleSpan(Typeface.BOLD), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val plain = sb.toString()
        for (c in KiText.cites(plain, pageCount)) {
            val claim = KiText.claimBefore(plain, c.start)
            sb.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) = onCite(c.pages.first(), claim)
                override fun updateDrawState(ds: TextPaint) { ds.color = Xo.ACCENT; ds.isUnderlineText = false }
            }, c.start, c.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }
}

/**
 * V46: Chat-Leiste „Fragen an das Dokument“ über der unteren Bildschirmhälfte. Die PDF bleibt darüber sichtbar und
 * bedienbar. Verlauf je Dokument (App-Speicher), Seitenbelege anklickbar, Antwort als Notiz speichern oder übergeben.
 */
internal class KiAskPanel(
    private val a: ReaderActivity,
    private val ki: KiAssist,
    private val s: DocSession,
    initial: KiAssist.Scope,
    private val selection: Span?,
) {
    private val ui = UiKit(a)
    private fun dp(v: Float) = ui.dp(v)
    private var scope = initial
    /** Wurzel des Lesers: berücksichtigt System-Leisten und Tastatur (Innenabstand), anders als android.R.id.content. */
    private val content: ViewGroup = a.findViewById(open.pdfreader.ultimate.R.id.root)
    val root = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(0xFF1B1A1F.toInt()); cornerRadii = floatArrayOf(dp(16f).toFloat(), dp(16f).toFloat(), dp(16f).toFloat(), dp(16f).toFloat(), 0f, 0f, 0f, 0f)
            setStroke(dp(1f), 0xFF3A393E.toInt())
        }
        elevation = dp(16f).toFloat()
        isClickable = true
    }
    private val messages = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12f), dp(4f), dp(12f), dp(8f)) }
    private val scroll = ScrollView(a).apply { addView(messages); isFillViewport = true }
    val input = ui.edit("", tr("Frage zum Dokument …"), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES).apply {
        maxLines = 4; setTextColor(Xo.TEXT); setHintTextColor(Xo.TEXT2); textSize = 16f
        background = android.graphics.drawable.GradientDrawable().apply { setColor(Xo.SURFACE); cornerRadius = dp(20f).toFloat() }
        setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
    }
    private val scopeBtn = Xo.text(a, "", 14f, Xo.ACCENT).apply {
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, LineIcon(a, Ic.CHEV_DOWN, Xo.ACCENT, 18f), null)
        compoundDrawablePadding = dp(4f); background = Xo.ripple(a); setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val sendBtn: View
    private val stopBtn: View
    private var cancel: AtomicBoolean? = null
    private var busy = false
    private var tall = false
    data class Turn(val role: String, val text: String, val scope: String)
    val turns = ArrayList<Turn>()
    private val back = object : androidx.activity.OnBackPressedCallback(true) { override fun handleOnBackPressed() = close() }
    private val relayout = android.view.ViewTreeObserver.OnGlobalLayoutListener { fit() }
    /** Für Tests: letzte vollständige Antwort. */
    var lastAnswer: String? = null
        private set

    init {
        // Griff (antippen: halbe/fast volle Höhe)
        root.addView(FrameLayout(a).apply {
            addView(View(a).apply { background = android.graphics.drawable.GradientDrawable().apply { setColor(Xo.DIM); cornerRadius = dp(3f).toFloat() } },
                FrameLayout.LayoutParams(dp(40f), dp(4f), Gravity.CENTER))
            setOnClickListener { tall = !tall; fit() }
            contentDescription = tr("Höhe ändern")
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(18f)))
        root.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12f), 0, dp(4f), 0)
            addView(icon(LineIcon(a, Ic.KI_ASK, Xo.ACCENT, 22f)), LinearLayout.LayoutParams(dp(28f), dp(28f)))
            addView(Xo.text(a, tr("Dokument fragen"), 17f).apply { setPadding(dp(8f), 0, dp(4f), 0) })
            addView(scopeBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Xo.iconButton(a, LineIcon(a, Ic.MORE, Xo.TEXT, 22f), tr("Mehr"), 44f) { v -> more(v) })
            addView(Xo.iconButton(a, LineIcon(a, Ic.CLOSE, Xo.TEXT, 22f), tr("Schließen"), 44f) { close() })
        })
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        sendBtn = Xo.iconButton(a, LineIcon(a, Ic.SEND, Xo.ACCENT, 24f), tr("Senden"), 48f) { submit() }
        stopBtn = Xo.iconButton(a, LineIcon(a, Ic.CLOSE, Xo.RED, 22f), tr("Abbrechen"), 48f) { cancel?.set(true) }.apply { visibility = View.GONE }
        root.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12f), dp(4f), dp(6f), dp(10f))
            addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(sendBtn); addView(stopBtn)
        })
        input.setOnEditorActionListener { _, _, _ -> submit(); true }
        scopeBtn.setOnClickListener { v -> chooseScope(v) }
        updateScope()
    }

    private fun icon(d: android.graphics.drawable.Drawable) = android.widget.ImageView(a).apply { setImageDrawable(d) }

    fun show() {
        content.addView(root, androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360f)).apply { gravity = Gravity.BOTTOM })
        content.viewTreeObserver.addOnGlobalLayoutListener(relayout)
        a.onBackPressedDispatcher.addCallback(a, back)
        load()
        render()
        fit()
        DebugLog.i("KI: Fragen-Leiste geöffnet (${scope.label})")
    }

    private fun fit() {
        // verfügbare Höhe ohne Statusleiste, Navigationsleiste und Tastatur (Innenabstand der Leser-Wurzel)
        val h = (content.height - content.paddingTop - content.paddingBottom).takeIf { it > 0 } ?: a.resources.displayMetrics.heightPixels
        val want = (h * (if (tall) 0.88f else 0.55f)).toInt().coerceAtLeast(dp(220f).coerceAtMost(h)).coerceAtMost(h)
        val lp = root.layoutParams ?: return
        if (lp.height != want) { lp.height = want; root.layoutParams = lp }
    }

    fun close() {
        cancel?.set(true)
        content.viewTreeObserver.removeOnGlobalLayoutListener(relayout)
        (root.parent as? ViewGroup)?.removeView(root)
        back.remove()
        if (ki.panel === this) ki.panel = null
        val imm = a.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(input.windowToken, 0)
    }

    val isShowing get() = root.parent != null

    private fun updateScope() { scopeBtn.text = scope.label }

    private fun chooseScope(v: View) {
        val list = ki.scopes(s, selection)
        val pm = androidx.appcompat.widget.PopupMenu(a, v)
        list.forEachIndexed { i, sc -> pm.menu.add(0, i, i, (if (sc.kind == scope.kind && sc.start == scope.start) "✓ " else "") + sc.label) }
        pm.setOnMenuItemClickListener { scope = list[it.itemId]; updateScope(); true }
        pm.show()
    }

    private fun more(v: View) {
        val pm = androidx.appcompat.widget.PopupMenu(a, v)
        pm.menu.add(0, 0, 0, tr("An ChatGPT übergeben"))
        pm.menu.add(0, 1, 1, tr("An Claude übergeben"))
        pm.menu.add(0, 2, 2, tr("An Gemini übergeben"))
        pm.menu.add(0, 3, 3, tr("Verlauf dieses Dokuments löschen"))
        pm.menu.add(0, 4, 4, tr("Einstellungen KI-Assistent …"))
        pm.setOnMenuItemClickListener { mi ->
            when (mi.itemId) {
                0, 1, 2 -> {
                    val q = input.text.toString().trim().ifBlank { turns.lastOrNull { it.role == "user" }?.text.orEmpty() }
                    val (ex, _) = excerpts(s.rd, q, "")
                    ki.handoff(listOf(TextActions.AiApp.CHATGPT_APP, TextActions.AiApp.CLAUDE_APP, TextActions.AiApp.GEMINI_APP)[mi.itemId],
                        KiPrompts.handoff(s.source.name, q, ex))
                }
                3 -> { turns.clear(); save(); render() }
                else -> a.startActivity(Intent(a, SettingsActivity::class.java).putExtra("screen", "s_ki"))
            }
            true
        }
        pm.show()
    }

    // ------------------------------------------------------------------ Verlauf

    private fun file(): java.io.File {
        val id = (s.key.ifBlank { s.source.name }).let { k ->
            java.security.MessageDigest.getInstance("SHA-1").digest(k.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
        }
        return java.io.File(java.io.File(a.filesDir, "ki"), "$id.json")
    }

    private fun load() {
        turns.clear()
        try {
            val f = file()
            if (!f.exists()) return
            val arr = org.json.JSONObject(f.readText()).optJSONArray("turns") ?: return
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { turns.add(Turn(it.optString("role"), it.optString("text"), it.optString("scope"))) }
        } catch (e: Exception) { DebugLog.w("KI-Verlauf lesen: $e") }
    }

    private fun save() {
        try {
            val f = file()
            if (turns.isEmpty()) { f.delete(); return }
            f.parentFile?.mkdirs()
            val arr = org.json.JSONArray()
            for (t in turns.takeLast(60)) arr.put(org.json.JSONObject().put("role", t.role).put("text", t.text).put("scope", t.scope))
            f.writeText(org.json.JSONObject().put("doc", s.source.name).put("turns", arr).toString())
        } catch (e: Exception) { DebugLog.w("KI-Verlauf speichern: $e") }
    }

    // ------------------------------------------------------------------ Darstellung

    private fun bubble(t: Turn): View {
        val user = t.role == "user"
        val tv = TextView(a).apply {
            textSize = 15.5f; setTextColor(Xo.TEXT); setLineSpacing(0f, 1.12f)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(if (user) 0xFF0E4A5C.toInt() else Xo.SURFACE); cornerRadius = dp(14f).toFloat() }
            if (user) text = t.text else {
                text = ki.render(t.text, s.pageBoxes.size) { p, claim -> ki.jump(p, claim) }
                movementMethod = LinkMovementMethod.getInstance()
            }
            setOnLongClickListener { v -> turnMenu(v, t); true }
        }
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (user) Gravity.END else Gravity.START
            setPadding(if (user) dp(40f) else 0, dp(4f), if (user) 0 else dp(24f), dp(4f))
            addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (user && t.scope.isNotBlank()) addView(Xo.text(a, t.scope, 11.5f, Xo.TEXT2).apply { setPadding(0, dp(2f), dp(6f), 0); gravity = Gravity.END },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun turnMenu(v: View, t: Turn) {
        val pm = androidx.appcompat.widget.PopupMenu(a, v)
        pm.menu.add(0, 0, 0, tr("Kopieren"))
        if (t.role != "user") pm.menu.add(0, 1, 1, tr("Als Notiz speichern"))
        pm.setOnMenuItemClickListener {
            if (it.itemId == 0) { ki.copy(t.text); Toast.makeText(a, tr("Kopiert"), Toast.LENGTH_SHORT).show() } else saveAsNote(t)
            true
        }
        pm.show()
    }

    /** Antwort (mit Frage) als Haftnotiz: auf der ersten belegten Seite, sonst auf der aktuellen Seite. */
    fun saveAsNote(t: Turn) {
        val idx = turns.indexOf(t)
        val q = turns.subList(0, idx.coerceAtLeast(0)).lastOrNull { it.role == "user" }?.text.orEmpty()
        val page = KiText.cites(t.text, s.pageBoxes.size).firstOrNull()?.pages?.firstOrNull() ?: a.currentPage()
        val text = (if (q.isNotBlank()) tr("Frage: {1}\n\n", q) else "") + tr("Antwort (KI): ") + t.text
        val sh = ki.noteFor(s, KiText.pageStart(s.rd, page), page, text)
        s.addShape(sh)
        Toast.makeText(a, tr("Notiz auf Seite {1} gespeichert", sh.page + 1), Toast.LENGTH_SHORT).show()
    }

    private fun render() {
        messages.removeAllViews()
        if (turns.isEmpty()) {
            messages.addView(Xo.text(a, tr("Stelle eine Frage zum Inhalt. Die Antwort nennt die Seiten ([S. 12]) – antippen springt dorthin."), 14f, Xo.TEXT2, lines = 4)
                .apply { setPadding(dp(4f), dp(8f), dp(4f), dp(8f)) })
            for (ex in listOf(tr("Worum geht es hier?"), tr("Fasse die wichtigsten Punkte zusammen."), tr("Welche Begriffe werden erklärt?"))) {
                messages.addView(Xo.text(a, ex, 14.5f, Xo.ACCENT).apply {
                    setPadding(dp(12f), dp(8f), dp(12f), dp(8f)); background = Xo.ripple(a)
                    setOnClickListener { input.setText(ex); submit() }
                })
            }
        } else for (t in turns) messages.addView(bubble(t))
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun setBusy(b: Boolean) {
        busy = b
        sendBtn.visibility = if (b) View.GONE else View.VISIBLE
        stopBtn.visibility = if (b) View.VISIBLE else View.GONE
        input.isEnabled = !b
    }

    // ------------------------------------------------------------------ Fragen

    /** Auszüge für die Frage: ganzer Bereich bis 120 000 Zeichen, sonst die passendsten Stellen (60 000 Zeichen). */
    fun excerpts(rd: ReflowDoc, q: String, prev: String = "", sc: KiAssist.Scope = scope): Pair<String, Boolean> {
        val st = sc.start.coerceIn(0, rd.length); val en = sc.end.coerceIn(st, rd.length)
        if (en - st <= FULL_TEXT) return KiText.marked(rd, st, en) to false
        return KiText.markedChunks(rd, KiText.select(rd, st, en, "$q $q $prev", EXCERPTS)) to true
    }

    companion object {
        /** Bis zu dieser Länge geht der ganze Bereich mit (etwa 35 000 Tokens), darüber nur passende Stellen. */
        const val FULL_TEXT = 120_000
        const val EXCERPTS = 60_000
    }

    fun submit() {
        if (busy) return
        val q = input.text.toString().trim()
        if (q.isEmpty()) return
        input.setText("")
        ask(q)
    }

    fun ask(q: String) {
        val rd = s.rd
        val prefs = a.prefs
        val history = turns.takeLast(8).map { KiClient.Msg(if (it.role == "user") "user" else "assistant", it.text.take(3000)) }
        val prev = turns.lastOrNull { it.role == "user" }?.text.orEmpty()
        turns.add(Turn("user", q, scope.label))
        render()
        val answerView = TextView(a).apply {
            textSize = 15.5f; setTextColor(Xo.TEXT2); setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Xo.SURFACE); cornerRadius = dp(14f).toFloat() }
            text = tr("Die KI liest mit …")
        }
        messages.addView(LinearLayout(a).apply { setPadding(0, dp(4f), dp(24f), dp(4f)); addView(answerView) })
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        val c = AtomicBoolean(false); cancel = c
        setBusy(true)
        val sc = scope
        a.lifecycleScope.launch {
            try {
                val answer = withContext(Dispatchers.IO) {
                    val (ex, partial) = excerpts(rd, q, prev, sc)
                    val sys = KiPrompts.askSystem(s.source.name, sc.label, prefs.kiLang,
                        if (sc.kind == KiAssist.Scope.Kind.DOC) KiPrompts.outlineText(rd) else "", ex, partial)
                    KiClient.chat(prefs.kiConfig(), listOf(KiClient.Msg("system", sys)) + history + KiClient.Msg("user", q),
                        temperature = 0.2, cancel = c) { part -> a.runOnUiThread { if (!c.get()) { answerView.setTextColor(Xo.TEXT); answerView.text = part; scroll.fullScroll(View.FOCUS_DOWN) } } }
                }
                if (c.get()) return@launch
                lastAnswer = answer
                ki.switchToast()
                turns.add(Turn("assistant", answer, sc.label))
                save()
                render()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                answerView.setTextColor(Xo.RED)
                answerView.text = if (c.get()) tr("Abgebrochen.") else tr("Fehler: {1}", e.message)
                DebugLog.w("KI-Frage: $e")
                // Frage bleibt im Verlauf nicht hängen, damit sie erneut gestellt werden kann
                turns.removeLastOrNull()
                input.setText(q)
            } finally {
                if (cancel === c) cancel = null
                setBusy(false)
            }
        }
    }
}
