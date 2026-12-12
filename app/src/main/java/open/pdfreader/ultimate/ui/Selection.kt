package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.I18n
import open.pdfreader.ultimate.i18n.tr
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.Magnifier
import android.widget.PopupMenu
import android.widget.PopupWindow
import androidx.recyclerview.widget.RecyclerView
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.Prefs
import kotlin.math.max
import kotlin.math.min

/**
 * Anfasser-Modus (wie Xodo in der Seitenansicht): die gewählte Markierung bekommt am Anfang und Ende je einen
 * Tropfen-Anfasser. Ziehen (Stift oder Finger) vergrößert/verkleinert den Bereich live, mit Lupe;
 * darüber eine kleine Leiste (Farbe, Art, Notiz, Kopieren, Löschen, Fertig).
 */
class Selection(
    private val reader: ReaderView,
    private val adapter: ParaAdapter,
    private val prefs: Prefs,
    private val session: () -> DocSession?,
    private val refresh: () -> Unit,
    private val openSheet: (Mark) -> Unit,
    private val deleted: (Mark) -> Unit,
    /** Textauswahl (ohne Markierung) geändert: Leiste anzeigen bzw. (null) ausblenden. */
    private val textChanged: (Span?) -> Unit = {},
    private val markBar: ((Mark) -> Boolean)? = null,
) : RecyclerView.ItemDecoration() {

    var selectedId: String? = null
        private set(v) { field = v; if (adapter.glowId != v) { adapter.glowId = v; refresh() } }
    private var dragSpan: Span? = null
    private var fixed = -1
    private var dragging = false
    private val ctx: Context = reader.context
    private val d = ctx.resources.displayMetrics.density
    private val r = 11f * d
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = HANDLE_COLOR }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = Color.WHITE }
    private val path = Path()
    private val rect = RectF()

    internal val popupView: View = LayoutInflater.from(ctx).inflate(R.layout.popup_selection, null).also { I18n.apply(it) }
    private val popup = PopupWindow(popupView, (348 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, false).apply {
        isOutsideTouchable = false
        isClippingEnabled = true
        elevation = 10 * d
        setBackgroundDrawable(null)
    }

    private val magnifier: Magnifier? = try {
        Magnifier.Builder(reader)
            .setInitialZoom(1.5f)
            .setSize((200 * d).toInt(), (54 * d).toInt())
            .setCornerRadius(27 * d)
            .setDefaultSourceToMagnifierOffset(0, -(64 * d).toInt())
            .build()
    } catch (_: Throwable) { null }

    var textSpan: Span? = null
        private set

    val active get() = mark() != null || textSpan != null

    fun mark(): Mark? = selectedId?.let { id -> session()?.marks?.firstOrNull { it.id == id } }

    private fun span(): Span? = dragSpan ?: textSpan ?: mark()?.let { Span(it.start, it.end) }

    /** Reinen Text auswählen (ohne Markierung), z. B. zum Kopieren. */
    fun selectText(sp: Span) {
        selectedId = null
        textSpan = sp
        adapter.selection = sp
        popup.dismiss()
        refresh(); reader.invalidate()
        reader.post { textChanged(sp) }
    }

    /** Bildschirmrechteck (ReaderView) der aktuellen Auswahl. */
    fun spanRect(): RectF? {
        val sp = span() ?: return null
        val a = pointOf(sp.start, false); val b = pointOf(sp.end, true)
        if (a == null && b == null) return null
        return RectF(min(a?.x ?: 0f, b?.x ?: reader.width.toFloat()), a?.top ?: 0f, max(a?.x ?: 0f, b?.x ?: 0f), b?.bottom ?: reader.height.toFloat())
    }

    fun select(m: Mark) {
        if (textSpan != null) { textSpan = null; adapter.selection = null; textChanged(null) }
        selectedId = m.id
        DebugLog.i("Auswahl: ${m.id.take(8)} [${m.start},${m.end})")
        reader.invalidate()
        reader.post { showPopup() }
    }

    fun clear() {
        if (selectedId == null && dragSpan == null && textSpan == null) return
        if (textSpan != null) { textSpan = null; adapter.selection = null; textChanged(null) }
        selectedId = null
        dragSpan = null
        dragging = false
        adapter.hiddenId = null
        adapter.preview = null
        popup.dismiss()
        try { magnifier?.dismiss() } catch (_: Throwable) {}
        refresh()
        reader.invalidate()
    }

    /** Nach Änderungen an den Markierungen: Auswahl prüfen, Leiste nachführen. */
    fun onMarksChanged() {
        if (selectedId != null && mark() == null) { clear(); return }
        reader.invalidate()
        if (!dragging) reader.post { showPopup() }
    }

    fun onScrolled() {
        if (selectedId == null && textSpan == null) return
        if (!dragging && selectedId != null && !hasVisibleMark()) {
            clear()
            return
        }
        reader.invalidate()
        if (!dragging) { if (textSpan != null) textChanged(textSpan) else showPopup() }
    }

    fun hasVisibleMark(): Boolean = visibleMarkRect() != null

    private fun visibleMarkRect(): RectF? {
        val mark = mark() ?: return null
        val visible = RectF()
        val lineBounds = RectF()
        for (i in 0 until reader.childCount) {
            val tv = reader.getChildAt(i) as? MarkTextView ?: continue
            val layout = tv.layout ?: continue
            val originX = tv.left + tv.translationX + tv.totalPaddingLeft
            val originY = tv.top + tv.translationY + tv.totalPaddingTop
            val firstLine = layout.getLineForVertical((reader.paddingTop - originY).toInt())
            val lastLine = layout.getLineForVertical((reader.height - reader.paddingBottom - originY).toInt())
            for (sp in mark.spans) {
                val start = max(0, sp.start - tv.paraStart)
                val end = min(tv.text.length, sp.end - tv.paraStart)
                if (start >= end) continue
                for (line in firstLine..lastLine) {
                    val from = max(start, layout.getLineStart(line))
                    val to = min(end, layout.getLineVisibleEnd(line))
                    if (from >= to) continue
                    tv.rangeBounds(from, to, lineBounds)
                    lineBounds.offset(originX, originY)
                    if (lineBounds.intersect(reader.paddingLeft.toFloat(), reader.paddingTop.toFloat(),
                            (reader.width - reader.paddingRight).toFloat(), (reader.height - reader.paddingBottom).toFloat())) {
                        visible.union(lineBounds)
                    }
                }
            }
        }
        return visible.takeUnless { it.isEmpty }
    }

    // ------------------------------------------------------------------ Lage im Text

    private class P(val x: Float, val top: Float, val bottom: Float)

    /** Bildschirmlage eines Offsets: Anfang (vor dem Zeichen) bzw. Ende (nach dem Zeichen davor). */
    private fun pointOf(offset: Int, isEnd: Boolean): P? {
        val ch = if (isEnd) offset - 1 else offset
        if (ch < 0) return null
        for (i in 0 until reader.childCount) {
            val tv = reader.getChildAt(i) as? MarkTextView ?: continue
            val len = tv.text.length
            if (ch < tv.paraStart || ch >= tv.paraStart + len) continue
            val l = tv.layout ?: return null
            val local = ch - tv.paraStart
            val line = l.getLineForOffset(local)
            tv.rangeBounds(local, local + 1, rect)
            val x = if (rect.isEmpty) l.getPrimaryHorizontal(local)
                else if (isEnd != l.isRtlCharAt(local)) rect.right else rect.left
            val fm = tv.paint.fontMetrics
            val base = l.getLineBaseline(line).toFloat()
            val ox = tv.left + tv.translationX + tv.totalPaddingLeft
            val oy = tv.top + tv.translationY + tv.totalPaddingTop
            return P(ox + x, oy + base + fm.ascent, oy + base + fm.descent)
        }
        return null
    }

    /** Sichtbare Anfasser (für ReaderView). */
    fun handles(): List<ReaderView.Handle> {
        val sp = span() ?: return emptyList()
        val out = ArrayList<ReaderView.Handle>(2)
        val minX = r + 1f
        val maxX = reader.width - r - 1f
        pointOf(sp.start, false)?.let { out.add(ReaderView.Handle(0, (it.x - r).coerceIn(minX, maxX), it.bottom + r, it.x, (it.top + it.bottom) / 2f)) }
        pointOf(sp.end, true)?.let { out.add(ReaderView.Handle(1, (it.x + r).coerceIn(minX, maxX), it.bottom + r, it.x, (it.top + it.bottom) / 2f)) }
        return out
    }

    override fun onDrawOver(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        for (h in handles()) {
            path.reset()
            path.addCircle(h.cx, h.cy, r, Path.Direction.CW)
            // Spitze zum Text: Anfang → Ecke oben rechts, Ende → Ecke oben links
            if (h.which == 0) path.addRect(h.cx, h.cy - r, h.cx + r, h.cy, Path.Direction.CW)
            else path.addRect(h.cx - r, h.cy - r, h.cx, h.cy, Path.Direction.CW)
            c.drawPath(path, fill)
            c.drawCircle(h.cx, h.cy, r, ring)
        }
    }

    // ------------------------------------------------------------------ Ziehen

    fun onHandleDown(which: Int) {
        textSpan?.let { t ->
            dragging = true; fixed = if (which == 0) t.end else t.start; dragSpan = t; textChanged(null); return
        }
        val m = mark() ?: return
        dragging = true
        fixed = if (which == 0) m.end else m.start
        dragSpan = Span(m.start, m.end)
        adapter.hiddenId = m.id
        adapter.previewOpacity = m.opacity
        adapter.preview = Triple(dragSpan!!, m.type, m.color)
        popup.dismiss()
        refresh()
        DebugLog.i("Anfasser ${if (which == 0) "Anfang" else "Ende"} gegriffen")
    }

    fun onHandleDrag(which: Int, offset: Int, tx: Float, ty: Float) {
        val s = session() ?: return
        if (textSpan != null) {
            if (offset >= 0) s.snapped(fixed, offset)?.let { sp -> if (sp != dragSpan) { dragSpan = sp; adapter.selection = sp; refresh(); reader.invalidate() } }
            if (prefs.magnifier) try { magnifier?.show(tx, ty) } catch (_: Throwable) {}
            return
        }
        val m = mark() ?: return
        if (offset >= 0) {
            val sp = s.snapped(fixed, offset)
            if (sp != null && sp != dragSpan) {
                dragSpan = sp
                adapter.preview = Triple(sp, m.type, m.color)
                refresh()
                reader.invalidate()
            }
        }
        if (prefs.magnifier) try { magnifier?.show(tx, ty) } catch (_: Throwable) {}
    }

    fun onHandleUp(which: Int, offset: Int) {
        try { magnifier?.dismiss() } catch (_: Throwable) {}
        if (textSpan != null) {
            val sp = dragSpan ?: textSpan
            dragging = false; dragSpan = null
            if (sp != null) { textSpan = sp; adapter.selection = sp }
            refresh(); reader.invalidate()
            reader.post { textChanged(textSpan) }
            return
        }
        val m = mark()
        val s = session()
        val sp = dragSpan
        dragging = false
        dragSpan = null
        adapter.hiddenId = null
        adapter.preview = null
        if (m != null && s != null && sp != null && offset >= 0) {
            s.resize(m, sp.start, sp.end)?.let { selectedId = it.id }
        }
        refresh()
        reader.invalidate()
        reader.post { showPopup() }
    }

    // ------------------------------------------------------------------ Aktionsleiste

    private fun showPopup() {
        val m = mark() ?: run { popup.dismiss(); return }
        if (dragging) return
        if (markBar?.invoke(m) == true) { popup.dismiss(); return }
        val visible = visibleMarkRect() ?: run { popup.dismiss(); return }
        bindPopup(m)
        popupView.measure(View.MeasureSpec.makeMeasureSpec(popup.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val pw = popup.width
        val ph = popupView.measuredHeight
        val gap = 10 * d
        val loc = IntArray(2)
        reader.getLocationInWindow(loc)
        val cx = visible.centerX()
        var y = visible.top - ph - gap
        if (y < 0) y = visible.bottom + 2 * r + gap
        if (y + ph > reader.height) y = max(0f, reader.height - ph - gap)
        val x = (cx - pw / 2f).coerceIn(0f, max(0f, (reader.width - pw).toFloat()))
        val wx = loc[0] + x.toInt()
        val wy = loc[1] + y.toInt()
        if (popup.isShowing) popup.update(wx, wy, -1, -1) else try {
            popup.showAtLocation(reader, Gravity.NO_GRAVITY, wx, wy)
        } catch (_: Exception) {}
    }

    private var boundId: String? = null
    private var boundColor = 0
    private var boundType: MarkType? = null

    private fun bindPopup(m: Mark) {
        if (boundId == m.id && boundColor == m.color && boundType == m.type) return
        boundId = m.id; boundColor = m.color; boundType = m.type
        ColorRow.fill(popupView.findViewById(R.id.selColors), m.color) { c ->
            val cur = mark() ?: return@fill
            session()?.recolor(cur, c)
        }
        popupView.findViewById<Button>(R.id.selType).apply {
            text = "${m.type.label().replace(tr("Unterstreichung"), tr("Unterstr.")).replace(tr("Durchstreichung"), tr("Durchstr."))} ▾"
            setOnClickListener { v ->
                val pm = PopupMenu(ctx, v)
                listOf(MarkType.HIGHLIGHT, MarkType.UNDERLINE, MarkType.STRIKEOUT).forEachIndexed { i, t -> pm.menu.add(0, i, i, t.label()) }
                pm.setOnMenuItemClickListener { item ->
                    val t = listOf(MarkType.HIGHLIGHT, MarkType.UNDERLINE, MarkType.STRIKEOUT)[item.itemId]
                    val cur = mark() ?: return@setOnMenuItemClickListener true
                    if (cur.type != t) session()?.update(cur, cur.copy(type = t))
                    true
                }
                pm.show()
            }
        }
        popupView.findViewById<View>(R.id.selNote).setOnClickListener { mark()?.let { cur -> popup.dismiss(); openSheet(cur) } }
        popupView.findViewById<View>(R.id.selCopy).setOnClickListener {
            val cur = mark() ?: return@setOnClickListener
            val s = session() ?: return@setOnClickListener
            // V23: auf Wunsch der Anmerkungstext (bearbeitete Anmerkung) statt des markierten Textes
            val txt = (ctx as? ReaderActivity)?.markCopyText(cur) ?: MarkText.of(s.rd, cur)
            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(tr("Markierung"), txt))
        }
        // V43 (E): Übersetzen direkt
        popupView.findViewById<View>(R.id.selTranslate).setOnClickListener {
            val cur = mark() ?: return@setOnClickListener
            (ctx as? ReaderActivity)?.translateMark(cur)
        }
        popupView.findViewById<View>(R.id.selDelete).setOnClickListener {
            val cur = mark() ?: return@setOnClickListener
            session()?.delete(cur)
            clear()
            deleted(cur)
        }
        popupView.findViewById<View>(R.id.selDone).setOnClickListener { clear() }
        popupView.findViewById<View>(R.id.selMore).setOnClickListener { anchor ->
            val id = mark()?.id ?: return@setOnClickListener
            val activity = ctx as? ReaderActivity ?: return@setOnClickListener
            // V23 (PDF 12): Websuche, Übersetzen, markierten Text kopieren, Abflachen; V27: Zu Vokabel umwandeln;
            // V28: oder „In Originaltext umwandeln“ – nur der Knopf, den die Einstellung nicht ohnehin erledigt
            PopupMenu(ctx, anchor).apply {
                menu.add(0, 1, 0, tr("Websuche"))  // V43 (E): „Übersetzen“ hat jetzt einen eigenen Knopf
                // V29: je nach Anmerkung der Markierung (Vokabel oder nicht)
                if (Modules.learn) { if (mark()?.let { activity.showsVocab(it) } == true) menu.add(0, 6, 2, ReaderActivity.TO_ORIGINAL) else menu.add(0, 5, 2, ReaderActivity.TO_VOCAB) }
                menu.add(0, 3, 3, tr("Markierten Text kopieren")); menu.add(0, 4, 4, tr("Abflachen"))
                setOnMenuItemClickListener { item ->
                    val cur = mark() ?: return@setOnMenuItemClickListener true
                    val s = session() ?: return@setOnMenuItemClickListener true
                    val txt = MarkText.of(s.rd, cur)
                    when (item.itemId) {
                        1 -> TextActions.webSearch(ctx, txt)
                        2 -> activity.translateMark(cur)
                        5 -> activity.vocabMark(cur)
                        6 -> activity.originalMark(cur)
                        3 -> (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(tr("Markierung"), txt))
                        else -> { popup.dismiss(); activity.dialogs.flattenSelected(setOf(id)) }
                    }
                    true
                }
            }.show()
        }
    }

    fun dismissPopup() = popup.dismiss()

    companion object {
        val HANDLE_COLOR = Color.rgb(35, 166, 224)

        @Suppress("unused")
        private fun unused(a: Float, b: Float) = min(a, b)
    }
}
