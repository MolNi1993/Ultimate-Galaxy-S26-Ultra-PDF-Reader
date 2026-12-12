package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Looper
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.tabs.TabLayout
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.ParaKind
import open.pdfreader.ultimate.core.ReflowDoc
import open.pdfreader.ultimate.core.ReflowExtractor
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.FileStore
import open.pdfreader.ultimate.io.Recents
import open.pdfreader.ultimate.ui.MainActivity
import open.pdfreader.ultimate.ui.ParaAdapter
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.ReaderStyle
import kotlinx.coroutines.launch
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
import org.robolectric.shadows.ShadowDialog
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V9ReaderTest {
    private lateinit var ctx: Context
    private lateinit var fixture: File

    @Before fun setup() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        FileStore.rootOverride = null
        Recents.clear(ctx)
        ctx.getSharedPreferences("files", Context.MODE_PRIVATE).edit().clear().commit()
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("write_pdf", false).putBoolean("backups", false).putBoolean("hint_v3", true).commit()
        fixture = File(ctx.cacheDir, "V9-Schriftprobe.pdf")
        PDDocument().use { doc ->
            fun font(name: String) = ctx.assets.open("fonts/$name").use { PDType0Font.load(doc, it, false) }
            val regular = font("LiberationSans-Regular.ttf").apply {
                cosObject.setName(COSName.BASE_FONT, "ABCDEF+BoldFamily-Regular")
                descendantFont.cosObject.setName(COSName.BASE_FONT, "ABCDEF+BoldFamily-Regular")
                fontDescriptor.isForceBold = true
                fontDescriptor.fontWeight = 800f
            }
            val italic = font("LiberationSans-Italic.ttf")
            val bold = font("LiberationSans-Bold.ttf").apply {
                cosObject.setName(COSName.BASE_FONT, "EmbeddedWeight")
                descendantFont.cosObject.setName(COSName.BASE_FONT, "EmbeddedWeight")
                fontDescriptor.fontName = "EmbeddedWeight"
                fontDescriptor.fontWeight = 400f
            }
            val page = PDPage()
            doc.addPage(page)
            PDPageContentStream(doc, page).use { stream ->
                fun line(y: Float, size: Float, vararg pieces: Pair<PDFont, String>) {
                    stream.beginText()
                    stream.newLineAtOffset(56f, y)
                    for ((font, text) in pieces) {
                        stream.setFont(font, size)
                        stream.showText(text)
                    }
                    stream.endText()
                }
                line(735f, 21f, regular to "Großer Titel in Normalschrift")
                line(690f, 12f, regular to "Normaler Fließtext mit ", bold to "echter Fettschrift", regular to " und ", italic to "Kursivschrift")
                line(674f, 12f, regular to "Das hier ist wieder normal gesetzter Text.")
                line(658f, 12f, regular to "Es folgen weitere Wörter in Normalschrift.")
                line(605f, 19f, bold to "Fette Zwischenüberschrift")
            }
            doc.save(fixture)
        }
    }

    private fun idle(ms: Long = 24) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private fun waitUntil(ready: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        while (!ready() && System.nanoTime() < until) {
            idle()
            Thread.sleep(8)
        }
        assertTrue("Der erwartete Zustand wurde nicht erreicht.", ready())
    }

    private fun <T> inSession(block: suspend () -> T): T {
        var result: Result<T>? = null
        DocSession.scope.launch { result = runCatching { block() } }
        waitUntil { result != null }
        return checkNotNull(result).getOrThrow()
    }

    private fun source() = DocSource.from(ctx, Uri.fromFile(fixture))

    private fun renderParagraph(rd: ReflowDoc, needle: String, context: Context = ctx): Pair<ParaAdapter.Holder, Int> {
        val index = rd.text.indexOf(needle)
        assertTrue(index >= 0)
        val pi = rd.paraIndexAt(index)
        val adapter = ParaAdapter().apply {
            this.rd = rd
            style = ReaderStyle.of("light", false, 20f, 1.2f, false, 12, false)
        }
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
        adapter.onBindViewHolder(holder, pi)
        return holder to (index - rd.paras[pi].start)
    }

    private fun styleAt(rd: ReflowDoc, needle: String): Int {
        val (holder, offset) = renderParagraph(rd, needle)
        val text = holder.tv.text as Spanned
        assertEquals(Typeface.NORMAL, holder.tv.typeface.style)
        return text.getSpans(offset, offset + 1, StyleSpan::class.java).singleOrNull()?.style ?: Typeface.NORMAL
    }

    @Test fun reflowRendersRealFontWeightsAndRegularLargerHeading() {
        val rd = PDDocument.load(fixture).use { ReflowExtractor(it).extract() }
        assertEquals(ParaKind.HEADING, rd.paras.first().kind)
        assertEquals(Typeface.NORMAL, styleAt(rd, "Großer Titel"))
        assertEquals(Typeface.NORMAL, styleAt(rd, "Normaler Fließtext"))
        assertEquals(Typeface.BOLD, styleAt(rd, "echter Fettschrift"))
        assertEquals(Typeface.ITALIC, styleAt(rd, "Kursivschrift"))
        assertEquals(Typeface.NORMAL, styleAt(rd, "wieder normal"))
        assertEquals(Typeface.BOLD, styleAt(rd, "Fette Zwischenüberschrift"))
        assertTrue(renderParagraph(rd, "Großer Titel").first.tv.textSize > renderParagraph(rd, "Normaler Fließtext").first.tv.textSize)
    }

    @Test fun oldReflowCacheRegeneratesAndAppOnlyAnnotationStillOpens() {
        val first = DocSession(ctx, source())
        val key = inSession {
            first.open {}
            val start = first.rd.text.indexOf("Normaler Fließtext")
            val mark = requireNotNull(first.createFromDrag(start, start + "Normaler Fließtext".length))
            assertEquals("Normaler Fließtext", MarkText.of(first.rd, mark))
            assertTrue(first.saveBeforeLeaving())
            first.close(flush = false)
            first.key
        }
        waitUntil { !first.opened }
        val cache = File(ctx.filesDir, "reflow/$key.bin")
        val oldBytes = GZIPInputStream(cache.inputStream()).use { it.readBytes() }
        DataOutputStream(GZIPOutputStream(cache.outputStream())).use {
            it.writeInt(4)
            it.write(oldBytes, 4, oldBytes.size - 4)
        }
        val second = DocSession(ctx, source())
        inSession { second.open {} }
        assertEquals(key, second.key)
        assertEquals("Normaler Fließtext", MarkText.of(second.rd, second.marks.single()))
        assertTrue(second.hasPending)
        assertEquals(Typeface.NORMAL, styleAt(second.rd, "Normaler Fließtext"))
        DataInputStream(GZIPInputStream(cache.inputStream())).use { assertEquals(ReflowDoc.FORMAT, it.readInt()) }
        second.close()
    }

    @Test fun androidBoldTextKeepsRegularAndBoldDistinctInTheDocument() {
        val rd = PDDocument.load(fixture).use { ReflowExtractor(it).extract() }
        val configuration = Configuration().apply { fontWeightAdjustment = 300 }
        val adjusted = ctx.createConfigurationContext(configuration)
        val systemText = TextView(adjusted).apply { setTypeface(Typeface.SANS_SERIF, Typeface.NORMAL) }
        assertTrue(systemText.paint.typeface.weight >= 700)
        val (regular, _) = renderParagraph(rd, "Normaler Fließtext", adjusted)
        assertEquals(400, regular.tv.paint.typeface.weight)
        regular.tv.dispatchConfigurationChanged(adjusted.resources.configuration)
        assertEquals(400, regular.tv.paint.typeface.weight)
        val content = regular.tv.text as Spanned
        val start = content.indexOf("echter Fettschrift")
        assertTrue(start >= 0)
        assertEquals(Typeface.BOLD, content.getSpans(start, start + 1, StyleSpan::class.java).single().style)
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    private fun showOptions(act: MainActivity): View {
        val toolbar = act.findViewById<View>(R.id.toolbar)
        descendants(toolbar).first { it.contentDescription == "Dateioptionen" }.performClick()
        idle(120)
        return requireNotNull(ShadowDialog.getLatestDialog()?.window?.decorView)
    }

    private fun labels(view: View) = descendants(view).filterIsInstance<TextView>().map { it.text.toString() }.toList()

    @Test fun newestFilesMenuIsReducedAndClearKeepsOriginalAndFavorite() {
        val src = source()
        Recents.touch(ctx, src, 0)
        val other = fixture.copyTo(File(ctx.cacheDir, "V9-Mit-Markierung.pdf"))
        Recents.touch(ctx, DocSource.from(ctx, Uri.fromFile(other)), 1)
        FileStore.setInList(ctx, FileStore.DEFAULT_LIST, src, true)
        val original = fixture.readBytes()
        val act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val anchor = act.findViewById<View>(R.id.toolbar)
        fun recentMenu() = act.recentOptions(anchor).menu
        fun titles() = recentMenu().let { menu -> (0 until menu.size()).map { menu.getItem(it).title.toString() } }
        assertEquals(listOf("Liste", "Löschen", "Filter"), titles())
        assertTrue(recentMenu().findItem(R.id.recent_list).isChecked)
        assertTrue(recentMenu().performIdentifierAction(R.id.recent_grid, 0))
        assertEquals(listOf("Raster", "Löschen", "Filter"), titles())
        assertTrue(recentMenu().performIdentifierAction(R.id.recent_filter_marked, 0))
        assertTrue(recentMenu().findItem(R.id.recent_filter_marked).isChecked)
        assertEquals(1, act.findViewById<RecyclerView>(R.id.list).adapter!!.itemCount)
        assertTrue(recentMenu().performIdentifierAction(R.id.action_clear_recents, 0))
        idle(120)
        val cancel = ShadowDialog.getLatestDialog() as AlertDialog
        cancel.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        idle(120)
        assertEquals(2, Recents.list(ctx).size)
        assertTrue(recentMenu().performIdentifierAction(R.id.action_clear_recents, 0))
        idle(120)
        val confirm = ShadowDialog.getLatestDialog() as AlertDialog
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idle(120)
        assertTrue(Recents.list(ctx).isEmpty())
        assertArrayEquals(original, fixture.readBytes())
        assertTrue(FileStore.isFavorite(ctx, src))
        assertTrue(labels(act.window.decorView).contains("Keine zuletzt verwendeten Dokumente zum Anzeigen"))
        assertFalse(recentMenu().findItem(R.id.action_clear_recents).isEnabled)
        act.findViewById<TabLayout>(R.id.tabs).getTabAt(2)!!.select()
        val allFiles = labels(showOptions(act))
        assertTrue(allFiles.contains("Sortieren …"))
        assertTrue(allFiles.contains("Neuer Ordner …"))
        assertFalse(allFiles.contains("Liste löschen"))
    }

    @Test fun clearHistoryStaysClearAcrossPauseAndCloseOfAnOpenTab() {
        val intent = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setDataAndType(Uri.fromFile(fixture), "application/pdf")
        val control = Robolectric.buildActivity(ReaderActivity::class.java, intent).setup()
        val act = control.get()
        waitUntil { act.session?.opened == true }
        assertEquals(1, Recents.list(ctx).size)
        Recents.clear(ctx)
        control.pause().stop()
        assertTrue(Recents.list(ctx).isEmpty())
        control.restart().start().resume()
        var closed = false
        act.closeDoc(requireNotNull(act.session)) { closed = true }
        waitUntil { closed }
        assertTrue(Recents.list(ctx).isEmpty())
        assertTrue(fixture.isFile)
        val reopen = Robolectric.buildActivity(ReaderActivity::class.java, intent).setup()
        waitUntil { reopen.get().session?.opened == true }
        assertEquals(Uri.fromFile(fixture), Recents.list(ctx).single().source.uri)
    }
}
