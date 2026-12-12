package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.core.Chapters
import open.pdfreader.ultimate.core.OutlineEntry
import open.pdfreader.ultimate.core.pagesText
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.FileStore
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.core.PageOps.ONode
import open.pdfreader.ultimate.io.DocSession

internal class OutlineEditor(
    private val activity: ReaderActivity,
    private val session: DocSession,
    initialOutline: List<OutlineEntry>,
    private val nodes: MutableList<ONode>,
    expanded: Set<Int>?,
    private val onFinished: (Set<Int>) -> Unit,
) {
    private val ui = UiKit(activity)
    private val dialog = AppCompatDialog(activity, R.style.Theme_PdfReader)
    private val top = Xo.TopBar(activity)
    private val list = RecyclerView(activity).apply { layoutManager = LinearLayoutManager(activity); itemAnimator = null }
    private val empty = Xo.text(activity, tr("Diese PDF hat keine Gliederung."), 18f, lines = 4).apply {
        gravity = Gravity.CENTER
        // V46: direkt zur automatischen Gliederung
        text = android.text.SpannableStringBuilder(tr("Diese PDF hat keine Gliederung.\n\n")).append(tr("Automatisch erstellen"),
            android.text.style.ForegroundColorSpan(Xo.ACCENT), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setOnClickListener { autoCreate() }
    }
    private val opened = allRows().mapNotNullTo(mutableSetOf()) { row ->
        row.node.takeIf { expanded?.contains(it.originalIndex) ?: it.open }
    }
    private val selection = linkedSetOf<ONode>()
    /** V32: Stand der Gliederung im Dokument, auf dem die Bearbeitung aufbaut (wird nach jedem Speichern nachgeführt). */
    private var baseline: List<OutlineEntry> = initialOutline
    private var changed = false
    private var saving = false
    private val adapter = RowsAdapter()
    private val toggle = top.action(Ic.EXPAND_ALL, "") { toggleAll() }
    /** V46: Gliederung automatisch erstellen (Überschriften erkennen, optional mit KI). */
    private val autoBtn = top.action(Ic.KI_OUTLINE, tr("Gliederung automatisch erstellen")) { autoCreate() }
    /** V32 (Punkt 5): alle Gliederungspunkte nach Seitenzahl aufsteigend sortieren (je Ebene, Unterpunkte bleiben beim Oberpunkt). */
    private val sortByPage = top.action(Ic.SORT, tr("Nach Seitenzahl sortieren")) { sortByPage() }
    private val done = top.textAction(tr("Fertig")) { save() }
    private val add = action(Ic.PLUS, tr("Hinzufügen")) { entryDialog(null) }
    private val edit = action(Ic.PAGES_EDIT, tr("Bearbeiten")) { selection.singleOrNull()?.let(::entryDialog) }
    private val move = action(Ic.MOVE, tr("Bewegen"), ::destinationDialog)
    private val delete = action(Ic.TRASH, tr("Löschen"), ::confirmDelete)
    /** V46: gewählte Punkte (ohne Auswahl: Ebene wählen) mit KI zusammenfassen – je Punkt eine Haftnotiz. */
    private val summarize = action(Ic.KI_SUMMARY, tr("Zusammen-\nfassen")) { summarizeSelected() }
    /** V46: Meldung der letzten automatischen Gliederung (für Tests). */
    var lastAutoNote: String? = null
    /** V46: Editor-Fenster (für Tests). */
    internal val window: AppCompatDialog get() = dialog
    internal val nodeCount: Int get() = allRows().size

    private data class Row(val node: ONode, val siblings: MutableList<ONode>, val depth: Int)
    private data class Display(val row: Row, val title: String, val selection: Boolean, val branches: Boolean, val expanded: Boolean)

    private val drag = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        override fun isLongPressDragEnabled() = false
        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
        override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
            val source = adapter.rows.getOrNull(from.bindingAdapterPosition)?.row ?: return false
            val target = adapter.rows.getOrNull(to.bindingAdapterPosition)?.row ?: return false
            return reorder(source, target, from.bindingAdapterPosition < to.bindingAdapterPosition)
        }
    })

    fun show(auto: Boolean = false) {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Xo.BG)
            addView(this@OutlineEditor.top)
            addView(FrameLayout(activity).apply {
                addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                for (button in listOf(add, edit, move, delete, summarize)) {
                    addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                }
            })
        }
        top.nav.setOnClickListener { close() }
        dialog.onBackPressedDispatcher.addCallback(object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = close()
        })
        list.adapter = adapter
        drag.attachToRecyclerView(list)
        refresh()
        dialog.setContentView(root)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dialog.show()
        if (auto) list.post { autoCreate() }
    }

    /**
     * V46: Gliederung automatisch erstellen. Das Ergebnis kommt als Entwurf in den Editor (noch nicht in der PDF);
     * „Verwerfen“ stellt den vorigen Stand wieder her, „Fertig“ bzw. „Zurück“ speichert wie jede andere Änderung.
     */
    fun autoCreate() {
        if (saving) return
        val count = allRows().size
        activity.ki.autoOutline(count) { created, mode, note ->
            if (!dialog.isShowing) return@autoOutline
            val before = nodes.toList()
            val wasChanged = changed
            val merged = open.pdfreader.ultimate.core.AutoOutline.merge(nodes, created, mode)
            nodes.clear(); nodes.addAll(merged)
            selection.clear()
            fun open(l: List<ONode>) { for (n in l) { if (n.children.isNotEmpty()) opened.add(n); open(n.children) } }
            open(created)
            changed = true
            lastAutoNote = note
            refresh()
            com.google.android.material.snackbar.Snackbar.make(list, tr("{1} – prüfen, dann „Fertig“.", note), 10_000)
                .setBackgroundTint(Xo.SURFACE).setTextColor(Xo.TEXT).setActionTextColor(Xo.ACCENT)
                .setAction(tr("Verwerfen")) { nodes.clear(); nodes.addAll(before); changed = wasChanged; refresh() }.show()
        }
    }

    /** V46: gewählte Gliederungspunkte zusammenfassen (Änderungen im Editor werden vorher gespeichert). */
    private fun summarizeSelected() {
        if (selection.isEmpty()) { activity.ki.summarizeAllDialog(); return }
        val run = {
            val idx = selectionRoots().mapNotNull { it.node.originalIndex.takeIf { i -> i >= 0 } }.toSet()
            activity.ki.ready(tr("Zusammenfassen")) { s ->
                val secs = open.pdfreader.ultimate.core.KiText.sections(s.rd).filter { it.index in idx && it.length > 0 }
                when {
                    secs.isEmpty() -> android.widget.Toast.makeText(activity, tr("Zu den gewählten Punkten gehört kein Text."), android.widget.Toast.LENGTH_LONG).show()
                    secs.size == 1 -> activity.ki.summarizeEntry(secs[0].index)
                    else -> activity.ki.summarizeSections(secs)
                }
            }
        }
        if (changed) persist { run() } else run()
    }

    private fun dp(value: Float) = Xo.dp(activity, value)

    private fun action(icon: Ic, label: String, click: () -> Unit) = Xo.text(activity, label, 12f, lines = 2).apply {
        minimumHeight = dp(62f)
        gravity = Gravity.CENTER
        setPadding(dp(3f), dp(7f), dp(3f), dp(7f))
        compoundDrawablePadding = dp(2f)
        setCompoundDrawablesWithIntrinsicBounds(null, LineIcon(activity, icon, Xo.TEXT, 22f), null, null)
        background = Xo.ripple(activity)
        setOnClickListener { if (!saving) click() }
    }

    private fun allRows(expandedOnly: Boolean = false): List<Row> = buildList {
        val stack = ArrayDeque<Row>()
        fun push(level: MutableList<ONode>, depth: Int) {
            for (i in level.indices.reversed()) stack.addLast(Row(level[i], level, depth))
        }
        push(nodes, 0)
        while (stack.isNotEmpty()) {
            val row = stack.removeLast()
            add(row)
            if (!expandedOnly || row.node in opened) push(row.node.children, row.depth + 1)
        }
    }

    private fun contains(node: ONode, target: ONode): Boolean {
        val pending = ArrayDeque<ONode>().apply { add(node) }
        while (pending.isNotEmpty()) {
            val next = pending.removeLast()
            if (next === target) return true
            pending.addAll(next.children)
        }
        return false
    }

    /** A selected parent carries its descendants even if some of them are also selected. */
    private fun selectionRoots() = allRows().filter { row ->
        row.node in selection && selection.none { it !== row.node && contains(it, row.node) }
    }

    private fun reorder(source: Row, target: Row, after: Boolean): Boolean {
        if (saving || contains(source.node, target.node)) return false
        val oldIndex = source.siblings.indexOf(source.node)
        val targetIndex = target.siblings.indexOf(target.node)
        if (oldIndex < 0 || targetIndex < 0) return false
        var index = targetIndex + if (after) 1 else 0
        if (source.siblings === target.siblings && oldIndex < index) index--
        if (source.siblings === target.siblings && index == oldIndex) return false
        source.siblings.removeAt(oldIndex)
        target.siblings.add(index, source.node)
        changed = true
        refresh()
        return true
    }

    private fun toggleAll() {
        if (saving) return
        if (opened.isNotEmpty()) opened.clear()
        else allRows().mapNotNullTo(opened) { it.node.takeIf { n -> n.children.isNotEmpty() } }
        refresh()
    }

    private fun refresh() {
        opened.removeAll { it.children.isEmpty() }
        val next = allRows(expandedOnly = true).map { r ->
            Display(r, r.node.title, r.node in selection, r.node.children.isNotEmpty(), r.node in opened)
        }
        adapter.show(next)
        empty.visibility = if (next.isEmpty()) View.VISIBLE else View.GONE
        top.title.text = if (saving) tr("Wird gespeichert …") else if (selection.isEmpty()) tr("Gliederung bearbeiten") else tr("{1} ausgewählt", selection.size)
        toggle.visibility = if (nodes.any { it.children.isNotEmpty() }) View.VISIBLE else View.GONE
        toggle.bindOutlineToggle(opened.isNotEmpty())
        for ((button, available) in listOf(add to true, edit to (selection.size == 1), move to selection.isNotEmpty(), delete to selection.isNotEmpty())) {
            button.isEnabled = available && !saving
            button.alpha = if (button.isEnabled) 1f else 0.4f
        }
        done.isEnabled = !saving
        sortByPage.visibility = if (allRows().size > 1) View.VISIBLE else View.GONE
        autoBtn.isEnabled = !saving
        summarize.isEnabled = !saving; summarize.alpha = if (saving) 0.4f else 1f
        sortByPage.isEnabled = !saving
    }

    private fun select(node: ONode) {
        if (saving) return
        if (!selection.remove(node)) selection.add(node)
        refresh()
    }

    private inner class RowsAdapter : RecyclerView.Adapter<RowsAdapter.Holder>() {
        var rows = emptyList<Display>()
            private set

        fun show(next: List<Display>) {
            val previous = rows
            rows = next
            DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = previous.size
                override fun getNewListSize() = next.size
                override fun areItemsTheSame(old: Int, new: Int) = previous[old].row.node === next[new].row.node
                override fun areContentsTheSame(old: Int, new: Int): Boolean {
                    val a = previous[old]
                    val b = next[new]
                    return a.row.depth == b.row.depth && a.title == b.title && a.selection == b.selection &&
                        a.branches == b.branches && a.expanded == b.expanded
                }
            }).dispatchUpdatesTo(this)
        }

        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = Holder(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56f)
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val state = rows[position]
            val (node, siblings, depth) = state.row
            val row = holder.row
            row.removeAllViews()
            row.background = Xo.ripple(activity, if (state.selection) Xo.SEL else Color.TRANSPARENT)
            row.setPadding(dp(4f), 0, dp(4f), 0)
            row.addView(MaterialCheckBox(activity).apply {
                isChecked = state.selection
                contentDescription = node.title
                setOnClickListener { select(node) }
            }, LinearLayout.LayoutParams(dp(46f), dp(48f)))
            row.addView(View(activity), LinearLayout.LayoutParams(dp(12f * depth.coerceAtMost(6)), 1))
            row.addView(outlineDisclosure(activity, node.title, state.branches, state.expanded) {
                if (!saving) {
                    if (!opened.remove(node)) opened.add(node)
                    refresh()
                }
            })
            row.addView(Xo.text(activity, node.title, 16f, lines = 2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Xo.iconButton(activity, LineIcon(activity, Ic.DOTS6, Xo.TEXT2, 19f), tr("{1} verschieben", node.title)) {
                if (!saving) {
                    selectOnly(node)
                    destinationDialog()
                }
            }.apply {
                setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN && !saving) drag.startDrag(holder)
                    false
                }
                for ((label, delta) in listOf(tr("Nach oben") to -1, tr("Nach unten") to 1)) {
                    androidx.core.view.ViewCompat.addAccessibilityAction(this, label) { _, _ ->
                        val index = siblings.indexOf(node)
                        val target = siblings.getOrNull(index + delta)
                        target != null && reorder(state.row, Row(target, siblings, depth), delta > 0)
                    }
                }
            })
            row.setOnClickListener { select(node) }
        }

        inner class Holder(val row: LinearLayout) : RecyclerView.ViewHolder(row)
    }

    private fun selectOnly(node: ONode) {
        selection.clear()
        selection.add(node)
        refresh()
    }

    private fun entryDialog(node: ONode?) {
        val pageCount = session.pageBoxes.size
        val current = activity.currentPage().coerceAtLeast(0)
        // V32 (Punkte 1, 2): neuer Eintrag mit leerem Titel bzw. der gewählten Vorlage (Einstellungen › Gliederung)
        val title = ui.edit(node?.title ?: OutlineTitles.titleFor(activity, session, current, nodes.size + 1), tr("Titel"))
        title.setSelection(title.text.length)
        val target = ui.edit((node?.page ?: current).takeIf { it >= 0 }?.let { "${it + 1}" }.orEmpty(),
            tr("Seitenzahl (1–{1})", pageCount), InputType.TYPE_CLASS_NUMBER)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24f), dp(8f), dp(24f), 0)
            addView(title)
            addView(target)
        }
        val prompt = MaterialAlertDialogBuilder(activity).setTitle(if (node == null) tr("Eintrag hinzufügen") else tr("Eintrag bearbeiten"))
            .setView(content).setNegativeButton(tr("Abbrechen"), null).setPositiveButton("OK", null).show()
        prompt.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val text = title.text.toString().trim()
            val number = target.text.toString().trim()
            val page = number.toIntOrNull()?.takeIf { it in 1..pageCount }?.minus(1)
            if (text.isEmpty()) {
                title.error = tr("Titel eingeben")
                return@setOnClickListener
            }
            if (page == null && number.isNotEmpty()) {
                target.error = tr("Seitenzahl von 1 bis {1} eingeben", pageCount)
                return@setOnClickListener
            }
            val destination = page ?: -1
            if (node == null) {
                nodes.add(ONode(text, destination))
                changed = true
            } else if (node.title != text || node.page != destination) {
                node.title = text
                if (node.page != destination) node.yFromTop = null   // V46: neues Ziel = Seitenanfang
                node.page = destination
                changed = true
            }
            prompt.dismiss()
            refresh()
            // V32 (Punkt 3): „OK“ speichert sofort
            persist()
        }
    }

    /** V32 (Punkt 5): je Ebene nach Seitenzahl aufsteigend; Einträge ohne Ziel ans Ende; gleiche Seiten behalten ihre Reihenfolge. */
    private fun sortByPage() {
        if (saving) return
        fun sorted(level: MutableList<ONode>): Boolean {
            val before = level.toList()
            val after = before.sortedWith(compareBy { if (it.page < 0) Int.MAX_VALUE else it.page })
            level.clear(); level.addAll(after)
            var moved = before != after
            for (n in level) if (sorted(n.children)) moved = true
            return moved
        }
        if (!sorted(nodes)) {
            android.widget.Toast.makeText(activity, tr("Die Gliederung ist bereits nach Seitenzahl sortiert."), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        changed = true
        refresh()
        persist { android.widget.Toast.makeText(activity, tr("Gliederung nach Seitenzahl sortiert und gespeichert."), android.widget.Toast.LENGTH_SHORT).show() }
    }

    private fun destinationDialog() {
        val moving = selectionRoots()
        if (moving.isEmpty()) return
        val excluded = moving.map { it.node }.toSet()
        val path = ArrayDeque<ONode>()
        val breadcrumb = Xo.text(activity, tr("Oberste Ebene"), 17f, lines = 2).apply { setPadding(dp(24f), dp(12f), dp(24f), dp(12f)) }
        val choices = ListView(activity)
        val emptyChoices = Xo.text(activity, tr("Keine Untereinträge"), 16f).apply { gravity = Gravity.CENTER }
        var available = emptyList<ONode>()
        fun showLevel() {
            val current = path.lastOrNull()
            breadcrumb.text = if (current == null) tr("Oberste Ebene") else "‹  ${current.title}"
            breadcrumb.isClickable = current != null
            available = (current?.children ?: nodes).filterNot { it in excluded }
            choices.adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1, available.map { it.title })
            emptyChoices.visibility = if (available.isEmpty()) View.VISIBLE else View.GONE
        }
        breadcrumb.setOnClickListener { if (path.isNotEmpty()) { path.removeLast(); showLevel() } }
        choices.setOnItemClickListener { _, _, index, _ -> path.addLast(available[index]); showLevel() }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(breadcrumb)
            addView(FrameLayout(activity).apply {
                addView(choices, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                addView(emptyChoices, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                dp((activity.resources.configuration.screenHeightDp * 0.5f).coerceIn(96f, 420f))))
        }
        showLevel()
        MaterialAlertDialogBuilder(activity).setTitle(tr("Eintrag verschieben nach")).setView(content)
            .setNegativeButton(tr("Abbrechen"), null).setPositiveButton(tr("Bewegen")) { _, _ ->
                val parent = path.lastOrNull()
                val destination = parent?.children ?: nodes
                moving.forEach { it.siblings.remove(it.node) }
                destination.addAll(moving.map { it.node })
                opened.addAll(path)
                selection.clear()
                changed = true
                refresh()
            }.show()
    }

    /**
     * Löschen-Dialog. V26 (PDF 2): zusätzlich „Auch Seiten löschen“ (Gliederungspunkt + zugeordnete Seiten) und
     * „Kapitel exportieren und löschen“ (Seiten des Kapitels als neue PDF mit dem Kapitelnamen speichern, danach
     * Gliederungspunkt und Seiten aus dieser PDF löschen). Welche Seiten dazugehören, bestimmt [Chapters].
     */
    private fun confirmDelete() {
        if (selectionRoots().isEmpty()) return
        // V41 (PDF 2a/2b): erst den Text der PDF vorbereiten – ohne ihn sind keine Seiten zuzuordnen
        activity.withReadingText(tr("Seiten werden zugeordnet …")) { if (dialog.isShowing) confirmDeleteNow() }
    }

    /**
     * V41: Stand der Gliederung nachführen, wenn sich nur die Textstellen geändert haben (Lesemodus-Text inzwischen
     * vorbereitet) – Titel, Ebenen und Seiten gleich. Rückgabe: Bearbeitung baut auf dem aktuellen Stand auf.
     */
    private fun syncBaseline(): Boolean {
        val cur = session.rd.outline
        if (cur == baseline) return true
        val same = cur.size == baseline.size && cur.indices.all { cur[it].title == baseline[it].title && cur[it].level == baseline[it].level && cur[it].page == baseline[it].page }
        if (same) baseline = cur
        return same
    }

    private fun confirmDeleteNow() {
        val selected = selectionRoots()
        if (selected.isEmpty()) return
        val n = session.pageBoxes.size
        val outlineOk = syncBaseline()
        val plan = pagePlan(selected)
        val canPages = outlineOk && plan.pages.isNotEmpty() && plan.pages.size < n
        val exports = if (canPages) selected.map { it to chapterPages(it) }.filter { it.second.isNotEmpty() } else emptyList()
        // V34 (Punkt 2): nur exportieren – geht auch, wenn das Kapitel alle Seiten umfasst
        val exportsOnly = if (outlineOk) selected.map { it to chapterPages(it) }.filter { it.second.isNotEmpty() } else emptyList()
        val msg = buildString {
            append(tr("Ausgewählte Gliederungspunkte und ihre Unterpunkte löschen?"))
            append("\n\n")
            when {
                !outlineOk -> append(tr("Seiten lassen sich gerade nicht zuordnen – die Gliederung wurde zwischenzeitlich geändert."))
                plan.pages.isEmpty() -> append(tr("Diesen Punkten sind keine ganzen Seiten zugeordnet."))
                plan.pages.size >= n -> append(tr("Alle Seiten gehören dazu – mindestens eine Seite muss bleiben."))
                else -> {
                    append(tr("Zugeordnete Seiten: {1} ({2} {3}).", pagesText(plan.pages), plan.pages.size, if (plan.pages.size == 1) tr("Seite") else tr("Seiten")))
                    if (plan.shared.isNotEmpty()) append(tr(" {1} beim Löschen erhalten – dort steht auch ein anderes Kapitel; beim Export {2} dabei.", if (plan.shared.size == 1) tr("Seite {1} bleibt", plan.shared[0] + 1) else tr("Seiten {1} bleiben", pagesText(plan.shared)), if (plan.shared.size == 1) "ist sie" else "sind sie"))
                }
            }
        }
        lateinit var d: androidx.appcompat.app.AlertDialog
        fun extra(label: String, enabled: Boolean, click: () -> Unit) = com.google.android.material.button.MaterialButton(activity, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = label; isAllCaps = false; isEnabled = enabled
            setTextColor(if (enabled) Xo.ACCENT else Xo.TEXT2)
            setOnClickListener { d.dismiss(); click() }
        }
        val buttons = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            setPadding(dp(16f), dp(4f), dp(16f), 0)
            addView(extra(tr("Auch Seiten löschen"), canPages) { deleteWithPages(selected, plan) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END })
            addView(extra(tr("Kapitel exportieren und löschen"), exports.isNotEmpty()) { exportAndDelete(selected, plan, exports) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END })
            addView(extra(tr("Kapitel exportieren"), exportsOnly.isNotEmpty()) { exportChapters(exportsOnly) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END })
        }
        d = MaterialAlertDialogBuilder(activity).setTitle(if (selected.size == 1) tr("Eintrag löschen") else tr("Einträge löschen"))
            .setMessage(msg)
            .setView(buttons)
            .setNegativeButton(tr("Abbrechen"), null).setPositiveButton(tr("Löschen")) { _, _ ->
                removeFromTree(selected)
            }.create()
        lastDialog = d
        d.show()
    }

    private fun removeFromTree(selected: List<Row>) {
        selected.forEach { it.siblings.remove(it.node) }
        val remaining = allRows().map { it.node }.filter { it.children.isNotEmpty() }.toSet()
        opened.retainAll(remaining)
        selection.clear()
        changed = true
        refresh()
    }

    /** Ursprüngliche Gliederungs-Indizes eines Punktes samt (im Editor sichtbaren) Unterpunkten. */
    private fun subtreeIndices(node: ONode, out: MutableSet<Int> = HashSet()): MutableSet<Int> {
        if (node.originalIndex >= 0) out.add(node.originalIndex)
        node.children.forEach { subtreeIndices(it, out) }
        return out
    }

    private fun pagePlan(rows: List<Row>): Chapters.Plan {
        if (!syncBaseline()) return Chapters.Plan(emptyList(), emptySet(), emptyList())
        val chosen = HashSet<Int>().also { set -> rows.forEach { subtreeIndices(it.node, set) } }
        return Chapters.plan(session.rd, baseline, session.pageBoxes.size, chosen, descendants = false)
    }

    /** Alle Seiten mit Text des Kapitels (auch Seiten, die es mit einem anderen Kapitel teilt) – für den Export. */
    private fun chapterPages(row: Row): List<Int> = pagePlan(listOf(row)).let { (it.pages + it.shared).distinct().sorted() }

    /** Gliederungspunkte und ihre Seiten in einem Umbau löschen; bisherige Änderungen im Editor werden mitgespeichert. */
    private fun deleteWithPages(selected: List<Row>, plan: Chapters.Plan, exported: Int = 0) {
        if (saving) return
        if (!syncBaseline()) {
            MaterialAlertDialogBuilder(activity).setTitle(tr("Gliederung wurde zwischenzeitlich geändert"))
                .setMessage(tr("Schließe den Editor und öffne die aktuelle Gliederung erneut.")).setPositiveButton("OK", null).show()
            return
        }
        val n = session.pageBoxes.size
        val gone = plan.pages.toHashSet()
        if (gone.isEmpty() || gone.size >= n) return
        removeFromTree(selected)
        val keep = (0 until n).filter { it !in gone }.map { PageOps.Item(PageOps.Src.Own(it)) }
        val label = (if (exported > 0) tr("Kapitel exportiert, ") else "") + if (gone.size == 1) tr("1 Seite gelöscht") else tr("{1} Seiten gelöscht", gone.size)
        saving = true
        refresh()
        activity.lifecycleScope.launch {
            // danach dort weiterlesen, wo das gelöschte Kapitel stand
            activity.pageAfterReload = plan.pages.first().coerceAtMost(n - gone.size - 1)
            val ok = try {
                session.restructure(label) { doc ->
                    check(session.rd.outline == baseline)
                    PageOps.writeOutline(doc, nodes)
                    PageOps.apply(doc, keep) { DebugLog.i(it) }
                }
            } finally { activity.pageAfterReload = null }
            saving = false
            if (ok) {
                DebugLog.i("Gliederung: $label (${pagesText(plan.pages)})")
                finish()
            } else {
                refresh()
                MaterialAlertDialogBuilder(activity).setTitle(tr("Seiten konnten nicht gelöscht werden"))
                    .setMessage(tr("Die Gliederungspunkte sind im Editor entfernt; mit „Fertig“ wird nur die Gliederung gespeichert."))
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    /** Dateiname aus dem Kapitelnamen (ohne „.pdf“). */
    private fun fileBase(title: String, i: Int) =
        FileStore.safeName(title.replace(Regex("\\s+"), " ")).trim().trimEnd('.').take(120).ifBlank { tr("Kapitel {1}", i + 1) }

    /** Kapitel als eigene PDFs speichern, danach (nur wenn alles geklappt hat) Punkte und Seiten löschen. */
    private fun exportAndDelete(selected: List<Row>, plan: Chapters.Plan, chapters: List<Pair<Row, List<Int>>>) =
        exportChapters(chapters) { n -> deleteWithPages(selected, plan, exported = n) }

    /**
     * V34 (Punkt 2): Kapitel als eigene PDFs speichern (wie „Kapitel exportieren und löschen“), ohne Gliederungspunkt
     * oder Seiten zu löschen; [then] = danach (nur bei Erfolg) mit der Anzahl der Dateien.
     */
    private fun exportChapters(chapters: List<Pair<Row, List<Int>>>, then: ((Int) -> Unit)? = null) {
        if (saving || chapters.isEmpty()) return
        val names = ArrayList<String>()
        for ((i, c) in chapters.withIndex()) {
            var b = fileBase(c.first.node.title, i); var k = 2
            while (b in names) b = fileBase(c.first.node.title, i) + " ($k)".also { k++ }
            names.add(b)
        }
        fun write(targets: List<android.net.Uri>) {
            saving = true
            refresh()
            activity.lifecycleScope.launch {
                val ok = try {
                    val src = session.snapshot(java.io.File(java.io.File(activity.cacheDir, "work").apply { mkdirs() }, "kapitel_src.pdf"))
                    withContext(Dispatchers.IO) {
                        for ((i, uri) in targets.withIndex()) activity.contentResolver.openOutputStream(uri, "wt")!!.use { out ->
                            exportChapter(src, chapters[i].first.node, chapters[i].second, out)
                        }
                    }
                    src.delete()
                    for (uri in targets) {
                        val ds = withContext(Dispatchers.IO) { DocSource.from(activity, uri) }
                        FileStore.addProcessed(activity, ds, tr("Kapitel exportiert"))
                        DebugLog.i("Kapitel exportiert: ${ds.name}")
                    }
                    true
                } catch (e: Exception) {
                    DebugLog.e("Kapitel exportieren", e)
                    MaterialAlertDialogBuilder(activity).setTitle(tr("Export fehlgeschlagen"))
                        .setMessage(tr("Es wurde nichts gelöscht.\n\n{1}", e.message ?: e.javaClass.simpleName)).setPositiveButton("OK", null).show()
                    false
                }
                saving = false
                if (!ok) { refresh(); return@launch }
                if (then != null) { then(targets.size); return@launch }
                refresh()
                val what = if (targets.size == 1) tr("Kapitel exportiert: {1}.pdf", names[0]) else tr("{1} Kapitel exportiert", targets.size)
                lastExportNotice = what
                android.widget.Toast.makeText(activity, tr("{1} – Gliederung und Seiten bleiben unverändert.", what), android.widget.Toast.LENGTH_LONG).show()
            }
        }
        if (chapters.size == 1) { activity.createDocument(names[0] + ".pdf") { write(listOf(it)) }; return }
        fun intoDir(dir: androidx.documentfile.provider.DocumentFile) {
            val uris = names.map { dir.createFile("application/pdf", it)?.uri }
            if (uris.any { it == null }) {
                MaterialAlertDialogBuilder(activity).setTitle(tr("Export fehlgeschlagen")).setMessage(tr("Im gewählten Ordner konnten keine Dateien angelegt werden. Es wurde nichts gelöscht."))
                    .setPositiveButton("OK", null).show()
                return
            }
            write(uris.filterNotNull())
        }
        SaveTarget.directDir(activity, session.source.path)?.let { intoDir(it); return }
        activity.folderPicked = { tree -> androidx.documentfile.provider.DocumentFile.fromTreeUri(activity, tree)?.let { intoDir(it) } }
        activity.pickFolder.launch(null)
    }

    /** V32 (Punkt 3): „Zurück“ speichert ohne Nachfrage (statt „Änderungen verwerfen?“). */
    private fun close() = save()

    /** V33: „Zurück“/„Fertig“ während des Speicherns wird nicht mehr verschluckt, sondern direkt danach ausgeführt. */
    private var closeWhenSaved = false

    private fun finish() {
        if (!dialog.isShowing) return
        dialog.dismiss()
        // V33: die Datei wird erst nach dem Bearbeiten geschrieben (im Hintergrund)
        if (session.outlinePending) session.requestSave(300)
        onFinished(allRows().mapIndexedNotNull { index, row -> index.takeIf { row.node in opened } }.toSet())
    }

    private fun save() {
        if (saving) { closeWhenSaved = true; return }
        if (!changed) {
            finish()
            return
        }
        persist { finish() }
    }

    /**
     * V32: Änderungen in die PDF schreiben, ohne den Editor zu schließen. Danach wird die Gliederung neu eingelesen
     * (damit spätere Änderungen auf dem gespeicherten Stand aufbauen); auf- und zugeklappte Punkte bleiben erhalten.
     */
    private fun persist(after: () -> Unit = {}) {
        if (saving || !changed) { if (!saving) after(); return }
        if (!syncBaseline()) {
            MaterialAlertDialogBuilder(activity).setTitle(tr("Gliederung wurde zwischenzeitlich geändert"))
                .setMessage(tr("Schließe den Editor und öffne die aktuelle Gliederung erneut."))
                .setPositiveButton("OK", null).show()
            return
        }
        saving = true
        refresh()
        val expectedOutline = baseline
        val order = allRows()
        val openAt = order.indices.filter { order[it].node in opened }.toSet()
        val selectedAt = order.indices.filter { order[it].node in selection }.toSet()
        activity.lifecycleScope.launch {
            // V33: nur im Speicher ändern (sofort); die Datei schreibt die Sitzung nach dem Schließen im Hintergrund
            val saved = session.rd.outline == expectedOutline && session.setOutline(tr("Gliederung gespeichert"), nodes, autoSave = false)
            if (saved) {
                val fresh = session.withDoc(PageOps::readOutline)
                if (fresh != null) {
                    nodes.clear(); nodes.addAll(fresh)
                    val rows = allRows()
                    opened.clear(); rows.indices.filter { it in openAt }.mapTo(opened) { rows[it].node }
                    selection.clear(); rows.indices.filter { it in selectedAt }.mapTo(selection) { rows[it].node }
                }
                baseline = session.rd.outline
                changed = false
            }
            saving = false
            refresh()
            if (saved && closeWhenSaved) { closeWhenSaved = false; finish() }
            else if (saved) after() else {
                closeWhenSaved = false
                MaterialAlertDialogBuilder(activity).setTitle(tr("Gliederung konnte nicht gespeichert werden"))
                    .setMessage(tr("Deine Änderungen sind im Editor weiterhin verfügbar."))
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    companion object {
        /** zuletzt geöffneter Lösch-Dialog (für Tests) */
        var lastDialog: androidx.appcompat.app.AlertDialog? = null
        /** V34: letzte Meldung von „Kapitel exportieren“ (für Tests). */
        var lastExportNotice: String? = null

        /**
         * V26: Seiten eines Kapitels als eigene PDF. Die Gliederung der neuen Datei enthält nur dieses Kapitel
         * (mit Unterpunkten); Markierungen und Anmerkungen der Seiten bleiben erhalten.
         */
        fun exportChapter(src: java.io.File, chapter: ONode, pages: List<Int>, out: java.io.OutputStream) {
            com.tom_roush.pdfbox.pdmodel.PDDocument.load(src, com.tom_roush.pdfbox.io.MemoryUsageSetting.setupMixed(96L * 1024 * 1024)).use { d ->
                PageOps.writeOutline(d, listOf(chapter))
                PageOps.apply(d, pages.map { PageOps.Item(PageOps.Src.Own(it)) }, clean = true) { DebugLog.i(it) }
                d.documentInformation.title = chapter.title
                d.save(out)
            }
        }
    }
}
