package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.I18n
import open.pdfreader.ultimate.i18n.tr
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.widget.PopupMenu
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.io.FileStore
import open.pdfreader.ultimate.io.Prefs
import java.io.File

/**
 * V5: Bedienoberfläche des Lesebildschirms nach der Designvorlage –
 * Kopfleiste mit Leistenauswahl, Werkzeugzeile darunter, untere Navigationsleiste,
 * „⋮“-Blatt, Registerkarten-Übersicht, Ansichtsmodus und Seitenleiste (Lesezeichen / Gliederung / Anmerkungen).
 */
class ReaderChrome(private val a: ReaderActivity) {

    private fun dp(v: Float) = Xo.dp(a, v)
    lateinit var menu: Menu
        private set
    private lateinit var title: TextView
    private lateinit var scrollThumb: ImageView
    private lateinit var fullscreenThumb: ImageView
    private val hideFullscreenThumb = Runnable { if (!scrubbing) fullscreenThumb.visibility = View.GONE }
    private var scrubbing = false
    private val bottom = HashMap<String, ImageView>()

    // ================================================================== Aufbau

    fun setup() {
        menu = PopupMenu(a, a.toolbar).menu.also { a.menuInflater.inflate(R.menu.reader, it); I18n.apply(it) }
        val tb = a.toolbar
        tb.inflateMenu(R.menu.reader_top)
        I18n.apply(tb.menu)
        tb.navigationIcon = LineIcon(a, Ic.BACK, Xo.TEXT)
        tb.navigationContentDescription = tr("Zurück")
        tb.title = null
        title = a.findViewById(R.id.toolbarTitle)
        title.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, LineIcon(a, Ic.CHEV_DOWN, Xo.TEXT, 22f), null)
        title.setOnClickListener { toolbarDropdown() }
        tb.menu.findItem(R.id.action_undo).icon = LineIcon(a, Ic.UNDO, Xo.TEXT)
        tb.menu.findItem(R.id.action_view_mode).icon = LineIcon(a, Ic.VIEW_MODE, Xo.ACCENT)
        tb.menu.findItem(R.id.action_more).icon = LineIcon(a, Ic.MORE, Xo.TEXT)
        updateTabs()

        val bar = a.findViewById<LinearLayout>(R.id.readerNavigation)
        fun b(key: String, ic: Ic, desc: String, click: () -> Unit, long: (() -> Unit)? = null) {
            val iv = Xo.iconButton(a, LineIcon(a, ic, Xo.TEXT, 26f), desc, 56f) { click() }
            if (long != null) iv.setOnLongClickListener { long(); true }
            bar.addView(iv, LinearLayout.LayoutParams(0, dp(56f), 1f))
            bottom[key] = iv
        }
        b("pages", Ic.GRID, tr("Seiten (Miniaturen, bearbeiten)"), { a.v4.org.open() })
        b("search", Ic.SEARCH, tr("Suchen"), { a.openSearch() })
        b("read", Ic.GLASSES, tr("Lesemodus ein/aus"), { toggleReading() })
        b("bookmark", Ic.BOOKMARK, tr("Lesezeichen für diese Seite"), { toggleBookmark() }, { panel(0) })
        b("panel", Ic.LIST, tr("Lesezeichen, Gliederung, Anmerkungen"), { panel(-1) })

