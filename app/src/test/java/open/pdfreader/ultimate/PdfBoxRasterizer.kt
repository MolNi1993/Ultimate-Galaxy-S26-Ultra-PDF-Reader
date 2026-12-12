package open.pdfreader.ultimate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.ImageType
import com.tom_roush.pdfbox.rendering.PDFRenderer
import open.pdfreader.ultimate.ui.Rasterizer
import java.io.File

/** Seitenrenderer für Tests (PdfRenderer/PDFium gibt es in Robolectric nicht). */
class PdfBoxRasterizer(file: File) : Rasterizer {
    private val doc = PDDocument.load(file)
    private val r = PDFRenderer(doc)
    @Synchronized override fun render(page: Int, bmp: Bitmap, m: Matrix) {
        bmp.eraseColor(Color.WHITE)
        val scale = 1.5f
        val img = try { r.renderImage(page, scale, ImageType.RGB) } catch (e: Throwable) { println("Render: $e"); return }
        val mm = Matrix(m); mm.preScale(1 / scale, 1 / scale)
        Canvas(bmp).drawBitmap(img, mm, Paint(Paint.FILTER_BITMAP_FLAG))
    }
    @Synchronized override fun close() = doc.close()
}
