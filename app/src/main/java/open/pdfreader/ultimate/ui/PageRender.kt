package open.pdfreader.ultimate.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import open.pdfreader.ultimate.io.DebugLog
import java.io.File

/** Zeichnet PDF-Seiten in Bitmaps (Seitenpunkte → Bitmap-Pixel über eine Matrix). */
interface Rasterizer {
    fun render(page: Int, bmp: Bitmap, m: Matrix)
    fun close()
}

/** Android-PdfRenderer (PDFium) – schnell und genau. */
class AndroidRasterizer(file: File) : Rasterizer {
    private val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val r = PdfRenderer(pfd)

    @Synchronized
    override fun render(page: Int, bmp: Bitmap, m: Matrix) {
        if (page !in 0 until r.pageCount) return
        bmp.eraseColor(Color.WHITE)
        r.openPage(page).use { p -> p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
    }

    @Synchronized
    override fun close() { try { r.close() } catch (_: Exception) {}; try { pfd.close() } catch (_: Exception) {} }
}

/**
 * Hintergrund-Renderer mit Zwischenspeicher: Grundbild je Seite (Seite passt in die Ansicht) und
 * ein Detailbild des sichtbaren Ausschnitts bei starkem Zoom.
 */
class PageRenderQueue(private val onReady: () -> Unit) {
    private val thread = HandlerThread("seiten").apply { start() }
    private val bg = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    @Volatile var rasterizer: Rasterizer? = null
        private set
    @Volatile private var generation = 0

