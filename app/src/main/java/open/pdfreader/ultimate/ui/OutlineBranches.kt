package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.view.View
import android.widget.ImageView
import open.pdfreader.ultimate.core.OutlineEntry

/** The PDF outline is stored in preorder, including the depth of each entry. */
internal class OutlineBranches(val entries: List<OutlineEntry>, expanded: Set<Int> = emptySet()) {
    private val ends = IntArray(entries.size)
    private val opened = linkedSetOf<Int>()
    val expanded: Set<Int> get() = opened.toSet()
    val hasBranches: Boolean get() = ends.indices.any(::hasChildren)
    val hasExpanded: Boolean get() = opened.isNotEmpty()

    init {
        val parents = ArrayDeque<Int>()
        for (index in entries.indices) {
            while (parents.isNotEmpty() && entries[parents.last()].level >= entries[index].level) {
                ends[parents.removeLast()] = index
            }
            parents.addLast(index)
        }
        for (index in parents) ends[index] = entries.size
        expanded.filterTo(opened) { it in ends.indices && hasChildren(it) }
    }

    fun hasChildren(index: Int) = ends[index] > index + 1
    fun isExpanded(index: Int) = index in opened
    fun toggle(index: Int) {
        if (hasChildren(index) && !opened.remove(index)) opened.add(index)
    }

    fun toggleAll() {
        if (hasExpanded) opened.clear()
        else ends.indices.filterTo(opened, ::hasChildren)
    }

    fun visible() = buildList {
        var index = 0
        while (index < entries.size) {
            add(index)
            index = if (index in opened) index + 1 else ends[index]
        }
    }
}

internal fun outlineDisclosure(context: Context, title: String, hasChildren: Boolean, expanded: Boolean, toggle: () -> Unit): View {
    if (!hasChildren) return View(context).apply {
        layoutParams = android.widget.LinearLayout.LayoutParams(Xo.dp(context, 48f), Xo.dp(context, 48f))
    }
    val icon = if (expanded) Ic.CHEV_DOWN else Ic.CHEV_RIGHT
    val action = if (expanded) "einklappen" else "ausklappen"
    return Xo.iconButton(context, LineIcon(context, icon, Xo.TEXT, 18f), "$title $action") { toggle() }
}

internal fun ImageView.bindOutlineToggle(expanded: Boolean) {
    val label = if (expanded) tr("Alle Gliederungspunkte einklappen") else tr("Alle Gliederungspunkte ausklappen")
    contentDescription = label
    tooltipText = label
    setImageDrawable(LineIcon(context, if (expanded) Ic.COLLAPSE_ALL else Ic.EXPAND_ALL, Xo.TEXT, 22f))
}
