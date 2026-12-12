package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.getSystemService
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.AnnotationFilter
import open.pdfreader.ultimate.core.Geometry
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.Search
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.Prefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class DocumentPanel(
    private val a: ReaderActivity,
    private val session: DocSession,
    requestedTab: Int,
    private val onDismiss: () -> Unit,
) {
    private val dialog = AppCompatDialog(a, R.style.Theme_PdfReader)
    private val top = Xo.TopBar(a)
    private val list = RecyclerView(a).apply { layoutManager = LinearLayoutManager(a); clipToPadding = false; itemAnimator = null }
    private val empty = Xo.text(a, "", 17f, Xo.TEXT2, lines = 3).apply { gravity = Gravity.CENTER }
    /** V34 (Punkt 1): Reiter „Anhänge“ nur bei PDFs mit Anhängen (oder per Einstellung immer). */
    private val attachTab get() = a.prefs.attachmentsTabAlways || session.attachmentsLoaded?.isNotEmpty() == true
    private var tab = (if (requestedTab < 0) session.panelTab else requestedTab.coerceIn(0, TAB_ATTACHMENTS))
        .let { if (it == TAB_ATTACHMENTS && !attachTab) 1 else it }
    private var tabs: Xo.IconTabs? = null
    private var root: LinearLayout? = null
    // V32 (Punkt 7): aufgeklappte Punkte bleiben (Einstellung „Gliederung“), solange die Gliederung gleich ist
    private var branches = OutlineBranches(session.rd.outline,
        if (a.prefs.outlineKeepExpanded) session.outlineExpanded?.takeIf { it.first == session.rd.outline }?.second.orEmpty() else emptySet())
    private fun rememberExpanded() { session.outlineExpanded = session.rd.outline to branches.expanded }
    private var searchActive = false
    private var sort = 0
    private val date = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY)
    private val search = EditText(a).apply {
        hint = tr("Suchen …")
        isSingleLine = true
        visibility = View.GONE
        setBackgroundColor(Color.TRANSPARENT)
        contentDescription = tr("Seitenleiste durchsuchen")
        doAfterTextChanged { if (searchActive && dialog.isShowing) render() }
    }
    private val add = Xo.fab(a, square = false, desc = tr("Lesezeichen für die aktuelle Seite")) { dialog.dismiss(); a.dialogs.addBookmark() }
    private val export = Xo.text(a, tr("Exportieren"), 14f, 0xFF00262F.toInt()).apply {
        isAllCaps = true
        gravity = Gravity.CENTER
        setPadding(dp(14f), 0, dp(16f), 0)
        setCompoundDrawablesRelativeWithIntrinsicBounds(LineIcon(a, Ic.MARKS_EXPORT, 0xFF00262F.toInt(), 20f), null, null, null)
        compoundDrawablePadding = dp(8f)
        background = Xo.ripple(a, Xo.ACCENT, 26f)
    }

    private fun dp(value: Float) = Xo.dp(a, value)

    fun show(): AppCompatDialog {
        top.nav.setOnClickListener { if (searchActive) setSearch(false) else dialog.dismiss() }
        top.addView(search, 2, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val tabs = makeTabs()
        this.tabs = tabs
        val area = FrameLayout(a).apply {
            addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            addView(add, overlayParams(dp(58f), dp(58f)))
            addView(export, overlayParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48f)))
        }
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Xo.BG)
            fitsSystemWindows = true
            addView(this@DocumentPanel.top)
            addView(tabs)
            addView(area, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        this.root = root
        // Anhänge noch nicht gelesen: nachladen und den Reiter ggf. ergänzen
        if (session.attachmentsLoaded == null && !a.prefs.attachmentsTabAlways) a.lifecycleScope.launch {
            session.attachments()
            if (dialog.isShowing && attachTab) replaceTabs()
        }
        dialog.setContentView(root)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.setOnDismissListener { onDismiss() }
        session.panelTab = tab
        render()
        dialog.show()
        return dialog
    }

    private fun makeTabs(): Xo.IconTabs {
        val icons = mutableListOf(Ic.BOOKMARK to tr("Lesezeichen"), Ic.LIST to tr("Gliederung"), Ic.COMMENTS to tr("Anmerkungen"))
        if (attachTab) icons.add(Ic.PAPERCLIP to tr("Anhänge"))
        return Xo.IconTabs(a, icons, tab) {
            tab = it
            session.panelTab = it
            if (searchActive) search.text.clear()
            render()
        }
    }

    private fun replaceTabs() {
        val r = root ?: return
        val old = tabs ?: return
        val i = r.indexOfChild(old)
        if (i < 0) return
        val t = makeTabs()
        r.removeViewAt(i); r.addView(t, i)
        tabs = t
    }

    private fun overlayParams(w: Int, h: Int) = FrameLayout.LayoutParams(w, h, Gravity.BOTTOM or Gravity.END).apply {
        marginEnd = dp(16f); bottomMargin = dp(18f)
    }

    private fun setSearch(on: Boolean) {
        searchActive = on
        search.visibility = if (on) View.VISIBLE else View.GONE
        top.title.visibility = if (on) View.GONE else View.VISIBLE
        if (on) {
            search.requestFocus()
            search.post { a.getSystemService<InputMethodManager>()?.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT) }
        } else {
            a.getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(search.windowToken, 0)
            search.text.clear()
            search.clearFocus()
        }
        render()
    }

    private fun fold(text: String) = buildString { text.forEach { append(Search.fold(it)) } }

    private fun matches(query: String, vararg text: String) = query.isEmpty() || text.any { fold(it).contains(query) }

    private fun render() {
        val query = fold(search.text.toString().trim())
        top.actions.removeAllViews()
        if (searchActive) top.action(Ic.CLOSE, tr("Suche schließen")) { setSearch(false) }
        else top.action(Ic.SEARCH, tr("Liste durchsuchen")) { setSearch(true) }
        add.visibility = if (tab == 0) View.VISIBLE else View.GONE
        export.visibility = View.GONE
        list.setPadding(0, dp(4f), 0, if (tab == 1) dp(4f) else dp(76f))
        when (tab) {
            0 -> bookmarks(query)
            1 -> outline(query)
            2 -> {
                // V33: Textmarkierungen erscheinen in der Liste erst, wenn sie dem Text zugeordnet sind
                if (!session.reflowReady && session.unmappedAnnots > 0) a.needReflow { if (dialog.isShowing) render() }
                annotations(query)
            }
            TAB_ATTACHMENTS -> attachments(query)
        }
    }

    /** V33 (Punkte 2 und 3): Anhänge – Audio antippen = abspielen, sonst öffnen; „⋮“ für Exportieren/Zur Seite. */
    private fun attachments(query: String) {
        top.title.text = tr("Anhänge")
        val all = session.attachmentsLoaded
        if (all == null) {
            showRows({ 0 }, tr("Anhänge werden gelesen …")) { _, _ -> }
            a.lifecycleScope.launch { session.attachments(); if (dialog.isShowing && tab == TAB_ATTACHMENTS) render() }
            return
        }
        val rows = all.filter { matches(query, it.name, it.desc) }
        // V39 (PDF 4): „Bearbeiten“ wie in der Gliederung – Mehrfachauswahl, löschen, verschieben, sortieren, hinzufügen
        if (!searchActive) top.textAction(tr("Bearbeiten")) { a.attachEdit.open(session) { if (dialog.isShowing) render() } }
        export.visibility = if (all.isNotEmpty()) View.VISIBLE else View.GONE
        export.setOnClickListener { dialog.dismiss(); a.attach.exportDialog(session) }
        showRows({ rows.size }, if (all.isEmpty()) tr("Diese PDF enthält keine Anhänge.") else tr("Keine Treffer")) { row, index ->
            val item = rows[index]
            row.addView(ImageView(a).apply { setImageDrawable(LineIcon(a, if (item.isAudio) Ic.MUSIC else Ic.PAPERCLIP, Xo.TEXT2, 22f)) },
                LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginEnd = dp(14f) })
            val sub = listOfNotNull(
                item.desc.takeIf { it.isNotBlank() && it != item.name }?.replace(Regex("[\r\n]+"), " "),
                open.pdfreader.ultimate.core.Attachments.sizeText(item.size).takeIf { it.isNotEmpty() },
                item.anyPage.takeIf { it >= 0 }?.let { tr("Seite {1}", session.pageLabel(it)) },
            ).joinToString(" · ")
            val detail = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(9f), 0, dp(9f))
                addView(Xo.text(a, item.fileName, 16f, lines = 2))
                if (sub.isNotEmpty()) addView(Xo.text(a, sub, 12f, Xo.TEXT2, medium = false, lines = 2))
            }
            row.addView(detail, weighted())
            val playingNow = a.attach.playing?.id == item.id
            if (playingNow) row.addView(Xo.text(a, tr("läuft"), 12f, Xo.ACCENT))
            val more = Xo.iconButton(a, LineIcon(a, Ic.MORE, Xo.TEXT2, 19f), tr("Anhangoptionen"), 42f) { v -> a.attach.menu(v, session, item) { dialog.dismiss() } }
            row.addView(more)
            row.background = Xo.ripple(a)
            row.setOnClickListener {
                if (item.isAudio) dialog.dismiss()
                a.attach.open(session, item)
            }
            row.setOnLongClickListener { a.attach.menu(more, session, item) { dialog.dismiss() }; true }
        }
    }

    private fun showRows(size: () -> Int, emptyLabel: String, bind: (LinearLayout, Int) -> Unit) {
        empty.text = emptyLabel
        empty.setOnClickListener(null); empty.isClickable = false
        empty.visibility = if (size() == 0) View.VISIBLE else View.GONE
        list.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = size()
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                object : RecyclerView.ViewHolder(LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }) {}
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val row = holder.itemView as LinearLayout
                row.removeAllViews()
                row.setOnClickListener(null); row.isClickable = false
                row.setOnLongClickListener(null); row.isLongClickable = false
                row.background = null
                row.minimumHeight = dp(52f)
                row.setPadding(dp(16f), 0, dp(16f), 0)
                bind(row, position)
            }
        }
    }

    private fun bookmarks(query: String) {
        top.title.text = tr("Lesezeichen")
        val rows = session.bookmarks.sortedBy { it.page }.filter { matches(query, it.title, session.pageLabel(it.page)) }
        showRows({ rows.size }, if (query.isEmpty()) tr("Noch keine Lesezeichen.") else tr("Keine Treffer")) { row, index ->
            val bm = rows[index]
            row.addView(Xo.text(a, bm.title, 16f, lines = 2), weighted())
            row.addView(Xo.text(a, session.pageLabel(bm.page), 15f, Xo.TEXT2))
            fun menu(anchor: View) {
                val popup = PopupMenu(a, anchor)
                val labels = listOf(tr("Dieses Lesezeichen umbenennen"), tr("Dieses Lesezeichen löschen"), tr("Alle Lesezeichen im Dokument löschen"))
                labels.forEachIndexed { i, label -> popup.menu.add(0, i, i, label) }
                popup.setOnMenuItemClickListener {
                    when (it.itemId) {
                        0 -> a.dialogs.editTextPublic(tr("Lesezeichen umbenennen"), bm.title) { title -> session.addBookmark(bm.page, title); render() }
                        1 -> { session.removeBookmark(bm); render() }
                        2 -> MaterialAlertDialogBuilder(a).setTitle(tr("Alle Lesezeichen im Dokument löschen?"))
                            .setNegativeButton(tr("Abbrechen"), null).setPositiveButton(tr("Löschen")) { _, _ -> session.clearBookmarks(); render() }.show()
                    }
                    true
                }
                popup.show()
            }
            val more = Xo.iconButton(a, LineIcon(a, Ic.MORE, Xo.TEXT2, 19f), tr("Lesezeichenoptionen"), 42f, ::menu)
            row.addView(more)
            row.background = Xo.ripple(a)
            row.setOnClickListener { dialog.dismiss(); a.goToPage(bm.page) }
            row.setOnLongClickListener { menu(more); true }
        }
    }

    private fun outline(query: String) {
        top.title.text = tr("Gliederung")
        var visible = if (query.isEmpty()) branches.visible() else branches.entries.indices.filter {
            matches(query, branches.entries[it].title)
        }
        if (!searchActive) {
            if (branches.hasBranches) {
                val toggle = top.action(Ic.EXPAND_ALL, "") {
                    branches.toggleAll(); rememberExpanded()
                    (it as ImageView).bindOutlineToggle(branches.hasExpanded)
                    visible = branches.visible()
                    list.adapter?.notifyDataSetChanged()
                }
                toggle.bindOutlineToggle(branches.hasExpanded)
            }
            top.textAction(tr("Bearbeiten")) {
                a.v4.org.outlineEditor(branches.expanded) { expanded ->
                    branches = OutlineBranches(session.rd.outline, expanded); rememberExpanded()
                    if (dialog.isShowing) render()
                }
            }
        }
        val colors = open.pdfreader.ultimate.core.ChapterColors.entryColors(branches.entries)
        // Flache Gliederung (keine Unterpunkte): das Quadrat steht im bisher leeren Platz vor dem Titel.
        // Mit Unterpunkten: eigene schmale Farbspalte für alle Zeilen, damit die Titel bündig bleiben.
        val flat = query.isNotEmpty() || branches.entries.indices.none { branches.hasChildren(it) }
        val anyColor = colors.any { it != 0 }
        showRows({ visible.size }, if (query.isEmpty()) tr("Diese PDF hat keine Gliederung.") else tr("Keine Treffer")) { row, pos ->
            val index = visible[pos]
            val entry = branches.entries[index]
            row.setPadding(dp(4f + 16f * entry.level.coerceAtMost(7)), 0, dp(16f), 0)
            // V23 (PDF 16b): Farbquadrat – dieselbe Farbe wie die Seitenzahlen im Seitenraster
            // V32 (Punkt 6): auch für Unterpunkte (hellere Varianten der Farbe ihres Oberpunkts)
            val col = colors.getOrNull(index) ?: 0
            fun square() = android.widget.FrameLayout(a).apply {
                contentDescription = tr("Kapitelfarbe"); tag = col
                addView(View(a).apply { background = android.graphics.drawable.GradientDrawable().apply { setColor(col); cornerRadius = dp(3f).toFloat() } },
                    android.widget.FrameLayout.LayoutParams(dp(16f), dp(16f), android.view.Gravity.CENTER))
            }
            if (anyColor && flat) row.addView(if (col != 0) square() else View(a), LinearLayout.LayoutParams(dp(if (query.isEmpty()) 48f else 28f), dp(48f)))
            else if (anyColor) row.addView(if (col != 0) square() else View(a), LinearLayout.LayoutParams(dp(24f), dp(48f)))
            if (query.isEmpty() && !(anyColor && flat)) row.addView(outlineDisclosure(a, entry.title, branches.hasChildren(index), branches.isExpanded(index)) {
                branches.toggle(index); rememberExpanded()
                visible = branches.visible()
                top.actions.let { actions ->
                    (1 until actions.childCount).map { actions.getChildAt(it) }.filterIsInstance<ImageView>().firstOrNull()?.bindOutlineToggle(branches.hasExpanded)
                }
                list.adapter?.notifyDataSetChanged()
            })
            val active = entry.page >= 0 || entry.offset >= 0
            row.addView(Xo.text(a, entry.title, 16f, if (active) Xo.TEXT else Xo.DIM, lines = 2), weighted())
            row.addView(Xo.text(a, if (entry.page < 0) "–" else session.pageLabel(entry.page), 15f, Xo.TEXT2))
            if (active) {
                row.background = Xo.ripple(a)
                row.setOnClickListener {
                    dialog.dismiss()
                    if (entry.offset >= 0 && !a.pageMode) a.scrollToOffset(entry.offset) else a.goToPage(entry.page)
                }
                // V46: lange drücken – Kapitel mit KI zusammenfassen oder Fragen dazu stellen
                row.setOnLongClickListener { v ->
                    val pm = androidx.appcompat.widget.PopupMenu(a, v)
                    pm.menu.add(0, 0, 0, tr("Zusammenfassen (KI)"))
                    pm.menu.add(0, 1, 1, tr("Fragen zu diesem Kapitel (KI)"))
                    pm.setOnMenuItemClickListener { mi ->
                        dialog.dismiss()
                        if (mi.itemId == 0) a.ki.summarizeEntry(index) else a.ki.openPanel(outlineIndex = index)
                        true
                    }
                    pm.show(); true
                }
            }
        }
        // V46: ohne Gliederung direkt zur automatischen Gliederung
        if (query.isEmpty() && visible.isEmpty() && !searchActive) {
            empty.text = android.text.SpannableStringBuilder(tr("Diese PDF hat keine Gliederung.\n\n")).append(tr("Automatisch erstellen"),
                android.text.style.ForegroundColorSpan(Xo.ACCENT), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            empty.setOnClickListener { dialog.dismiss(); a.v4.org.outlineEditor(auto = true) }
        }
    }

    private data class Entry(
        val id: String, val page: Int, val y: Float, val x: Float, val title: String, val note: String, val author: String,
        val kind: String, val color: Int, val time: Long, val mark: Mark? = null, val shape: Shape? = null,
    )

    private fun entries(): List<Entry> = buildList {
        for (mark in session.marks) {
            val q = Geometry.quads(session.rd, mark.start, mark.end).entries.firstOrNull()
            val position = q?.value?.firstOrNull()
            add(Entry(mark.id, q?.key ?: session.rd.pageAt(mark.start), -(position?.get(1) ?: 0f), position?.get(0) ?: 0f,
                MarkText.of(session.rd, mark), mark.note, mark.author, mark.type.label(), mark.color,
                if (mark.created > 0) mark.created else mark.modified, mark = mark))
        }
        for (shape in session.shapes) {
            val box = shape.bounds()
            val kind = AnnotationFilter.kind(shape)
            // V34: Spoiler-Lösung nicht in der Liste verraten
            val shown = if (open.pdfreader.ultimate.core.ShapeData.spoiler(shape)) open.pdfreader.ultimate.core.ShapeData.HIDDEN else shape.text
            add(Entry(shape.id, shape.page, -box[3], box[0], shown.ifBlank { kind }, shown, shape.author,
                kind, shape.color, if (shape.created > 0) shape.created else shape.modified, shape = shape))
        }
    }

    private fun annotations(query: String) {
        top.title.text = tr("Anmerkungen")
        if (!searchActive) {
            top.action(Ic.SORT, tr("Anmerkungen sortieren")) { anchor ->
                PopupMenu(a, anchor).apply {
                    listOf(tr("Seitenposition"), tr("Neueste zuerst"), tr("Älteste zuerst")).forEachIndexed { index, label -> menu.add(0, index, index, label) }
                    setOnMenuItemClickListener { sort = it.itemId; render(); true }
                }.show()
            }
            top.action(Ic.FILTER, tr("Anmerkungen filtern")) { filters(entries()) }
        }
        val all = entries()
        val filter = session.annotationFilter
        val shown = all.filter { filter.inList(it.kind, it.color) && matches(query, it.title, it.note, it.author) }.sortedWith(when (sort) {
            1 -> compareBy<Entry> { it.page }.thenByDescending { it.time }.thenBy { it.y }
            2 -> compareBy<Entry> { it.page }.thenBy { it.time }.thenBy { it.y }
            else -> compareBy({ it.page }, { it.y }, { it.x })
        })
        export.visibility = if (shown.isNotEmpty()) View.VISIBLE else View.GONE
        export.setOnClickListener { dialog.dismiss(); a.dialogs.summaryExport(shown.map { it.id }.toSet()) }
        val rows = buildList<Pair<Int, Entry?>> {
            for ((page, items) in shown.groupBy { it.page }) {
                add(page to null)
                items.forEach { add(page to it) }
            }
        }
        showRows({ rows.size }, if (all.isEmpty()) tr("Dieses Dokument enthält keine Anmerkungen.") else tr("Keine Treffer")) { row, index ->
            val (page, item) = rows[index]
            if (item == null) {
                row.minimumHeight = dp(32f)
                row.addView(Xo.text(a, tr("Seite {1}", session.pageLabel(page)), 14f))
            } else {
                val icon = when {
                    item.mark != null -> Ic.HIGHLIGHTER
                    item.shape?.kind == open.pdfreader.ultimate.core.ShapeKind.IMAGE -> Ic.IMAGE
                    item.shape?.kind == open.pdfreader.ultimate.core.ShapeKind.SIGNATURE -> Ic.SIGN
                    else -> Ic.COMMENT
                }
                row.addView(ImageView(a).apply { setImageDrawable(LineIcon(a, icon, item.color or 0xFF000000.toInt(), 19f)) },
                    LinearLayout.LayoutParams(dp(24f), dp(22f)).apply { marginEnd = dp(16f) })
                val detail = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(Xo.text(a, item.title.replace(Regex("[\r\n]+"), " "), 16f))
                    addView(Xo.text(a, if (item.time > 0) date.format(Date(item.time)) else item.kind, 12f, Xo.TEXT2, medium = false))
                }
                row.addView(detail, weighted())
                row.background = Xo.ripple(a)
                row.setOnClickListener {
                    dialog.dismiss()
                    item.mark?.let(a.dialogs::goToMark)
                    item.shape?.let(a.dialogs::goToShape)
                }
                row.setOnLongClickListener { deletionMenu(row, item, all); true }
            }
        }
    }

    private fun deletionMenu(anchor: View, source: Entry, all: List<Entry>) {
        val labels = listOf(tr("Diese Anmerkung löschen"), tr("Alle Anmerkungen auf der Seite löschen"), tr("Alle Anmerkungen im Dokument löschen"))
        PopupMenu(a, anchor).apply {
            labels.forEachIndexed { i, label -> menu.add(0, i, i, label) }
            setOnMenuItemClickListener {
                val ids = when (it.itemId) {
                    0 -> listOf(source.id)
                    1 -> all.filter { row -> row.page == source.page }.map { row -> row.id }
                    else -> all.map { row -> row.id }
                }
                MaterialAlertDialogBuilder(a).setTitle(labels[it.itemId] + "?")
                    .setNegativeButton(tr("Abbrechen"), null).setPositiveButton(tr("Löschen")) { _, _ ->
                        a.clearAllSelections()
                        session.deleteMany(ids)
                        render()
                    }.show()
                true
            }
        }.show()
    }

    private fun filters(entries: List<Entry>) {
        val dlg = AppCompatDialog(a, R.style.Theme_PdfReader)
        val filterTop = Xo.TopBar(a).apply { title.text = tr("Filter Anmerkungen"); nav.setOnClickListener { dlg.dismiss() } }
        val content = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        content.addView(filterTop)
        content.addView(android.widget.ScrollView(a).apply { addView(list) })
        var filter = session.annotationFilter
        fun apply() {
            session.setAnnotationFilter(filter)
            a.applyAnnotationFilter()
            render()
        }
        fun build() {
            list.removeAllViews()
            val radios = android.widget.RadioGroup(a)
            for (mode in AnnotationFilter.Mode.entries) radios.addView(com.google.android.material.radiobutton.MaterialRadioButton(a).apply {
                id = View.generateViewId()
                text = mode.label
                minHeight = dp(44f)
                setPadding(dp(14f), 0, dp(14f), 0)
                isChecked = mode == filter.mode
                setOnClickListener { filter = filter.copy(mode = mode); apply(); build() }
            })
            list.addView(radios)
            list.addView(Xo.section(a, tr("Typen")))
            val canPick = filter.mode == AnnotationFilter.Mode.BOTH || filter.mode == AnnotationFilter.Mode.LIST
            for (kind in entries.map { it.kind }.distinct()) list.addView(MaterialCheckBox(a).apply {
                text = kind; isEnabled = canPick; isChecked = kind in filter.types
                setPadding(dp(14f), 0, dp(14f), 0)
                setOnClickListener { filter = filter.copy(types = if (isChecked) filter.types + kind else filter.types - kind); apply() }
            })
            list.addView(Xo.section(a, tr("Farbe")))
            val colors = com.google.android.material.chip.ChipGroup(a).apply { setPadding(dp(12f), 0, dp(12f), dp(16f)) }
            for (color in entries.map { it.color and 0xFFFFFF }.distinct()) colors.addView(com.google.android.material.chip.Chip(a).apply {
                text = Prefs.colorName(color)
                isCheckable = true; isChecked = color in filter.colors; isEnabled = canPick
                chipIcon = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(color or 0xFF000000.toInt()); setSize(dp(14f), dp(14f))
                }
                setOnClickListener { filter = filter.copy(colors = if (isChecked) filter.colors + color else filter.colors - color); apply() }
            })
            list.addView(colors)
        }
        filterTop.textAction(tr("Zurücksetzen")) { filter = AnnotationFilter(); apply(); build() }
        build()
        dlg.setContentView(content)
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dlg.show()
    }

    private fun weighted() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) }

    companion object {
        /** V33: Registerkarte „Anhänge“ */
        const val TAB_ATTACHMENTS = 3
    }
}
