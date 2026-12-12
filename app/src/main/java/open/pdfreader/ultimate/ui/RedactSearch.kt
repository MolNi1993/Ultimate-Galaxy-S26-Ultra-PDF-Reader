package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.graphics.Color
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.widget.PopupMenu
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.Geometry
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.io.DebugLog

/**
 * V38 (Video 3): „Schwärzung durch Suche“ wie Xodo – Suchbegriff eingeben, Treffer mit Kapitel, Seite und Ausschnitt
 * (Fundstelle hervorgehoben) einzeln oder mit „Alle auswählen“ ankreuzen, REDAKTION MARKIEREN merkt sie zum Schwärzen
 * vor. ⋮: Groß-/Kleinschreibung beachten, nur ganze Wörter. Endgültig schwärzt „ANWENDEN“ in der Leiste.
 */
internal class RedactSearch(private val a: ReaderActivity) {
    data class Hit(val span: Span, val page: Int, val chapter: String, val snippet: CharSequence)

    private val d = a.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()
    private var matchCase = false
    private var wholeWords = false
    private var hits: List<Hit> = emptyList()
    private val checked = HashSet<Int>()
    private lateinit var list: LinearLayout
    private lateinit var all: CheckBox
    private lateinit var count: TextView
    private lateinit var mark: TextView
    private lateinit var field: EditText

    companion object {
        var last: RedactSearch? = null
            private set
        var lastDialog: AppCompatDialog? = null
            private set

        /** Fundstellen im Text der PDF (ohne eingefügte Zeichen); [wholeWords] = an Wortgrenzen. */
        fun find(text: String, charPage: IntArray, q: String, matchCase: Boolean, wholeWords: Boolean, limit: Int = 2000): List<Span> {
            if (q.isBlank()) return emptyList()
            val out = ArrayList<Span>()
            var i = 0
            while (out.size < limit) {
                val k = text.indexOf(q, i, ignoreCase = !matchCase)
                if (k < 0) break
                val e = k + q.length
                val okWords = !wholeWords || ((k == 0 || !text[k - 1].isLetterOrDigit()) && (e >= text.length || !text[e].isLetterOrDigit()))
                if (okWords && (k until e).any { charPage.getOrElse(it) { -1 } >= 0 }) out.add(Span(k, e))
                i = k + 1
            }
            return out
        }
    }

