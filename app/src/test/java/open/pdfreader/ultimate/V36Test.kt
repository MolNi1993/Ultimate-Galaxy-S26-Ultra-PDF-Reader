package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.Prefs
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.InlineText
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.TextCard
import open.pdfreader.ultimate.ui.Tool
import open.pdfreader.ultimate.ui.Toolbars
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * V36: 1. Einstellung „Reihenfolge der Werkzeugleiste umkehren“ (Hand ganz rechts, Verschiebe-Griff ganz links).
 * 2. Text direkt auf der Seite schreiben wie Xodo: Umschalter ↙/↖ für „Text einfügen“ (Modus wird gemerkt) und das neue
 * Werkzeug „Text direkt einfügen“, das immer direkt startet.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V36Test {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).commit()
        TabStore.clear(ctx)
        ReflowStore(ctx).clear()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
    }

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun shot(root: View, name: String) {
        val b = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun textPdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            repeat(2) { p ->
                val page = PDPage(PDRectangle.A4); d.addPage(page)
                PDPageContentStream(d, page).use { cs ->
                    for (l in 0 until 16) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(60f, 760f - l * 20f); cs.showText("Une sortie du système aux conséquences désastreuses, ligne ${l + 1}, page ${p + 1}."); cs.endText() }
                }
            }
            d.save(f)
        }
        return f
    }

    private fun open(f: File, page: Boolean = true): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        if (page) a.setPageMode(true)
        idle(300)
        return a
    }

    /** Fingertipp bzw. Stiftzug auf der Seite (Benutzerraum-Punkte). */
    private fun touch(a: ReaderActivity, page: Int, pts: List<Pair<Float, Float>>, tool: Int) {
        val m = a.pages.userToScreen(page)!!
        val xy = pts.map { (x, y) -> floatArrayOf(x, y).also { m.mapPoints(it) } }
        val down = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        fun ev(action: Int, p: FloatArray) {
            val c = arrayOf(MotionEvent.PointerCoords().apply { x = p[0]; y = p[1]; pressure = 0.5f; size = 0.1f })
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, c, 0, 0, 1f, 1f, 0,
                0, if (tool == MotionEvent.TOOL_TYPE_STYLUS) 0x4002 else 0x1002, 0)
            try { a.pages.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        ev(MotionEvent.ACTION_DOWN, xy.first())
        for (p in xy.drop(1)) { idle(8); ev(MotionEvent.ACTION_MOVE, p) }
        idle(4); ev(MotionEvent.ACTION_UP, xy.last()); idle(60)
    }
    private fun penTap(a: ReaderActivity, page: Int, x: Float, y: Float) { touch(a, page, listOf(x to y), MotionEvent.TOOL_TYPE_STYLUS); idle(300) }
    private fun fingerTap(a: ReaderActivity, page: Int, x: Float, y: Float) { touch(a, page, listOf(x to y), MotionEvent.TOOL_TYPE_FINGER); idle(450) }

    private fun cardButton(label: String) = views(TextCard.last!!.window!!.decorView).filterIsInstance<TextView>()
        .first { it.text.toString().equals(label, true) && it.isClickable }
    private fun toPageButton() = views(TextCard.last!!.window!!.decorView).filterIsInstance<ImageView>()
        .firstOrNull { it.contentDescription == TextCard.TO_PAGE_DESC }
    private fun cardShowing() = TextCard.last?.isShowing == true

    // ==================================================================== Punkt 1

    private fun xIn(v: View): Int { val l = IntArray(2); v.getLocationInWindow(l); return l[0] }

    @Test fun reversedToolbarMirrorsOrder() {
        val a = open(textPdf("V36_Leiste.pdf"))
        val prefs = Prefs(ctx)
        assertFalse("Standard: nicht umgekehrt", prefs.toolbarReversed)
        a.showToolbar("Favoriten"); idle(300)
        val toolRow = a.findViewById<LinearLayout>(R.id.toolRow)
        val toolEnd = a.findViewById<LinearLayout>(R.id.toolEnd)
        val line = (toolRow.parent as HorizontalScrollView).parent as LinearLayout
        fun descs(r: LinearLayout) = (0 until r.childCount).map { r.getChildAt(it).contentDescription?.toString() }
        val hand = "Blättern/Auswählen (kein Werkzeug)"
        val grip = "Werkzeugleiste verschieben"
        val normal = descs(toolRow)
        assertEquals(hand, normal.first())
        assertEquals(listOf("Rückgängig", "Markiermodus und Stift-Einstellungen", grip), descs(toolEnd))
        assertSame(toolRow.parent, line.getChildAt(0))
        shot(a.window.decorView, "v36_01_leiste_normal.png")

        // Einstellung an → gespiegelt: Griff ganz links, Hand ganz rechts, Werkzeuge in umgekehrter Folge
        prefs.toolbarReversed = true
        a.buildToolRow(); idle(300)
        assertEquals(normal.reversed(), descs(toolRow))
        assertEquals(hand, descs(toolRow).last())
        assertEquals(listOf(grip, "Markiermodus und Stift-Einstellungen", "Rückgängig"), descs(toolEnd))
        assertSame("Endknöpfe links", toolEnd, line.getChildAt(0))
        val w = a.window.decorView.width
        val handBtn = (0 until toolRow.childCount).map { toolRow.getChildAt(it) }.last()
        val gripBtn = toolEnd.getChildAt(0)
        assertTrue("Griff ganz links (${xIn(gripBtn)})", xIn(gripBtn) < w * 0.1f)
        assertTrue("Hand ganz rechts (${xIn(handBtn) + handBtn.width} von $w)", xIn(handBtn) + handBtn.width > w * 0.9f)
        shot(a.window.decorView, "v36_02_leiste_umgekehrt.png")

        // Werkzeug wählen ändert die Reihenfolge nicht; Hand bleibt rechts
        a.selectTool(Tool.PEN); idle(200)
        assertEquals(hand, descs(toolRow).last())
        assertTrue(toolRow.getChildAt(toolRow.childCount - 1) is ImageButton)
        // zweizeilig: beide Zeilen gespiegelt
        prefs.toolbarRows = 2
        a.buildToolRow(); idle(300)
        assertEquals(hand, descs(toolRow).last())
        assertEquals(grip, descs(toolEnd).first())
        // zurück
        prefs.toolbarRows = 1; prefs.toolbarReversed = false
        a.buildToolRow(); idle(300)
        assertEquals(hand, descs(toolRow).first())
        assertEquals(grip, descs(toolEnd).last())
        assertSame(toolRow.parent, line.getChildAt(0))
    }

    // ==================================================================== Punkt 2

    @Test fun textToolSwitchesToInlineAndRemembers() {
        val a = open(textPdf("V36_Text.pdf"))
        val s = a.session!!
        val prefs = Prefs(ctx)
        val page = 0
        a.pages.goToPage(page); idle(200)
        assertFalse("Standard: Eingabekarte", prefs.textInline)
        a.selectTool(Tool.TEXT); idle()

        // 1) Karte wie bisher, unten links ↙
        penTap(a, page, 330f, 450f)
        assertTrue(cardShowing())
        val sh = s.shapes.single()
        assertEquals(ShapeKind.FREETEXT, sh.kind)
        val toPage = requireNotNull(toPageButton()) { "Knopf ↙ in der Karte" }
        shot(TextCard.last!!.window!!.decorView, "v36_03_karte_mit_umschalter.png")
        TextCard.lastField!!.setText("hj")
        toPage.performClick(); idle(300)
        assertFalse("Karte geschlossen", cardShowing())
        assertTrue("direkt auf der Seite", a.inlineText.active)
        assertTrue("Modus gemerkt", prefs.textInline)
        assertEquals(sh.id, a.pages.hiddenShapeId)
        val field = a.inlineText.field!!
        assertEquals("Text aus der Karte übernommen", "hj", field.text.toString())
        // Eingabefeld liegt genau an der Stelle, Schrift wie auf der Seite
        val r = a.pages.shapeScreenRect(sh)!!
        assertEquals(a.pages.x + r.left, field.x, 1.5f)
        assertEquals(a.pages.y + r.top, field.y, 1.5f)
        val sc = a.pages.userToScreen(page)!!.mapRadius(1f)
        assertEquals(sh.fontSize * sc, field.textSize, 0.6f)
        field.setText("hjk"); idle(200)
        val toggle = a.inlineText.toggle!!
        // V49 (Punkt 5): ↖ 1 cm links unterhalb des Eingabefelds, ohne Platz links 1 cm darüber
        val cm = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_MM, 10f, a.resources.displayMetrics)
        val size = 40f * a.resources.displayMetrics.density
        val fieldH = maxOf(field.height, field.minHeight)
        val leftBelow = toggle.x + size <= field.x - cm + 1f && toggle.y >= field.y + fieldH + cm - 1f
        val above = toggle.y + size <= field.y - cm + 1f
        assertTrue("↖ abseits der Schreibstelle (${toggle.x},${toggle.y} / ${field.x},${field.y})", leftBelow || above)
        assertEquals(InlineText.TO_CARD_DESC, toggle.contentDescription)
        shot(a.window.decorView, "v36_04_text_direkt.png")

        // woanders tippen speichert – und legt KEIN neues Textfeld an
        fingerTap(a, page, 300f, 200f)
        assertFalse(a.inlineText.active)
        assertNull(a.pages.hiddenShapeId)
        assertEquals("hjk", s.shapes.single().text)
        assertNull("nicht ausgewählt", a.pages.selShapeId)
        assertEquals("Werkzeug bleibt aktiv", Tool.TEXT, a.activeTool)
        shot(a.window.decorView, "v36_05_text_gespeichert.png")

        // 2) nächster Text startet gleich direkt (gemerkter Modus)
        penTap(a, page, 330f, 300f)
        assertFalse("keine Karte", cardShowing())
        assertTrue(a.inlineText.active)
        assertEquals(2, s.shapes.size)
        a.inlineText.field!!.setText("zweiter")
        // ↖ zurück zur Karte – Text wandert mit, Karte wird wieder Standard
        a.inlineText.toggle!!.performClick(); idle(300)
        assertFalse(a.inlineText.active)
        assertTrue(cardShowing())
        assertEquals("zweiter", TextCard.lastField!!.text.toString())
        assertFalse(prefs.textInline)
        cardButton("Speichern").performClick(); idle(200)
        assertTrue(s.shapes.any { it.text == "zweiter" })

        // 3) danach wieder die Karte
        penTap(a, page, 330f, 150f)
        assertTrue(cardShowing())
        assertFalse(a.inlineText.active)
        cardButton("Abbrechen").performClick(); idle(200)
        assertEquals("leerer neuer Text verworfen", 2, s.shapes.size)

        // 4) vorhandenen Text bearbeiten: folgt dem Modus
        prefs.textInline = true
        val first = s.shapes.first { it.text == "hjk" }
        a.dialogs.textDialog(first, false); idle(200)
        assertTrue(a.inlineText.active)
        assertEquals("hjk", a.inlineText.field!!.text.toString())
        a.inlineText.field!!.setText("hjk – ergänzt\nzweite Zeile")
        a.onBackPressedDispatcher.onBackPressed(); idle(200)
        assertFalse("Zurück speichert", a.inlineText.active)
        assertFalse(a.isFinishing)
        val edited = s.shapes.first { it.id == first.id }
        assertEquals("hjk – ergänzt\nzweite Zeile", edited.text)
        assertTrue("Kasten wächst mit", edited.bounds()[3] - edited.bounds()[1] >= first.bounds()[3] - first.bounds()[1])
    }

    @Test fun textInlineToolAlwaysStartsInline() {
        val a = open(textPdf("V36_Direkt.pdf"))
        val s = a.session!!
        val prefs = Prefs(ctx)
        val page = 0
        a.pages.goToPage(page); idle(200)
        for (bar in listOf("Annotieren", "Einfügen", "Alle")) assertTrue(bar, Tool.TEXT_INLINE in Toolbars.byName(ctx, bar).tools)
        assertEquals(Toolbars.byName(ctx, "Annotieren").tools.indexOf(Tool.TEXT) + 1, Toolbars.byName(ctx, "Annotieren").tools.indexOf(Tool.TEXT_INLINE))
        assertEquals("Text direkt einfügen", Tool.TEXT_INLINE.label)
        a.showToolbar("Annotieren"); idle(200)
        val row = a.findViewById<LinearLayout>(R.id.toolRow)
        assertTrue(views(row).any { it.contentDescription == "Text direkt einfügen" })
        assertFalse(prefs.textInline)

        a.selectTool(Tool.TEXT_INLINE); idle()
        penTap(a, page, 300f, 500f)
        assertFalse("ohne Karte", cardShowing())
        assertTrue(a.inlineText.active)
        a.inlineText.field!!.setText("Direkt")
        shot(a.window.decorView, "v36_06_werkzeug_text_direkt.png")
        a.onBackPressedDispatcher.onBackPressed(); idle(200)
        assertFalse(a.inlineText.active)
        assertEquals("Direkt", s.shapes.single().text)
        assertFalse("Modus von „Text einfügen“ unverändert", prefs.textInline)

        // ↖ öffnet für diesen Text die Karte, ändert aber nichts am Modus
        penTap(a, page, 300f, 350f)
        assertTrue(a.inlineText.active)
        a.inlineText.field!!.setText("abc")
        a.inlineText.toggle!!.performClick(); idle(300)
        assertTrue(cardShowing())
        assertEquals("abc", TextCard.lastField!!.text.toString())
        cardButton("Speichern").performClick(); idle(200)
        assertFalse(prefs.textInline)
        assertTrue(s.shapes.any { it.text == "abc" })

        // auch bei Modus „Karte“ startet das Werkzeug direkt; leer lassen + woanders tippen → verworfen
        penTap(a, page, 300f, 200f)
        assertTrue(a.inlineText.active)
        assertFalse(cardShowing())
        val n = s.shapes.size
        fingerTap(a, page, 120f, 700f)
        assertFalse(a.inlineText.active)
        assertEquals(n - 1, s.shapes.size)

        // Werkzeugwechsel speichert ebenfalls
        penTap(a, page, 300f, 250f)
        a.inlineText.field!!.setText("Wechsel")
        a.selectTool(Tool.PEN); idle(200)
        assertFalse(a.inlineText.active)
        assertTrue(s.shapes.any { it.text == "Wechsel" })
        // Kammfelder/Datum/Legenden bleiben bei der Karte
        assertFalse(InlineText.capable(s.shapes.first().copy(data = open.pdfreader.ultimate.core.ShapeData.with("", "spacing" to 4.0))))
    }
}
