package open.pdfreader.ultimate

import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import open.pdfreader.ultimate.core.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class BigTest {
    @Test fun bigPdf() {
        val f = File(System.getenv("BIG_PDF") ?: "/nonexistent")
        assumeTrue(f.exists())
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
        PDDocument.load(f).use { doc ->
            var t = System.currentTimeMillis()
            val rd = ReflowExtractor(doc).extract()
            println("Extraktion ${doc.numberOfPages} Seiten: ${System.currentTimeMillis() - t} ms, ${rd.paras.size} Absätze, ${rd.length} Zeichen")
            t = System.currentTimeMillis()
            val pm = PdfMarks(doc, rd); val marks = pm.read()
            println("Markierungen lesen: ${marks.size} in ${System.currentTimeMillis() - t} ms")
            t = System.currentTimeMillis()
            val adds = (0 until 60).map { k -> val p = rd.paras[(k * 7) % rd.paras.size]; Mark("m$k", MarkType.HIGHLIGHT, 0xFFFFFF00.toInt(), 0.8f, listOf(Span(p.start, p.end)), "", true, "", 1, 1) }
            pm.apply(adds, emptyList(), true)
            val out = File.createTempFile("big", ".pdf"); doc.save(out)
            println("60 Markierungen schreiben + speichern: ${System.currentTimeMillis() - t} ms, ${out.length()} B")
            t = System.currentTimeMillis()
            val bo = java.io.ByteArrayOutputStream()
            Exporter { File("src/main/assets/fonts/$it").inputStream() }.export(rd, marks + adds, Exporter.Options(sourceName = "big"), bo)
            println("Export: ${System.currentTimeMillis() - t} ms, ${bo.size()} B")
        }
    }
}