    // V13: Der Zwischenspeicher war mit 1/5 des Heaps (≈ 7 Seiten) kleiner als Sichtbereich + Vorausladen –
    // Seiten verdrängten sich gegenseitig und erschienen beim Scrollen kurz weiß („Flimmern“).
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() * 0.35).toLong().coerceIn(48L shl 20, 320L shl 20).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** V13: kleine Vorschaubilder je Seite – werden sofort gezeigt, bis das scharfe Bild fertig ist (nie weiße Seite). */
    private val previews = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 10).toInt().coerceIn(16 shl 20, 64 shl 20)) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }
    private val pendingPreview = HashSet<Int>()

    fun preview(page: Int): Bitmap? = previews.get(page)

    /** V13: scharfe Seitenbilder freigeben (Speicherdruck); Vorschauen bleiben, sichtbare Seiten zeigt PageView weiter. */
    fun trimFullRes() { cache.evictAll(); baseWidths.clear() }

    fun requestPreview(page: Int, dispW: Float, dispH: Float, front: Boolean) {
        if (previews.get(page) != null) return
        synchronized(pendingPreview) { if (!pendingPreview.add(page)) return }
        val gen = generation
        val job = Runnable {
            val r = rasterizer
            if (r == null || gen != generation) { synchronized(pendingPreview) { if (gen == generation) pendingPreview.remove(page) }; return@Runnable }
            try {
                val w = PREVIEW_W
                val h = (w * dispH / dispW).toInt().coerceIn(1, 4 * PREVIEW_W)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                r.render(page, bmp, Matrix().apply { setScale(w / dispW, h / dispH) })
                main.post ready@{
                    if (gen != generation) return@ready
                    previews.put(page, bmp)
                    synchronized(pendingPreview) { pendingPreview.remove(page) }
                    onReady()
                }
            } catch (e: Throwable) {
                synchronized(pendingPreview) { if (gen == generation) pendingPreview.remove(page) }
            }
        }
        enqueue(job, front)
    }

    /** V23 (Akku): Aufträge mit Kennung, damit noch nicht begonnene beim Verlassen der App verworfen werden können. */
    private fun enqueue(job: Runnable, front: Boolean) {
        val msg = android.os.Message.obtain(bg, job).apply { obj = QUEUED }
        if (front) bg.sendMessageAtFrontOfQueue(msg) else bg.sendMessage(msg)
    }

    /** V23 (Akku): Noch wartende Vorschau-/Seitenbilder (v. a. Vorausladen) verwerfen, solange die App nicht sichtbar ist.
     *  Fertige Bilder bleiben im Zwischenspeicher; beim nächsten Zeichnen werden fehlende Bilder neu angefordert. */
    fun dropQueued() {
        bg.removeCallbacksAndMessages(QUEUED)
        synchronized(pending) { pending.clear() }
        synchronized(pendingPreview) { pendingPreview.clear() }
    }

    private val pending = HashSet<String>()
    // Letzte Rasterbreite je Seite für Größenwechsel während des Nachladens.
    private val baseWidths = HashMap<Int, Int>()

    class Detail(val page: Int, val zoom: Float, val left: Float, val top: Float, val bmp: Bitmap)
    @Volatile var details: List<Detail> = emptyList()
        private set

    fun setRasterizer(r: Rasterizer?) {
        val old = rasterizer
        generation++
        rasterizer = r
        synchronized(pending) { pending.clear() }
        cache.evictAll()
        previews.evictAll()
        synchronized(pendingPreview) { pendingPreview.clear() }
        baseWidths.clear()
        details = emptyList()
        if (old != null) bg.post { old.close() }
    }

    fun key(page: Int, w: Int) = "$page@$w"

    fun base(page: Int, w: Int): Bitmap? = cache.get(key(page, w))

    fun cachedBase(page: Int): Bitmap? = baseWidths[page]?.let { base(page, it) }

    /** Grundbild anfordern: Breite w px, Seitengröße in pt (Anzeige). */
    fun requestBase(page: Int, w: Int, dispW: Float, dispH: Float, visible: Boolean = false) {
        val k = key(page, w)
        if (cache.get(k) != null) return
        synchronized(pending) { if (!pending.add(k)) return }
        val gen = generation
        val render = Runnable {
            val r = rasterizer
            if (r == null || gen != generation) {
                synchronized(pending) { if (gen == generation) pending.remove(k) }
                return@Runnable
            }
            try {
                val h = (w * dispH / dispW).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val m = Matrix().apply { setScale(w / dispW, h / dispH) }
                r.render(page, bmp, m)
                main.post ready@{
                    if (gen != generation) return@ready
                    cache.put(k, bmp)
                    baseWidths[page] = w
                    synchronized(pending) { pending.remove(k) }
                    onReady()
                }
            } catch (e: Throwable) {
                DebugLog.w("Seite ${page + 1} nicht darstellbar: $e")
                synchronized(pending) { if (gen == generation) pending.remove(k) }
            }
        }
        enqueue(render, visible)
    }

    @Volatile private var detailToken = 0

    /** Detailbilder für sichtbare Ausschnitte (Inhaltskoordinaten = Layout × Zoom). */
    fun requestDetails(jobs: List<DetailJob>) {
        val token = ++detailToken
        val gen = generation
        bg.removeCallbacksAndMessages(DETAIL)
        bg.postAtTime({
            val r = rasterizer ?: return@postAtTime
            val out = ArrayList<Detail>()
            for (j in jobs) {
                if (token != detailToken || gen != generation) return@postAtTime
                try {
                    val bmp = Bitmap.createBitmap(j.w, j.h, Bitmap.Config.ARGB_8888)
                    r.render(j.page, bmp, j.m)
                    out.add(Detail(j.page, j.zoom, j.left, j.top, bmp))
                } catch (e: Throwable) { DebugLog.w("Detailbild S.${j.page + 1}: $e") }
            }
            main.post { if (token == detailToken && gen == generation) { details = out; onReady() } }
        }, DETAIL, android.os.SystemClock.uptimeMillis())
    }

    fun clearDetails() { detailToken++; details = emptyList() }

    data class DetailJob(val page: Int, val zoom: Float, val left: Float, val top: Float, val w: Int, val h: Int, val m: Matrix)

    /** Einzelbild (z. B. Miniatur) synchron im Hintergrund erzeugen. */
    fun thumb(page: Int, w: Int, dispW: Float, dispH: Float, cb: (Bitmap?) -> Unit) {
        val gen = generation
        bg.post {
            val r = rasterizer
            val bmp = try {
                if (r == null || gen != generation) null else {
                    val h = (w * dispH / dispW).toInt().coerceAtLeast(1)
                    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { r.render(page, it, Matrix().apply { setScale(w / dispW, h / dispH) }) }
                }
            } catch (_: Throwable) { null }
            main.post { cb(bmp.takeIf { gen == generation }) }
        }
    }

    /**
     * V42: Ausschnitt einer Seite (Anzeige-pt, oben links [left]/[top], Größe [w] × [h]) in [outW] px Breite –
     * für Bilder im Lesemodus. Ergebnis auf dem Hauptthread (null, wenn nicht darstellbar).
     */
    fun region(page: Int, left: Float, top: Float, w: Float, h: Float, outW: Int, cb: (Bitmap?) -> Unit) {
        val gen = generation
        bg.post {
            val r = rasterizer
            val bmp = try {
                if (r == null || gen != generation || w <= 0f || h <= 0f) null else {
                    val sc = outW / w
                    val outH = (h * sc).toInt().coerceIn(1, 8192)
                    Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also {
                        r.render(page, it, Matrix().apply { setTranslate(-left, -top); postScale(sc, sc) })
                    }
                }
            } catch (_: Throwable) { null }
            main.post { cb(bmp.takeIf { gen == generation }) }
        }
    }

    fun release() {
        setRasterizer(null)
        thread.quitSafely()
    }

    companion object {
        private val DETAIL = Any()
        private val QUEUED = Any()
        private const val PREVIEW_W = 360
    }
}
