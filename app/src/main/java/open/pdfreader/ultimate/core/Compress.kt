package open.pdfreader.ultimate.core

import android.graphics.Bitmap
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/** V14: „Kopie mit reduzierter Dateigröße“ – Bilder verkleinern und als JPEG neu speichern. */
object Compress {
    /** Rückgabe: Anzahl ersetzter Bilder. */
    fun images(doc: PDDocument, dpi: Float, quality: Float): Int {
        val done = IdentityHashMap<COSBase, PDImageXObject?>()
        var n = 0
        for (page in doc.pages) {
            val box = page.mediaBox
            val maxPx = (max(box.width, box.height) / 72f * dpi).roundToInt().coerceAtLeast(300)
            n += walk(doc, page.resources ?: continue, maxPx, quality, done, 0)
        }
        return n
    }

    private fun walk(doc: PDDocument, res: PDResources, maxPx: Int, q: Float, done: IdentityHashMap<COSBase, PDImageXObject?>, depth: Int): Int {
        if (depth > 6) return 0
        var n = 0
        for (name in res.xObjectNames.toList()) {
            val x = try { res.getXObject(name) } catch (_: Exception) { null } ?: continue
            when (x) {
                is PDFormXObject -> x.resources?.let { n += walk(doc, it, maxPx, q, done, depth + 1) }
                is PDImageXObject -> {
                    val key = x.cosObject
                    val rep = if (done.containsKey(key)) done[key] else recompress(doc, x, maxPx, q).also { done[key] = it }
                    if (rep != null) { res.put(name, rep); n++ }
                }
            }
        }
        return n
    }

    private fun recompress(doc: PDDocument, img: PDImageXObject, maxPx: Int, q: Float): PDImageXObject? = try {
        val d = img.cosObject
        val skip = img.isStencil || img.bitsPerComponent == 1 || d.containsKey(COSName.SMASK) || d.containsKey(COSName.MASK) ||
            img.width * img.height < 64 * 64
        if (skip) null else {
            val oldLen = d.getLong(COSName.LENGTH)
            val bmp = img.image
            val sc = minOf(1f, maxPx.toFloat() / max(bmp.width, bmp.height))
            val small = if (sc < 0.98f) Bitmap.createScaledBitmap(bmp, (bmp.width * sc).roundToInt().coerceAtLeast(1), (bmp.height * sc).roundToInt().coerceAtLeast(1), true) else bmp
            val opaque = if (small.hasAlpha()) Bitmap.createBitmap(small.width, small.height, Bitmap.Config.ARGB_8888).also { o ->
                android.graphics.Canvas(o).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(small, 0f, 0f, null) }
            } else small
            val jpg = JPEGFactory.createFromImage(doc, opaque, q)
            val newLen = jpg.cosObject.getLong(COSName.LENGTH)
            if (oldLen > 0 && newLen >= oldLen) null else jpg
        }
    } catch (_: Throwable) { null }
}
