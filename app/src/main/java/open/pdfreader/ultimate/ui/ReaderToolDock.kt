package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.ClipData
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.widget.PopupMenu
import open.pdfreader.ultimate.R
import kotlin.math.hypot

internal class ReaderToolDock(private val activity: ReaderActivity, private val horizontal: View) {
    private enum class Edge(val label: String) { TOP(tr("Oben")), RIGHT(tr("Rechts")), BOTTOM(tr("Unten")), LEFT(tr("Links")) }

    private val prefs get() = activity.prefs.sp
    private var edge = Edge.entries.firstOrNull { it.name == prefs.getString("toolbar_dock", null) } ?: Edge.TOP
    val vertical get() = edge == Edge.LEFT || edge == Edge.RIGHT
    private val root = activity.findViewById<View>(R.id.root)
    private val top = horizontal.parent as LinearLayout
    private val topIndex = top.indexOfChild(horizontal)
    private val bottom = activity.findViewById<LinearLayout>(R.id.dockBottom)
    private val document = activity.findViewById<LinearLayout>(R.id.documentRow)
    val verticalRow = column()
    val verticalEnd = column()
    private val side = column().apply {
        visibility = View.GONE
        addView(ScrollView(activity).apply { addView(verticalRow); isVerticalScrollBarEnabled = false },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(verticalEnd)
    }
    private var visible = false
    private var fullscreen = false

    init {
        root.setOnDragListener { _, event ->
            if (event.localState !== this) return@setOnDragListener false
            if (event.action == DragEvent.ACTION_DROP) {
                val x = event.x / root.width.coerceAtLeast(1)
                val y = event.y / root.height.coerceAtLeast(1)
                val scores = listOf(y, 1f - x, 1f - y, x)
                place(Edge.entries[scores.indices.minBy { scores[it] }])
            }
            true
        }
    }

    private fun column() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setBackgroundColor(Xo.BG)
    }

    private fun place(target: Edge) {
        if (target == edge) return
        edge = target
        prefs.edit().putString("toolbar_dock", target.name).apply()
        update(visible, fullscreen)
        activity.buildToolRow()
    }

    fun update(show: Boolean, full: Boolean) {
        visible = show
        fullscreen = full
        val horizontalParent = if (edge == Edge.BOTTOM) bottom else top
        if (horizontal.parent !== horizontalParent) {
            (horizontal.parent as? ViewGroup)?.removeView(horizontal)
            horizontalParent.addView(horizontal, if (horizontalParent === top) topIndex else 0)
        }
        horizontal.visibility = if (show && !full && !vertical) View.VISIBLE else View.GONE
        if (vertical) {
            val index = if (edge == Edge.LEFT) 0 else 1
            if (document.indexOfChild(side) != index) {
                document.removeView(side)
                document.addView(side, index, LinearLayout.LayoutParams(Xo.dp(activity, 44f), ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
        side.visibility = if (show && !full && vertical) View.VISIBLE else View.GONE
    }

    /** V36: Reihenfolge der senkrechten Leiste umkehren – Endknöpfe oben, Werkzeuge unten mit der Hand ganz unten. */
    fun arrange(rev: Boolean, again: Boolean) {
        val scroll = verticalRow.parent as? ScrollView ?: return
        if (side.getChildAt(0) !== (if (rev) verticalEnd else scroll)) {
            side.removeAllViews()
            (if (rev) listOf(verticalEnd, scroll) else listOf(scroll, verticalEnd)).forEach { side.addView(it) }
        }
        scroll.isFillViewport = rev
        verticalRow.gravity = Gravity.CENTER_HORIZONTAL or (if (rev) Gravity.BOTTOM else Gravity.TOP)
        if (again) scroll.post { scroll.scrollTo(0, if (rev) maxOf(0, verticalRow.height - scroll.height) else 0) }
    }

    fun grip() = Xo.iconButton(activity, LineIcon(activity, Ic.DOTS6, Xo.TEXT2, 19f),
        tr("Werkzeugleiste verschieben"), 40f) { button ->
        PopupMenu(activity, button).apply {
            Edge.entries.forEachIndexed { i, e -> menu.add(0, i, i, e.label) }
            // V36: Reihenfolge umkehren auch direkt hier
            menu.add(1, REVERSE, Edge.entries.size, tr("Reihenfolge umkehren")).apply { isCheckable = true; isChecked = activity.prefs.toolbarReversed }
            setOnMenuItemClickListener {
                if (it.itemId == REVERSE) { activity.prefs.toolbarReversed = !activity.prefs.toolbarReversed; activity.buildToolRow() }
                else place(Edge.entries[it.itemId])
                true
            }
        }.show()
    }.apply {
        var downX = 0f
        var downY = 0f
        setOnTouchListener { view, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                downX = event.x; downY = event.y
                view.parent.requestDisallowInterceptTouchEvent(true)
            }
            if (event.actionMasked == MotionEvent.ACTION_MOVE && hypot(event.x - downX, event.y - downY) > Xo.dp(activity, 7f)) {
                view.cancelLongPress()
                view.startDragAndDrop(ClipData.newPlainText("", ""), View.DragShadowBuilder(if (vertical) side else horizontal),
                    this@ReaderToolDock, 0)
            } else false
        }
    }

    private companion object { const val REVERSE = 99 }
}