    fun show(initial: String = "") {
        val s = a.session ?: return
        last = this
        val dlg = AppCompatDialog(a, R.style.Theme_PdfReader)
        lastDialog = dlg
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Xo.BG); fitsSystemWindows = true }
        // Kopf: Titel links, ✕ rechts
        col.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(60f); setPadding(dp(16f), 0, dp(4f), 0)
            addView(Xo.text(a, Tool.REDACT_SEARCH.label, 20f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Xo.iconButton(a, LineIcon(a, Ic.CLOSE, Xo.TEXT), tr("Schließen"), 48f) { dlg.dismiss() })
        })
        // Suchfeld mit ⋮
        field = EditText(a).apply {
            hint = tr("Suchbegriff"); isSingleLine = true; setTextColor(Xo.TEXT); setHintTextColor(Xo.TEXT2)
            imeOptions = EditorInfo.IME_ACTION_SEARCH; contentDescription = tr("Suchbegriff")
            setText(initial)
        }
        col.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16f), 0, dp(4f), 0)
            addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Xo.iconButton(a, LineIcon(a, Ic.MORE, Xo.TEXT), tr("Suchoptionen"), 44f) { v -> options(v) })
        })
        all = CheckBox(a).apply {
            text = tr("Alle auswählen"); setTextColor(Xo.TEXT); textSize = 16f
            setOnClickListener { if (isChecked) checked.addAll(hits.indices) else checked.clear(); render() }
        }
        col.addView(all, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10f); topMargin = dp(4f) })
        list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ScrollView(a).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        count = Xo.text(a, "", 15f, Xo.TEXT2).apply { gravity = Gravity.CENTER; setPadding(0, dp(10f), 0, dp(4f)) }
        col.addView(count, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        mark = Xo.text(a, tr("REDAKTION MARKIEREN"), 15f, Xo.ACCENT).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(14f), 0, dp(18f)); background = Xo.ripple(a)
            setOnClickListener { markSelected(dlg) }
        }
        col.addView(mark, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) { search() }
        })
        dlg.setContentView(col)
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dlg.show()
        field.requestFocus()
        search()
        DebugLog.i("Schwärzung durch Suche geöffnet (${s.rd.length} Zeichen)")
    }

    private fun options(anchor: android.view.View) {
        val pm = PopupMenu(a, anchor)
        pm.menu.add(0, 1, 1, tr("Groß-/Kleinschreibung beachten")).apply { isCheckable = true; isChecked = matchCase }
        pm.menu.add(0, 2, 2, tr("Nur ganze Wörter")).apply { isCheckable = true; isChecked = wholeWords }
        pm.setOnMenuItemClickListener { mi -> if (mi.itemId == 1) matchCase = !matchCase else wholeWords = !wholeWords; search(); true }
        pm.show()
    }

    /** Suche ausführen (bei jeder Eingabe). */
    fun search(q: String = field.text.toString()) {
        val s = a.session ?: return
        val rd = s.rd
        val spans = find(rd.text, rd.charPage, q, matchCase, wholeWords)
        hits = spans.map { sp ->
            val page = (sp.start until sp.end).map { rd.charPage[it] }.firstOrNull { it >= 0 } ?: 0
            val chapter = rd.outline.lastOrNull { it.offset in 0..sp.start }?.title.orEmpty()
            Hit(sp, page, chapter, snippet(rd.text, sp))
        }
        checked.clear()
        render()
    }

    private fun snippet(text: String, sp: Span): CharSequence {
        var a0 = (sp.start - 35).coerceAtLeast(0); val e0 = (sp.end + 60).coerceAtMost(text.length)
        while (a0 > 0 && a0 < sp.start && !text[a0 - 1].isWhitespace()) a0++
        val pre = if (a0 > 0) "…" else ""
        val raw = text.substring(a0, e0).replace('\n', ' ')
        val sb = SpannableStringBuilder(pre + raw + if (e0 < text.length) "…" else "")
        val st = pre.length + (sp.start - a0); val en = st + (sp.end - sp.start)
        sb.setSpan(BackgroundColorSpan(Xo.ACCENT), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(ForegroundColorSpan(Color.BLACK), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    private fun render() {
        val s = a.session ?: return
        list.removeAllViews()
        for ((i, h) in hits.withIndex()) {
            val cb = CheckBox(a).apply { isChecked = i in checked; isClickable = false; isFocusable = false }
            val texts = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(Xo.text(a, h.chapter.ifBlank { s.source.baseName }, 13f, Xo.TEXT2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(Xo.text(a, tr("Seite {1}", s.pageLabel(h.page)), 13f, Xo.TEXT2).apply { setPadding(dp(8f), 0, 0, 0) })
                })
                addView(Xo.text(a, h.snippet, 15.5f, Xo.TEXT, lines = 2))
            }
            list.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(8f), dp(16f), dp(8f)); background = Xo.ripple(a)
                addView(cb); addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6f) })
                contentDescription = tr("Treffer {1}", i + 1); tag = "hit"
                setOnClickListener { if (!checked.add(i)) checked.remove(i); cb.isChecked = i in checked; updateFooter() }
            })
        }
        updateFooter()
    }

    private fun updateFooter() {
        val q = field.text.toString()
        count.text = when {
            q.isBlank() -> ""
            hits.isEmpty() -> tr("Keine Ergebnisse gefunden")
            hits.size == 1 -> tr("1 Ergebnis gefunden")
            else -> tr("{1} Ergebnisse gefunden", hits.size)
        }
        all.isChecked = hits.isNotEmpty() && checked.size == hits.size
        all.isEnabled = hits.isNotEmpty()
        mark.alpha = if (checked.isEmpty()) 0.4f else 1f
        mark.isEnabled = checked.isNotEmpty()
    }

    /** Für Tests. */
    val results: List<Hit> get() = hits
    fun select(indices: Collection<Int>) { checked.clear(); checked.addAll(indices.filter { it in hits.indices }); render() }

    /** Ausgewählte Fundstellen als Schwärzungen vormerken (ein Rückgängig-Schritt). */
    fun markSelected(dlg: AppCompatDialog? = lastDialog): List<Shape> {
        val s = a.session ?: return emptyList()
        val chosen = checked.sorted().mapNotNull { hits.getOrNull(it) }
        if (chosen.isEmpty()) return emptyList()
        val st = a.styles.get(Tool.REDACT)
        val now = System.currentTimeMillis()
        val shapes = ArrayList<Shape>()
        for (h in chosen) for ((page, quads) in Geometry.quads(s.rd, h.span.start, h.span.end)) {
            val rects = quads.map { Geometry.bounds(listOf(it)) }
            shapes.add(Shape(PageView.newId(), ShapeKind.REDACT, page, rects, Color.BLACK, st.fill ?: Color.BLACK, 1f, 0f,
                textColor = st.textColor, author = a.prefs.author, created = now, modified = now))
        }
        if (shapes.isEmpty()) return shapes
        s.beginGroup(); shapes.forEach(s::addShape); s.endGroup()
        dlg?.dismiss()
        DebugLog.i("Schwärzung durch Suche: ${chosen.size} Fundstelle(n) vorgemerkt")
        val first = shapes.first()
        if (!a.pageMode) a.setPageMode(true)
        a.pages.post { a.pages.scrollToUser(first.page, first.pts[0][0], first.pts[0][3] + 40f) }
        a.buildToolRow()
        a.readerNotice(a.pages, tr("{1} {2} zum Schwärzen vorgemerkt – ANWENDEN schwärzt endgültig", chosen.size, if (chosen.size == 1) tr("Fundstelle") else tr("Fundstellen")), 4500) {
            setAction(tr("Jetzt anwenden")) { a.v4.redactApplyDialog(shapes.map { it.id }.toSet()) }
        }
        return shapes
    }
}