        scrollThumb = a.findViewById<ImageView>(R.id.quickBtn).apply {
            setImageDrawable(LineIcon(a, Ic.DOTS6, Xo.TEXT, 21f))
            contentDescription = tr("Seiten-Scrollleiste")
            tooltipText = tr("Ziehen zum Scrollen · Antippen für Vollbild")
            setOnClickListener { a.setFullscreen(true) }
        }
        val area = a.findViewById<FrameLayout>(R.id.documentArea)
        fullscreenThumb = ImageView(a).apply {
            visibility = View.GONE
            setImageDrawable(LineIcon(a, Ic.DOTS6, Xo.TEXT, 19f))
            background = a.getDrawable(R.drawable.chip_bg)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = tr("Seiten-Scrollleiste")
            setOnClickListener { a.setFullscreen(false) }
        }
        area.addView(fullscreenThumb, FrameLayout.LayoutParams(dp(38f), dp(40f), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(10f); marginEnd = dp(6f)
        })
        area.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateScrollThumb() }
        fun attachScrolling(thumb: ImageView) = thumb.setOnTouchListener(object : View.OnTouchListener {
            private var startY = 0f
            private var startPosition = 0f
            private var lastPage = -1

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val count = a.session?.rd?.pageCount ?: 1
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.parent.requestDisallowInterceptTouchEvent(true)
                        if (v === fullscreenThumb) v.removeCallbacks(hideFullscreenThumb)
                        startY = event.rawY; startPosition = v.translationY; lastPage = -1
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val delta = event.rawY - startY
                        if (scrubbing || kotlin.math.abs(delta) > dp(5f)) {
                            scrubbing = true
                            val travel = scrollTravel(v)
                            v.translationY = (startPosition + delta).coerceIn(0f, travel)
                            val page = (v.translationY / travel * (count - 1) + 0.5f).toInt()
                            if (page != lastPage) { lastPage = page; a.goToPage(page) }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val click = !scrubbing && event.actionMasked == MotionEvent.ACTION_UP
                        scrubbing = false
                        if (click) v.performClick() else updateScrollThumb(v === fullscreenThumb)
                    }
                }
                return true
            }
        })
        attachScrolling(scrollThumb)
        attachScrolling(fullscreenThumb)
    }

    private fun scrollTravel(thumb: View): Float {
        val height = thumb.height.takeIf { it > 0 } ?: dp(40f)
        return ((thumb.parent as View).height - height - dp(20f)).toFloat().coerceAtLeast(1f)
    }

    fun updateScrollThumb(reveal: Boolean = false) {
        if (!::fullscreenThumb.isInitialized || scrubbing) return
        val count = a.session?.rd?.pageCount ?: 1
        val ratio = (a.currentPage().toFloat() / (count - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
        scrollThumb.translationY = scrollTravel(scrollThumb) * ratio
        fullscreenThumb.translationY = scrollTravel(fullscreenThumb) * ratio
        // V21: Im Vollbild – auch beim Scrollen – wird keine Scrollleiste (runder Griff) mehr eingeblendet
        fullscreenThumb.removeCallbacks(hideFullscreenThumb)
        fullscreenThumb.visibility = View.GONE
        // V23: im Lesemodus standardmäßig ohne Griff (Einstellung „Scrollleiste im Lesemodus“)
        val show = a.quickThumbVisible
        if ((scrollThumb.visibility == View.VISIBLE) != show) scrollThumb.visibility = if (show) View.VISIBLE else View.GONE
    }

    fun onTopMenu(id: Int): Boolean {
        when (id) {
            R.id.action_undo -> a.undoAny()
            R.id.action_view_mode -> viewModeDialog()
            R.id.action_tabs -> tabSwitcher()
            R.id.action_more -> overflowSheet()
            else -> return false
        }
        return true
    }

    /** Titel = gewählte Werkzeugleiste (bzw. „Ansicht“ ohne Werkzeugleiste), Symbole unten aktualisieren. */
    fun refresh() {
        val visible = a.toolBarVisible
        title.text = if (visible) tr(Toolbars.byName(a, a.prefs.toolbarName).name) else tr("Ansicht")
        a.toolbar.menu.findItem(R.id.action_undo)?.let { it.isEnabled = a.session?.canUndoAny == true; it.icon = LineIcon(a, Ic.UNDO, if (it.isEnabled) Xo.TEXT else Xo.DIM) }
        bottom["read"]?.setImageDrawable(LineIcon(a, Ic.GLASSES, if (!a.pageMode) Xo.ACCENT else Xo.TEXT, 26f))
        val s = a.session
        val bm = s != null && s.bookmarks.any { it.page == a.currentPage() }
        bottom["bookmark"]?.setImageDrawable(LineIcon(a, if (bm) Ic.BOOKMARK_ON else Ic.BOOKMARK, if (bm) Xo.ACCENT else Xo.TEXT, 26f))
        updateTabs()
    }

    fun updateToolOptions() {
        val row = a.findViewById<LinearLayout>(R.id.toolOptions)
        val navigation = a.findViewById<View>(R.id.readerNavigation)
        // V17: Häkchen, Kreuz und Punkt zeigen wie in Xodo die normale untere Leiste
        a.snapshot.refreshImages()
        val tool = a.activeTool?.takeIf { it.isSnapshot || a.dialogs.hasToolStyle(it) }?.takeIf { it.fillMark == null }
        row.removeAllViews()
        navigation.visibility = if (tool == null) View.VISIBLE else View.GONE
        row.visibility = if (tool == null) View.GONE else View.VISIBLE
        if (tool == null) return

        val choices = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            addView(choices)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        fun button(icon: android.graphics.drawable.Drawable, desc: String, click: () -> Unit): ImageView {
            val iv = Xo.iconButton(a, icon, desc, 44f) { click() }
            choices.addView(iv, LinearLayout.LayoutParams(dp(48f), dp(44f)))
            return iv
        }

        if (tool?.isSnapshot == true) {
            // V39 (Punkt 7): Auswahlart – Rechteck, Frei, Bilder
            row.removeAllViews()
            val cur = a.snapshot.mode
            for ((i, lab) in SnapshotUi.LABELS.withIndex()) {
                val sel = i == cur
                row.addView(android.widget.TextView(a).apply {
                    text = lab; textSize = 15f; gravity = Gravity.CENTER; setTextColor(if (sel) Xo.ACCENT else Xo.TEXT)
                    contentDescription = tr("Ausschnitt: {1}", lab); isSelected = sel
                    background = if (sel) Xo.ripple(a, Xo.SEL, 10f) else Xo.ripple(a, radiusDp = 10f)
                    setOnClickListener { a.snapshot.mode = i; updateToolOptions() }
                }, LinearLayout.LayoutParams(0, dp(40f), 1f).apply { setMargins(dp(4f), 0, dp(4f), 0); gravity = Gravity.CENTER_VERTICAL })
            }
            row.addView(Xo.iconButton(a, LineIcon(a, Ic.CLOSE, Xo.TEXT, 20f), tr("Werkzeug abwählen"), 44f) { a.selectHand() })
            return
        }
        if (Slots.has(tool)) {
            // V16: vier Voreinstellungen wie Xodo; die aktive trägt „^“ und öffnet beim Antippen den Stil
            row.removeAllViews()
            val active = a.styles.activeSlot(tool)
            for ((i, st) in a.styles.slots(tool).withIndex()) {
                val sel = i == active
                val cell = LinearLayout(a).apply {
                    gravity = Gravity.CENTER; orientation = LinearLayout.HORIZONTAL
                    contentDescription = if (sel) tr("{1}: Stil", tool.label) else tr("{1}: Voreinstellung {2}", tool.label, i + 1)
                    background = if (sel) Xo.ripple(a, Xo.SEL, 10f) else Xo.ripple(a, radiusDp = 10f)
                    setPadding(dp(8f), 0, dp(8f), 0)
                    setOnClickListener { if (sel) a.dialogs.styleSheet(tool) else { a.styles.selectSlot(tool, i); a.dialogs.applyToolStyle(tool, a.styles.get(tool)) } }
                }
                cell.addView(ImageView(a).apply { setImageDrawable(slotIcon(tool, st)) }, LinearLayout.LayoutParams(dp(28f), dp(28f)))
                if (sel) cell.addView(ImageView(a).apply { setImageDrawable(LineIcon(a, Ic.CHEV_UP, Xo.TEXT, 12f)) }, LinearLayout.LayoutParams(dp(12f), dp(12f)).apply { marginStart = dp(2f) })
                row.addView(FrameLayout(a).apply {
                    addView(cell, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40f), Gravity.CENTER))
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            }
            row.addView(Xo.iconButton(a, LineIcon(a, Ic.CLOSE, Xo.TEXT, 20f), tr("Werkzeug abwählen"), 44f) { a.selectHand() })
            return
        }
        if (tool == Tool.SIGNATURE || tool == Tool.STAMP) {
            // V17 (Xodo): gewählte Unterschrift bzw. gewählter Stempel mit „^“ (wechseln) und ✕
            row.removeAllViews()
            val cell = LinearLayout(a).apply {
                gravity = Gravity.CENTER; background = Xo.ripple(a, Xo.SEL, 10f); setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
                contentDescription = if (tool == Tool.SIGNATURE) tr("Unterschrift wechseln") else tr("Stempel wechseln")
                setOnClickListener { if (tool == Tool.SIGNATURE) a.v4.openSignatureTool() else a.v4.openStampTool() }
            }
            val sig = a.v4.selectedSignature; val stamp = a.v4.selectedStamp
            when {
                tool == Tool.SIGNATURE && sig != null -> cell.addView(FillSignUi.SignatureCard(a, sig), LinearLayout.LayoutParams(dp(120f), dp(34f)))
                tool == Tool.STAMP && stamp != null -> cell.addView(FillSignUi.StampView(a, stamp, a.prefs.author), LinearLayout.LayoutParams(stamp.previewWidth(dp(120f)), dp(32f)))
                else -> cell.addView(ImageView(a).apply { setImageDrawable(ToolGlyph(tool, Xo.ACCENT, Xo.TEXT, a)) }, LinearLayout.LayoutParams(dp(28f), dp(28f)))
            }
            cell.addView(ImageView(a).apply { setImageDrawable(LineIcon(a, Ic.CHEV_UP, Xo.TEXT, 12f)) }, LinearLayout.LayoutParams(dp(12f), dp(12f)).apply { marginStart = dp(6f) })
            row.addView(FrameLayout(a).apply { addView(cell, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40f), Gravity.CENTER)) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            row.addView(Xo.iconButton(a, LineIcon(a, Ic.CLOSE, Xo.TEXT, 20f), tr("Werkzeug abwählen"), 44f) { a.selectHand() })
            return
        } else {
            val current = a.styles.get(tool)
            val presets = if (tool == Tool.REDACT) listOf(
                current.copy(fill = Color.BLACK, name = tr("Schwarz")),
                current.copy(fill = Color.WHITE, name = tr("Weiß")),
            ) else a.styles.presets(tool)
            val activeStyle = current.copy(name = "")
            val styles = when {
                presets.isEmpty() -> emptyList()
                presets.any { it.copy(name = "") == activeStyle } -> presets
                else -> listOf(current) + presets
            }
            for ((index, style) in styles.withIndex()) {
                val active = style.copy(name = "") == activeStyle
                val accent = if (tool == Tool.REDACT) style.fill ?: style.color else style.color
                val icon = if (tool == Tool.REDACT) GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setSize(dp(18f), dp(18f))
                    setColor(accent)
                    setStroke(dp(1f), Xo.DIM)
                } else ToolGlyph(tool, accent, Xo.TEXT, a)
                val desc = style.name.ifBlank { if (active) tr("Aktueller Stil") else tr("Vorlage {1}", index + 1) }
                button(icon, desc) {
                    if (active) a.dialogs.styleSheet(tool) else a.dialogs.applyToolStyle(tool, style)
                }.apply {
                    isSelected = active
                    if (active) background = Xo.ripple(a, Xo.SEL, 8f)
                    setOnLongClickListener {
                        if (!active) a.dialogs.applyToolStyle(tool, style)
                        a.dialogs.styleSheet(tool)
                        true
                    }
                }
            }
        }
        button(LineIcon(a, Ic.SLIDERS, Xo.TEXT), tr("Stil – {1}", tool.label)) { a.dialogs.styleSheet(tool) }
        row.addView(Xo.iconButton(a, LineIcon(a, Ic.CLOSE, Xo.TEXT, 20f), tr("Werkzeug abwählen"), 44f) { a.selectHand() })
    }

    /** V16: Symbol einer Voreinstellung (Farbe, bei Notizen das Symbol, beim Radierer die Größe). */
    fun slotIcon(tool: Tool, st: ToolStyle): android.graphics.drawable.Drawable = when (tool) {
        Tool.ERASER -> object : android.graphics.drawable.Drawable() {
            private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Xo.TEXT }
            override fun draw(c: android.graphics.Canvas) { val b = bounds; c.drawCircle(b.exactCenterX(), b.exactCenterY(), b.width() / 2f * (0.18f + 0.82f * (st.width / 40f).coerceIn(0f, 1f)), p) }
            override fun setAlpha(alpha: Int) {}
            override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
            @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        }
        Tool.NOTE -> ToolGlyph(tool, st.color, Xo.TEXT, a, st.icon)
        Tool.TEXT, Tool.TEXT_INLINE, Tool.TEXT_VOICE, Tool.TEXT_INLINE_VOICE, Tool.TEXTBOX, Tool.CALLOUT, Tool.COMB, Tool.DATE -> ToolGlyph(tool, st.textColor, Xo.TEXT, a)
        else -> ToolGlyph(tool, st.color, Xo.TEXT, a)
    }

    fun updateTabs() {
        a.toolbar.menu.findItem(R.id.action_tabs)?.icon = TabCountIcon(a, a.docs.size.coerceAtLeast(1))
    }

    private fun toggleReading() {
        val s = a.session ?: return
        if (a.pageMode && s.reflowReady && s.rd.length == 0) { Toast.makeText(a, tr("Keine Textebene – Lesemodus nicht möglich."), Toast.LENGTH_SHORT).show(); return }
        a.setPageMode(!a.pageMode)
        a.readerNotice(if (a.pageMode) a.pages else a.reader, if (a.pageMode) tr("Seitenansicht") else tr("Lesemodus (Text fließt neu)"), 1500)
    }

    private fun toggleBookmark() {
        val s = a.session ?: return
        val p = a.currentPage()
        val b = s.bookmarks.firstOrNull { it.page == p }
        if (b != null) {
            s.removeBookmark(b); refresh()
            a.readerNotice(a.findViewById(R.id.bottomBar), tr("Lesezeichen entfernt"), 3000) { setAction(tr("Rückgängig")) { s.addBookmark(b.page, b.title); refresh() } }
        } else {
            val def = s.rd.outline.lastOrNull { it.page in 0..p }?.title?.let { "$it (S. ${p + 1})" } ?: tr("Seite {1}", p + 1)
            s.addBookmark(p, def); s.panelTab = 0; refresh()
            a.readerNotice(a.findViewById(R.id.bottomBar), tr("Lesezeichen gesetzt: {1}", def), 3000) { setAction(tr("Umbenennen")) { panel(0) } }
        }
    }

    // ================================================================== Leistenauswahl (Titel ▾)

    private fun iconOfBar(name: String): Ic = when (name) {
        Toolbars.FAVORITES -> Ic.STAR; "Alle" -> Ic.GRID; Toolbars.EXPLAIN -> Ic.INFO; "Annotieren" -> Ic.TEXT_A; "Zeichnen" -> Ic.SHAPES
        "Einfügen" -> Ic.INSERT; "Ausfüllen und Unterschreiben" -> Ic.FILL_SIGN; "Redigieren" -> Ic.REDACT
        "Formular vorbereiten" -> Ic.FORM; "Messen" -> Ic.RULER; "Stifte" -> Ic.PEN; "Funktionsmarker" -> Ic.HIGHLIGHTER
        else -> Ic.TOOLBOX
    }

    fun toolbarDropdown() {
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Xo.BG); setPadding(0, 0, 0, dp(6f)) }
        val pw = PopupWindow(root, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, true)
        fun item(name: String, ic: Ic, selected: Boolean, run: () -> Unit) {
            val r = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(60f); setPadding(dp(30f), 0, dp(26f), 0)
                setBackgroundColor(if (selected) Xo.SEL else Color.TRANSPARENT)
                if (!selected) background = Xo.ripple(a)
                addView(Xo.text(a, name, 18.5f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(ImageView(a).apply { setImageDrawable(LineIcon(a, ic, if (selected) Xo.ACCENT else Xo.TEXT, 26f)) }, LinearLayout.LayoutParams(dp(28f), dp(28f)))
                setOnClickListener { pw.dismiss(); run() }
                contentDescription = name
            }
            list.addView(r)
        }
        val vis = a.toolBarVisible
        item(tr("Ansicht"), Ic.EYE, !vis) { a.showToolbar(null) }
        for (t in Toolbars.all(a)) {
            item(tr(t.name), iconOfBar(t.name), vis && t.name == a.prefs.toolbarName) { a.showToolbar(t.name) }
            // V37: „Erklärung“ direkt unter „Alle“
            if (t.name == "Alle") item(tr(Toolbars.EXPLAIN), Ic.INFO, vis && a.prefs.toolbarName == Toolbars.EXPLAIN) { a.showToolbar(Toolbars.EXPLAIN) }
        }
        list.addView(Xo.divider(a, 24f))
        list.addView(Xo.row(a, Ic.VSCROLL, if (a.prefs.toolbarRows == 2) tr("Einzeilige Werkzeugleiste") else tr("Zweizeilige Werkzeugleiste"), click = {
            pw.dismiss(); a.prefs.toolbarRows = if (a.prefs.toolbarRows == 2) 1 else 2; a.buildToolRow()
        }).apply { setPadding(dp(30f), 0, dp(26f), 0) })
        list.addView(Xo.row(a, Ic.SLIDERS, tr("Werkzeugleisten bearbeiten …"), click = { pw.dismiss(); a.v4.toolbarEditor() }).apply { setPadding(dp(30f), 0, dp(26f), 0) })
        root.addView(ScrollView(a).apply { addView(list); isVerticalScrollBarEnabled = false }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(View(a).apply { setBackgroundColor(0x99000000.toInt()); setOnClickListener { pw.dismiss() } }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        pw.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        pw.isClippingEnabled = true
        pw.showAsDropDown(a.toolbar, 0, 0)
        lastPopup = pw
    }

    var lastPopup: PopupWindow? = null
        private set

    // ================================================================== „⋮“-Blatt

    private val iconMap: Map<Int, Ic> = mapOf(
        R.id.action_share to Ic.SHARE, R.id.action_share_gpt to Ic.GPT, R.id.action_share_gpt_plain to Ic.GPT, R.id.action_ai_copy to Ic.COPY, R.id.action_export to Ic.MARKS_EXPORT, R.id.action_file_menu to Ic.EXPORT,
        R.id.action_export_annotated to Ic.EXTRACT, R.id.action_export_attachments to Ic.PAPERCLIP, R.id.action_copy_reduced to Ic.COMPRESS, R.id.action_copy_cropped to Ic.CROP,
        R.id.action_copy_password to Ic.LOCK, R.id.action_secure to Ic.LOCK, R.id.action_home_shortcut to Ic.HOME_ADD, R.id.action_theme to Ic.PALETTE,
        R.id.action_save_copy to Ic.COPY, R.id.action_flatten to Ic.FLATTEN, R.id.action_open_with to Ic.OPEN_WITH, R.id.action_new_pdf to Ic.ADD_PAGE,
        R.id.action_print to Ic.PRINT, R.id.action_pages_menu to Ic.PAGES_EDIT,
        R.id.action_organize to Ic.GRID, R.id.action_insert_pages to Ic.ADD_PAGE, R.id.action_extract to Ic.EXTRACT, R.id.action_split to Ic.SPLIT,
        R.id.action_merge to Ic.MERGE, R.id.action_labels to Ic.TAG, R.id.action_edit_outline to Ic.LIST,
        R.id.action_forms_menu to Ic.FILL_SIGN, R.id.action_signatures to Ic.SIGN, R.id.action_stamps to Ic.STAMP, R.id.action_form_next to Ic.FORM,
        R.id.action_flatten_forms to Ic.FLATTEN, R.id.action_redact_apply to Ic.REDACT,
        R.id.action_view to Ic.VIEW_SET, R.id.action_goto to Ic.PAGE_SINGLE, R.id.action_outline to Ic.LIST, R.id.action_bookmark to Ic.BOOKMARK,
        R.id.action_marks to Ic.COMMENTS, R.id.action_thumbs to Ic.GRID, R.id.action_search to Ic.SEARCH, R.id.action_tts to Ic.SPEAKER,
        R.id.action_layers to Ic.LAYERS, R.id.action_fullscreen to Ic.FULLSCREEN,
        R.id.action_redo to Ic.REDO, R.id.action_undo_struct to Ic.HISTORY, R.id.action_paste to Ic.PASTE, R.id.action_save to Ic.SAVE,
        R.id.action_clear_all to Ic.TRASH, R.id.action_tool to Ic.PEN, R.id.action_toolbars to Ic.SLIDERS, R.id.action_pen to Ic.PEN_SET,
        R.id.action_shortcuts to Ic.KEYBOARD, R.id.action_open_tab to Ic.PLUS, R.id.action_close_tab to Ic.CLOSE, R.id.action_files to Ic.FOLDER,
        R.id.action_settings to Ic.GEAR, R.id.action_log to Ic.BUG, R.id.action_exit to Ic.POWER,
        // V46: KI-Assistent
        R.id.action_ki_menu to Ic.GPT, R.id.action_ki_ask to Ic.KI_ASK, R.id.action_ki_summary to Ic.KI_SUMMARY, R.id.action_ki_summary_all to Ic.KI_SUMMARY,
        R.id.action_ki_outline to Ic.KI_OUTLINE, R.id.action_ki_settings to Ic.GEAR,
    )

    fun overflowSheet(): BottomSheetDialog {
        a.updateUi()
        val s = a.session
        var dlg: BottomSheetDialog? = null
        val head = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        if (s != null) {
            val fav = FileStore.isFavorite(a, s.source)
            head.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20f), dp(8f), dp(8f), 0)
                addView(Xo.text(a, s.source.name, 19f).apply { ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(Xo.iconButton(a, LineIcon(a, if (fav) Ic.STAR_ON else Ic.STAR, if (fav) Xo.ACCENT else Xo.TEXT2), if (fav) tr("Aus Favoriten entfernen") else tr("Zu Favoriten")) { v ->
                    val now = !FileStore.isFavorite(a, s.source)
                    FileStore.setInList(a, FileStore.DEFAULT_LIST, s.source, now)
                    (v as ImageView).setImageDrawable(LineIcon(a, if (now) Ic.STAR_ON else Ic.STAR, if (now) Xo.ACCENT else Xo.TEXT2))
                })
            })
            // V23 (PDF 8): Zeile „Seite … von … · … Anmerkungen“ gestrichen
            head.addView(View(a), LinearLayout.LayoutParams(1, dp(8f)))
            head.addView(Xo.divider(a, 0f))
            // V20: Bereich „Für Sie ausgewählt“ gestrichen (die Werkzeuge bleiben über die Werkzeugleisten und die Startseite erreichbar)
        }
        dlg = Xo.menuSheet(a, menu, head, { iconMap[it] }, setOf(R.id.g_doc, R.id.g_edit, R.id.g_app)) { a.menuAction(it.itemId) }
        return dlg
    }

    // ================================================================== Registerkarten

    fun tabSwitcher() {
        val dlg = AppCompatDialog(a, R.style.Theme_PdfReader)
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Xo.BG); fitsSystemWindows = true }
        val top = Xo.TopBar(a)
        top.title.text = tr("Registerkarten")
        top.nav.setOnClickListener { dlg.dismiss() }
        top.textAction(tr("Tab hinzufügen  +")) { dlg.dismiss(); a.openPdfPicker() }
        root.addView(top)
        val rv = RecyclerView(a).apply { layoutManager = GridLayoutManager(a, if (a.resources.configuration.screenWidthDp > 600) 3 else 2); setPadding(dp(10f), dp(6f), dp(10f), dp(10f)); clipToPadding = false }
        val frame = FrameLayout(a)
        frame.addView(rv)
        frame.addView(Xo.text(a, tr("Halten und ziehen, um neu anzuordnen"), 16f, lines = 2).apply {
            background = GradientDrawable().apply { setColor(0xFF1E1D22.toInt()); cornerRadius = dp(22f).toFloat() }
            setPadding(dp(22f), dp(14f), dp(22f), dp(14f))
            setCompoundDrawablesRelativeWithIntrinsicBounds(LineIcon(a, Ic.MOVE, Xo.ACCENT, 22f), null, null, null); compoundDrawablePadding = dp(12f)
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(28f) })
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        dlg.setContentView(root)
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        val thumbW = (a.resources.displayMetrics.widthPixels / 2.3f).toInt()
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = a.docs.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val card = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4f), dp(4f), dp(4f), dp(4f)) }
                card.addView(LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(Xo.text(a, "", 18f).apply { id = android.R.id.text1; setPadding(dp(8f), 0, 0, 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(Xo.iconButton(a, LineIcon(a, Ic.CLOSE, Xo.TEXT, 22f), tr("Tab schließen"), 44f) {}.apply { id = android.R.id.button1 })
                })
                card.addView(ImageView(a).apply { id = android.R.id.icon; scaleType = ImageView.ScaleType.FIT_START; setBackgroundColor(Color.WHITE) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (thumbW * 0.62f).toInt()))
                card.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(4f), dp(6f), dp(4f), dp(6f)) }
                return object : RecyclerView.ViewHolder(card) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
                val s = a.docs[pos]
                val active = s === a.session
                h.itemView.background = GradientDrawable().apply { cornerRadius = dp(6f).toFloat(); setColor(Xo.BG); if (active) setStroke(dp(3f), Xo.ACCENT) }
                h.itemView.findViewById<TextView>(android.R.id.text1).text = s.source.baseName
                Thumbs.bind(a, h.itemView.findViewById(android.R.id.icon), s.source.path?.let { File(it) }?.takeIf { it.canRead() }, s.source.uri, false, thumbW)
                h.itemView.setOnClickListener { dlg.dismiss(); if (s !== a.session) a.activate(s); a.selectTab(s) }
                h.itemView.findViewById<View>(android.R.id.button1).setOnClickListener {
                    a.closeDoc(s) { if (a.docs.isEmpty()) dlg.dismiss() else notifyDataSetChanged() }
                }
            }
        }
        rv.adapter = adapter
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0) {
            override fun onMove(r: RecyclerView, f: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean {
                val from = f.bindingAdapterPosition; val to = t.bindingAdapterPosition
                a.docs.add(to, a.docs.removeAt(from)); adapter.notifyItemMoved(from, to); a.rebuildTabs(); return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
        }).attachToRecyclerView(rv)
        dlg.show()
    }

    // ================================================================== Ansichtsmodus

    fun viewModeDialog() {
        val s = a.session ?: return
        val dlg = AppCompatDialog(a, R.style.Theme_PdfReader)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Xo.BG); setPadding(0, dp(12f), 0, dp(4f)) }
        fun header(t: String) = Xo.text(a, t, 18f, Xo.ACCENT).apply { setPadding(dp(18f), dp(10f), dp(18f), dp(6f)) }
        col.addView(header(tr("Ansichtsmodus")))
        val cfg = a.pages.cfg
        val modes = listOf(
            Triple(Ic.PAGE_SINGLE, tr("Einzeln"), a.pageMode && cfg.spread == 1),
            Triple(Ic.PAGE_DOUBLE, tr("Doppelt"), a.pageMode && cfg.spread == 2),
            Triple(Ic.GLASSES, tr("Lesen"), !a.pageMode),
            Triple(Ic.PAGE_COVER, tr("Umschlag"), a.pageMode && cfg.spread == 3),
        )
        val grid = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(30f), 0, dp(12f), dp(4f)) }
        for (r in 0..1) grid.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            for (cI in 0..1) {
                val (ic, label, on) = modes[r * 2 + cI]
                addView(LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(58f)
                    background = Xo.ripple(a, radiusDp = 8f); setPadding(dp(10f), 0, dp(6f), 0)
                    addView(ImageView(a).apply { setImageDrawable(LineIcon(a, ic, if (on) Xo.ACCENT else Xo.TEXT, 26f)) }, LinearLayout.LayoutParams(dp(28f), dp(28f)).apply { marginEnd = dp(12f) })
                    addView(Xo.text(a, label, 17.5f, if (on) Xo.TEXT else Xo.TEXT))
                    contentDescription = label
                    setOnClickListener {
                        dlg.dismiss()
                        when (label) {
                            tr("Lesen") -> if (s.reflowReady && s.rd.length == 0) Toast.makeText(a, tr("Keine Textebene – Lesemodus nicht möglich."), Toast.LENGTH_SHORT).show() else a.setPageMode(false)
                            else -> { a.setPageMode(true); a.applyCfg(a.pages.cfg.copy(spread = when (label) { tr("Doppelt") -> 2; tr("Umschlag") -> 3; else -> 1 })) }
                        }
                        refresh()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
        })
        col.addView(grid)
        col.addView(Xo.divider(a, 0f))
        val vert = !cfg.horizontal && cfg.continuous
        col.addView(Xo.row(a, Ic.VSCROLL, tr("Vertikales Scrollen"), trailing = MaterialSwitch(a).apply {
            isChecked = vert
            setOnCheckedChangeListener { _, on -> if (!a.pageMode) a.setPageMode(true); a.applyCfg(a.pages.cfg.copy(horizontal = !on, continuous = on)) }
        }, click = null))
        col.addView(Xo.divider(a, 0f))
        // Farbmodus
        val theme = a.prefs.theme
        val colorRow = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20f), dp(6f), dp(12f), dp(6f)); minimumHeight = dp(56f) }
        colorRow.addView(ImageView(a).apply { setImageDrawable(LineIcon(a, Ic.PALETTE, Xo.TEXT)) }, LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { marginEnd = dp(22f) })
        colorRow.addView(Xo.text(a, tr("Farbmodus"), 17f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        for ((key, ic, bg) in listOf(Triple("light", Ic.SUN, Color.WHITE), Triple("dark", Ic.MOON, Color.BLACK), Triple("sepia", Ic.TEXT_A, 0xFFF3DDBA.toInt()))) {
            val on = theme == key || (theme == "system" && key == "light")
            colorRow.addView(ImageView(a).apply {
                setImageDrawable(LineIcon(a, ic, if (key == "dark") Color.WHITE else if (key == "light") Xo.ACCENT else 0xFF5A4630.toInt(), 20f))
                scaleType = ImageView.ScaleType.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg); setStroke(dp(if (on) 3f else 1f), if (on) Xo.ACCENT else Xo.SEL) }
                contentDescription = when (key) { "light" -> tr("Hell"); "dark" -> tr("Dunkel"); else -> tr("Sepia") }
                setOnClickListener { a.prefs.sp.edit().putString("theme", key).apply(); a.applyStyle(true); a.applyPageTheme(); dlg.dismiss() }
            }, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { marginStart = dp(10f) })
        }
        col.addView(colorRow)
        col.addView(Xo.divider(a, 0f))
        col.addView(header(tr("Aktionen")))
        col.addView(Xo.row(a, Ic.ROTATE, tr("Im Uhrzeigersinn drehen"), click = { dlg.dismiss(); a.v4.org.rotateAll(90) }))
        col.addView(Xo.divider(a, 0f))
        col.addView(Xo.row(a, Ic.CROP, tr("Seiten zuschneiden"), click = { dlg.dismiss(); a.v4.org.cropAllDialog() }))
        col.addView(Xo.divider(a, 0f))
        col.addView(Xo.row(a, Ic.VIEW_SET, tr("Weitere Anzeigeeinstellungen …"), click = { dlg.dismiss(); a.dialogs.viewSheet() }))
        col.addView(LinearLayout(a).apply {
            gravity = Gravity.END
            addView(Xo.text(a, "OK", 17f, Xo.ACCENT).apply { setPadding(dp(22f), dp(14f), dp(22f), dp(14f)); background = Xo.ripple(a, radiusDp = 6f); setOnClickListener { dlg.dismiss() } })
        })
        dlg.setContentView(ScrollView(a).apply { addView(col) })
        dlg.window?.let { w ->
            w.setBackgroundDrawable(GradientDrawable().apply { setColor(Xo.BG); cornerRadius = dp(4f).toFloat() })
            w.setLayout((a.resources.displayMetrics.widthPixels * 0.88f).toInt().coerceAtMost(dp(460f)), ViewGroup.LayoutParams.WRAP_CONTENT)
            w.setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            w.attributes = w.attributes.apply { y = dp(70f) }
            w.setDimAmount(0.55f)
        }
        dlg.show()
    }

    fun panel(tab: Int): AppCompatDialog? {
        val session = a.session ?: return null
        return DocumentPanel(a, session, tab, ::refresh).show()
    }
}
