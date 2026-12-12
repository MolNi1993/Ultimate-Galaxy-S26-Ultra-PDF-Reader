package open.pdfreader.ultimate

import android.content.Context
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.FileStore
import open.pdfreader.ultimate.io.FileStore.browserGrid
import open.pdfreader.ultimate.io.FileStore.thumbSize
import open.pdfreader.ultimate.io.Fonts
import open.pdfreader.ultimate.io.Library
import open.pdfreader.ultimate.io.Recents
import open.pdfreader.ultimate.io.SignatureSpec
import open.pdfreader.ultimate.io.StampSpec
import open.pdfreader.ultimate.ui.Styles
import open.pdfreader.ultimate.ui.Tool
import open.pdfreader.ultimate.ui.Toolbar
import open.pdfreader.ultimate.ui.Toolbars
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V6LibrariesTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    @Test fun toolStylesFontsAndToolbarPreferencesRoundTrip() {
        val fontFile = File(ctx.cacheDir, "import.ttf")
        ctx.assets.open("fonts/LiberationSans-Regular.ttf").use { source ->
            fontFile.outputStream().use { source.copyTo(it) }
        }
        val addedFont = Fonts.import(ctx, Uri.fromFile(fontFile), "Testfont.ttf")
        assertEquals("Testfont.ttf", addedFont)
        assertTrue(Fonts.names(ctx).containsAll(listOf("Sans", "Serif", "Mono", "Testfont.ttf")))
        assertNotNull(Fonts.open(ctx, "Testfont.ttf")?.use { it.readBytes() })

        val styles = Styles(ctx)
        val style = styles.get(Tool.TEXTBOX).copy(
            color = Color.RED, opacity = 0.35f, width = 2.4f, fill = Color.YELLOW,
            font = "Testfont.ttf", fontSize = 21f, textColor = Color.BLUE, name = "Test")
        styles.set(Tool.TEXTBOX, style)
        styles.savePresets(Tool.TEXTBOX, listOf(style))
        styles.favorites = listOf(Color.RED, Color.BLUE)
        val copy = Styles(ctx)
        assertEquals(style, copy.get(Tool.TEXTBOX))
        assertEquals(listOf(style), copy.presets(Tool.TEXTBOX))
        assertEquals(listOf(Color.RED, Color.BLUE), copy.favorites)
        assertTrue(copy.presets(Tool.PEN).map { it.width }.distinct().size > 1)
        assertTrue(copy.presets(Tool.MARKER).map { it.color }.distinct().size > 1)
        Toolbars.update(ctx, null, Toolbar("Testleiste", listOf(Tool.PEN, Tool.TEXTBOX), false))
        Toolbars.setFavorites(ctx, listOf(Tool.TEXTBOX, Tool.ERASER))
        assertEquals(listOf(Tool.PEN, Tool.TEXTBOX), Toolbars.byName(ctx, "Testleiste").tools)
        assertEquals(listOf(Tool.TEXTBOX, Tool.ERASER), Toolbars.favorites(ctx))
    }

    @Test fun customStampsAndSignaturesRoundTrip() {
        val stamp = StampSpec("audit", "PRÜFUNG", "{autor}", Color.BLACK)
        Library.putStamp(ctx, stamp)
        assertEquals(stamp, Library.customStamps(ctx).single())
        Library.putStamp(ctx, stamp.copy(title = "GEÄNDERT"))
        val edited = Library.customStamps(ctx).single()
        assertEquals("GEÄNDERT", edited.title)
        assertEquals("Testperson", edited.subResolved("Testperson"))
        val duplicate = Library.duplicateStamp(ctx, edited)
        assertNotEquals(edited.id, duplicate.id)
        assertEquals(edited.title, duplicate.title)
        Library.deleteStamp(ctx, edited.id)
        assertEquals(listOf(duplicate), Library.customStamps(ctx))

        val drawn = SignatureSpec("ink", listOf(floatArrayOf(0f, 0.5f, 1f, 0f)), 160f, 50f)
        val typed = SignatureSpec("text", emptyList(), 150f, 50f, text = "Testperson")
        Library.addSignature(ctx, drawn)
        Library.addSignature(ctx, typed)
        val signatures = Library.signatures(ctx)
        assertEquals(listOf("text", "ink"), signatures.map { it.id })
        assertTrue(signatures[0].typed)
        assertEquals("Testperson", signatures[0].text)
        assertArrayEquals(drawn.strokes.single(), signatures[1].strokes.single(), 0f)
    }

    @Test fun fileOrderingAndLocalListsRoundTrip() {
        val folder = File(ctx.cacheDir, "audit-files").also { it.mkdir() }
        val a = File(folder, "A.pdf").apply { writeText("A"); setLastModified(1600000000000L) }
        val z = File(folder, "z.pdf").apply { writeText("Z"); setLastModified(1650000000000L) }
        File(folder, "notiz.txt").writeText("Text")
        assertEquals(listOf(a,z), FileStore.list(folder, FileStore.Filter.PDF, FileStore.Sort.NAME_ASC))
        assertEquals(listOf(z,a), FileStore.list(folder, FileStore.Filter.PDF, FileStore.Sort.DATE_DESC))
        assertTrue(FileStore.list(folder, FileStore.Filter.ALL, FileStore.Sort.NAME_ASC).any { it.extension == "txt" })
        val source = DocSource.from(ctx, Uri.fromFile(a))
        Recents.touch(ctx, source, 1)
        assertEquals(source.uri, Recents.list(ctx).single().source.uri)
        FileStore.setInList(ctx, "Erste Liste", source, true)
        FileStore.renameList(ctx, "Erste Liste", "Neue Liste")
        assertEquals(setOf("Neue Liste"), FileStore.listsOf(ctx, source))
        FileStore.addProcessed(ctx, source, "Testexport")
        assertEquals("Testexport", FileStore.processed(ctx).single().label)
        FileStore.deleteList(ctx, "Neue Liste")
        assertFalse(FileStore.isFavorite(ctx, source))
        ctx.thumbSize = 2
        ctx.browserGrid = true
        assertEquals(2, ctx.thumbSize)
        assertTrue(ctx.browserGrid)
    }
}
