package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.LruCache
import android.view.View
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.core.PdfImages
import open.pdfreader.ultimate.core.ReflowDoc
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSession
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * V42: Bilder der PDF im Lesemodus – an ihrer Stelle im Textfluss (vor dem ersten Absatz derselben Seite, der unter
 * dem Bild beginnt; Bilder auf Seiten ohne Text vor dem nächsten Absatz). Das Bild wird als Ausschnitt der Seite
 * gezeichnet (wie in der Seitenansicht, mit Beschriftungen im Bild), Lage und Größe aus den Bildern der PDF.
 *
 * Größe: Original (Anteil an der Seitenbreite wie in der PDF), Angepasst (Spaltenbreite), Miniatur (klein, Antippen
 * klappt auf bzw. zu) und Prozent (der Originalgröße). Antippen eines Bildes (außer Miniatur): Vollbild mit Zoom.
 *
 * Die Bildlagen werden seitenweise bei Bedarf gelesen; die Abstände in der Liste kommen über [ParaAdapter.Spacing],
 * damit Absatznummern und Antippen von Text unverändert bleiben.
 */
class ReaderImages(private val a: ReaderActivity) {

    enum class Size(val key: String, val label: String) {
        ORIGINAL("original", tr("Original")), FIT("fit", tr("Angepasst")), THUMB("thumb", tr("Miniatur")), PERCENT("percent", tr("Prozent"));
        companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } ?: ORIGINAL }
    }

    /** Bild (bzw. zusammenhängende Bildteile) einer Seite: Lage in Anzeige-pt (oben links), Seitengröße. */
    class Img(val page: Int, val idx: Int, val disp: RectF, val pageW: Float) {
        val key get() = "$page:$idx"
        /** Absatz, vor dem das Bild steht (paras.size = nach dem letzten). */
        var before = -1
    }

    var enabled = true
    var size = Size.ORIGINAL
    var percent = 100
    /** Aufgeklappte Miniaturen. */
    val expanded = HashSet<String>()

    private var rd: ReflowDoc? = null
    private var session: DocSession? = null
    private val pageImgs = HashMap<Int, List<Img>>()
    private val loading = HashSet<Int>()
    private val queue = ArrayDeque<Int>()
    private var worker: Job? = null
    private val before = HashMap<Int, MutableList<Img>>()
    private val bitmaps = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt().coerceIn(12 shl 20, 96 shl 20)) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pendingBmp = HashSet<String>()
    /** Zuletzt gezeichnete Bilder (Bildschirm, für das Antippen). */
    private val drawn = ArrayList<Pair<RectF, Img>>()
    private var buildingRaster = false
    private val density = a.resources.displayMetrics.density
    private val holder = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    /** Für Tests: gelesene Seiten / zugeordnete Bilder. */
    val loadedPages: Set<Int> get() = pageImgs.keys
    fun imagesBefore(pos: Int): List<Img> = before[pos].orEmpty()
    fun allImages(): List<Img> = pageImgs.values.flatten().sortedWith(compareBy({ it.page }, { it.disp.top }))
    fun lastDrawn(): List<Pair<RectF, Img>> = drawn.toList()

    fun configure(enabled: Boolean, size: Size, percent: Int) {
        this.enabled = enabled; this.size = size; this.percent = percent.coerceIn(10, 400)
    }

    private fun sync(): ReflowDoc? {
        val r = a.adapter.rd
        val s = a.session
        if (r !== rd || s !== session) {
            rd = r; session = s
            pageImgs.clear(); loading.clear(); queue.clear(); before.clear(); drawn.clear(); expanded.clear()
            worker?.cancel(); worker = null
            bitmaps.evictAll(); pendingBmp.clear()
        }
        return r
    }

    // ------------------------------------------------------------------ Bildlagen seitenweise

    /** Seiten, deren Bilder vor Absatz [pos] stehen können: von der Seite des vorigen Absatzes bis zur eigenen. */
    private fun pagesFor(r: ReflowDoc, pos: Int): IntRange {
        if (r.paras.isEmpty()) return IntRange.EMPTY
        if (pos >= r.paras.size) return r.paras.last().page until r.pageCount
        val lo = if (pos == 0) 0 else r.paras[pos - 1].page
        return lo..r.paras[pos].page
    }

    private fun ensure(pages: IntRange) {
        for (p in pages) if (p !in pageImgs && loading.add(p)) queue.addLast(p)
        if (queue.isNotEmpty() && worker?.isActive != true) worker = a.lifecycleScope.launch { drain() }
    }

    private suspend fun drain() {
        val s = session ?: return
        val r = rd ?: return
        while (queue.isNotEmpty()) {
            val batch = ArrayList<Int>()
            while (queue.isNotEmpty() && batch.size < 6) batch.add(queue.removeFirst())
            val res = try {
                s.withDoc { doc -> batch.associateWith { p -> if (p < doc.numberOfPages) PdfImages.find(doc.getPage(p), p) else emptyList() } }
            } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; DebugLog.w("Bilder im Lesemodus: $e"); null } ?: break
            if (rd !== r || a.session !== s) return
            for ((p, list) in res) accept(s, r, p, list)
            a.reader.invalidateItemDecorations()
        }
    }

    /**
     * Bilder einer Seite übernehmen: winzige (Symbole, Linien) und Hintergründe auslassen (fast ganze Seite mit Text
     * darüber bzw. viel Text im Bild), sich berührende Teile zu einem Bild vereinen, dann in den Textfluss einordnen.
     */
    private fun accept(s: DocSession, r: ReflowDoc, p: Int, placed: List<PdfImages.Placed>) {
        loading.remove(p)
        val box = s.pageBoxes.getOrNull(p) ?: run { pageImgs[p] = emptyList(); return }
        val chars = s.charsByPage.getOrNull(p) ?: IntArray(0)
        val pageArea = box.w * box.h
        // zusammenhängende Teile vereinen (z. B. in Streifen zerlegte Bilder)
        val rects = placed.map { it.rect.copyOf() }.toMutableList()
        var merged = true
        while (merged) {
            merged = false
            loop@ for (i in rects.indices) for (j in i + 1 until rects.size) {
                val u = rects[i]; val v = rects[j]
                if (u[0] <= v[2] + 3f && v[0] <= u[2] + 3f && u[1] <= v[3] + 3f && v[1] <= u[3] + 3f) {
                    rects[i] = floatArrayOf(min(u[0], v[0]), min(u[1], v[1]), max(u[2], v[2]), max(u[3], v[3]))
                    rects.removeAt(j); merged = true; break@loop
                }
            }
        }
        val out = ArrayList<Img>()
        for (u in rects) {
            val x0 = max(u[0], box.llx); val y0 = max(u[1], box.lly); val x1 = min(u[2], box.urx); val y1 = min(u[3], box.ury)
            val w = x1 - x0; val h = y1 - y0
            if (w <= 0f || h <= 0f) continue
            if (max(w, h) < 36f || min(w, h) < 14f) continue
            var inside = 0
            for (ci in chars) { val cx = r.charX[ci] + r.charW[ci] / 2; val cy = r.charY[ci]; if (cx in x0..x1 && cy in y0..y1) inside++ }
            if (w * h >= 0.85f * pageArea && chars.size >= 40) continue       // Seitenhintergrund bzw. Scan mit Textebene
            if (inside > 250) continue                                     // Hintergrund hinter einem Textblock
            val c0 = box.toDisplay(x0, y0); val c1 = box.toDisplay(x1, y1)
            val d = RectF(min(c0[0], c1[0]), min(c0[1], c1[1]), max(c0[0], c1[0]), max(c0[1], c1[1]))
            out.add(Img(p, out.size, d, box.dispW))
        }
        out.sortBy { it.disp.top }
        // vor dem ersten Absatz derselben Seite, der unter dem Bildanfang beginnt; sonst vor dem nächsten Absatz
        val paras = r.paras
        val firstOnOrAfter = firstParaOfPage(r, p)
        for (img in out) {
            var k = firstOnOrAfter
            while (k < paras.size && paras[k].page == p && paras[k].topY < img.disp.top - 2f) k++
            img.before = k
            before.getOrPut(k) { ArrayList() }.apply { add(img); sortWith(compareBy({ it.page }, { it.disp.top })) }
        }
        pageImgs[p] = out
    }

    private fun firstParaOfPage(r: ReflowDoc, p: Int): Int {
        var lo = 0; var hi = r.paras.size
        while (lo < hi) { val m = (lo + hi) / 2; if (r.paras[m].page < p) lo = m + 1 else hi = m }
        return lo
    }

    // ------------------------------------------------------------------ Größe

    private fun columnW(parent: RecyclerView) = (parent.width - 2 * a.adapter.style.marginPx).coerceAtLeast(1)

    /** Anzeigegröße in px. */
    fun sizeOf(img: Img, cw: Int, screenH: Int): Pair<Float, Float> {
        val aspect = img.disp.height() / max(1e-3f, img.disp.width())
        val orig = img.disp.width() / max(1f, img.pageW) * cw
        val maxH = screenH * 0.85f
        if (size == Size.THUMB && img.key !in expanded) {
            var h = THUMB_DP * density; var w = h / aspect
            if (w > cw * 0.45f) { w = cw * 0.45f; h = w * aspect }
            return w to h
        }
        var w = when (size) {
            Size.ORIGINAL -> orig
            Size.FIT, Size.THUMB -> cw.toFloat()
            Size.PERCENT -> orig * percent / 100f
        }.coerceIn(8f * density, cw.toFloat())
        var h = w * aspect
        if (h > maxH) { h = maxH; w = h / aspect }
        return w to h
    }

    private fun gap() = a.adapter.style.textSizeSp * a.adapter.liveScale * density * 0.7f

    /** Zusätzlicher Platz über Absatz [pos] (Bilder davor). */
    fun topExtra(pos: Int, parent: RecyclerView): Int {
        if (!enabled) return 0
        val r = sync() ?: return 0
        if (pos !in r.paras.indices) return 0
        ensure(pagesFor(r, pos))
        // ein wenig vorauslesen
        ensure(r.paras[pos].page..r.paras[min(r.paras.size - 1, pos + 8)].page)
        val list = before[pos] ?: return 0
        val cw = columnW(parent); val sh = parent.height.takeIf { it > 0 } ?: a.resources.displayMetrics.heightPixels
        return list.sumOf { (sizeOf(it, cw, sh).second + gap()).roundToInt() }
    }

    /** Platz unter dem letzten Absatz (Bilder danach). */
    fun bottomExtra(pos: Int, parent: RecyclerView): Int {
        if (!enabled) return 0
        val r = sync() ?: return 0
        if (pos != r.paras.size - 1) return 0
        ensure(pagesFor(r, r.paras.size))
        val list = before[r.paras.size] ?: return 0
        val cw = columnW(parent); val sh = parent.height.takeIf { it > 0 } ?: a.resources.displayMetrics.heightPixels
        return list.sumOf { (sizeOf(it, cw, sh).second + gap()).roundToInt() }
    }

    // ------------------------------------------------------------------ Zeichnen

    /** Bilder vor bzw. nach den sichtbaren Absätzen zeichnen; [padAbove] = Kastenabstand über dem Absatz. */
    fun draw(c: Canvas, parent: RecyclerView, padAbove: (Int) -> Float) {
        drawn.clear()
        if (!enabled) return
        val r = rd ?: return
        val cw = columnW(parent); val sh = parent.height
        val left0 = a.adapter.style.marginPx.toFloat()
        for (i in 0 until parent.childCount) {
            val v = parent.getChildAt(i)
            val pos = parent.getChildAdapterPosition(v)
            if (pos < 0) continue
            before[pos]?.let { list ->
                val sizes = list.map { sizeOf(it, cw, sh) }
                var y = v.top + v.translationY - padAbove(pos) - sizes.sumOf { (it.second + gap()).toDouble() }.toFloat()
                for ((k, img) in list.withIndex()) {
                    val (w, h) = sizes[k]
                    val rect = RectF(left0 + (cw - w) / 2f, y, left0 + (cw + w) / 2f, y + h)
                    drawOne(c, parent, img, rect)
                    y += h + gap()
                }
            }
            if (pos == r.paras.size - 1) before[r.paras.size]?.let { list ->
                var y = v.bottom + v.translationY + gap()
                for (img in list) {
                    val (w, h) = sizeOf(img, cw, sh)
                    val rect = RectF(left0 + (cw - w) / 2f, y, left0 + (cw + w) / 2f, y + h)
                    drawOne(c, parent, img, rect)
                    y += h + gap()
                }
            }
        }
    }

    private fun drawOne(c: Canvas, parent: RecyclerView, img: Img, rect: RectF) {
        if (rect.bottom < -50 || rect.top > parent.height + 50) return
        drawn.add(RectF(rect) to img)
        val wantW = bucket(rect.width())
        val bmp = bitmaps.get("${img.key}@$wantW") ?: bestCached(img)
        if (bmp != null) c.drawBitmap(bmp, null, rect, bmpPaint)
        else {
            holder.color = if (a.adapter.style.dark) Color.argb(40, 255, 255, 255) else Color.argb(22, 0, 0, 0)
            c.drawRoundRect(rect, 4 * density, 4 * density, holder)
        }
        if (bitmaps.get("${img.key}@$wantW") == null) request(img, wantW)
        // Miniatur: kleines Zeichen zum Aufklappen
        if (size == Size.THUMB) {
            val open = img.key in expanded
            val rr = 9f * density
            val cx = rect.right - rr - 3 * density; val cy = rect.bottom - rr - 3 * density
            holder.color = Color.argb(170, 0, 0, 0); c.drawCircle(cx, cy, rr, holder)
            hintPaint.color = Color.WHITE; hintPaint.textSize = 13f * density
            c.drawText(if (open) "−" else "+", cx, cy + 4.5f * density, hintPaint)
        }
    }

    private fun bucket(w: Float) = (((w / 64f).toInt() + 1) * 64).coerceIn(64, 2048)

    private fun bestCached(img: Img): Bitmap? {
        var best: Bitmap? = null
        for (w in 64..2048 step 64) bitmaps.get("${img.key}@$w")?.let { if (best == null || it.width > best!!.width) best = it }
        return best
    }

    private fun request(img: Img, outW: Int) {
        val k = "${img.key}@$outW"
        if (!pendingBmp.add(k)) return
        if (!ensureRasterizer()) { pendingBmp.remove(k); return }
        val gen = rd
        a.pages.queue.region(img.page, img.disp.left, img.disp.top, img.disp.width(), img.disp.height(), outW) { bmp ->
            pendingBmp.remove(k)
            if (bmp != null && rd === gen) { bitmaps.put(k, bmp); a.reader.invalidate() }
        }
    }

    /** Seitenbilder kommen aus der Darstellungskopie – im Lesemodus bei Bedarf erst anlegen. */
    private fun ensureRasterizer(): Boolean {
        if (a.pages.queue.rasterizer != null) return true
        if (buildingRaster) return false
        val s = a.session ?: return false
        buildingRaster = true
        a.lifecycleScope.launch {
            val f = try { s.renderFile ?: s.buildRenderCopy() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; null }
            if (a.session === s && a.pages.queue.rasterizer == null && f != null)
                a.pages.setRasterizer(try { RasterizerFactory.create(f) } catch (_: Exception) { null })
            buildingRaster = false
            a.reader.invalidate()
        }
        return false
    }

    // ------------------------------------------------------------------ Antippen

    /** Antippen bei (x, y) in der Leseliste: Miniatur auf-/zuklappen bzw. Vollbild. true = Bild getroffen. */
    fun tap(x: Float, y: Float): Boolean {
        if (!enabled) return false
        val hit = drawn.lastOrNull { it.first.contains(x, y) }?.second ?: return false
        if (size == Size.THUMB) {
            if (!expanded.remove(hit.key)) expanded.add(hit.key)
            DebugLog.i("Lesemodus-Bild S.${hit.page + 1} ${if (hit.key in expanded) "aufgeklappt" else "zugeklappt"}")
            a.reader.invalidateItemDecorations()
        } else viewer(hit)
        return true
    }

    /** Für Tests: zuletzt geöffnetes Vollbild. */
    var lastViewer: android.app.Dialog? = null
        private set

    /** Vollbild mit Zoom (zwei Finger, Doppeltippen), „Seite“ springt in die Seitenansicht. */
    fun viewer(img: Img) {
        val dm = a.resources.displayMetrics
        val iv = ZoomImageView(a)
        val root = android.widget.FrameLayout(a).apply { setBackgroundColor(Color.BLACK); addView(iv, android.widget.FrameLayout.LayoutParams(-1, -1)) }
        val dlg = android.app.Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val bar = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
            fun btn(t: String, f: () -> Unit) = android.widget.TextView(a).apply {
                text = t; setTextColor(Color.WHITE); textSize = 15f; setPadding((14 * density).toInt(), (10 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
                setBackgroundColor(Color.argb(120, 0, 0, 0)); setOnClickListener { f() }
            }
            addView(btn("✕") { dlg.dismiss() })
            addView(android.view.View(a), android.widget.LinearLayout.LayoutParams(0, 1, 1f))
            addView(btn(tr("Seite {1}", img.page + 1)) { dlg.dismiss(); a.setPageMode(true); a.goToPage(img.page) })
        }
        root.addView(bar, android.widget.FrameLayout.LayoutParams(-1, -2))
        dlg.setContentView(root)
        bestCached(img)?.let { iv.setImage(it) }
        val outW = min(max(dm.widthPixels, dm.heightPixels) * 2, 3000)
        if (ensureRasterizer()) a.pages.queue.region(img.page, img.disp.left, img.disp.top, img.disp.width(), img.disp.height(), outW) { b -> if (b != null) iv.setImage(b) }
        lastViewer = dlg
        DebugLog.i("Lesemodus-Bild S.${img.page + 1}: Vollbild")
        dlg.show()
    }

    companion object { const val THUMB_DP = 72f }
}

/** Bild mit Zoom (zwei Finger), Verschieben und Doppeltippen (einpassen ↔ 2,5×). */
class ZoomImageView(ctx: android.content.Context) : View(ctx) {
    private var bmp: Bitmap? = null
    private val m = android.graphics.Matrix()
    private var scale = 1f; private var fit = 1f
    private var tx = 0f; private var ty = 0f
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val scaler = android.view.ScaleGestureDetector(ctx, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
            val ns = (scale * d.scaleFactor).coerceIn(fit * 0.8f, fit * 8f)
            val f = ns / scale
            tx = d.focusX - (d.focusX - tx) * f; ty = d.focusY - (d.focusY - ty) * f
            scale = ns; invalidate(); return true
        }
    })
    private val gestures = android.view.GestureDetector(ctx, object : android.view.GestureDetector.SimpleOnGestureListener() {
        override fun onScroll(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, dx: Float, dy: Float): Boolean { tx -= dx; ty -= dy; invalidate(); return true }
        override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
            val ns = if (scale > fit * 1.2f) fit else fit * 2.5f
            val f = ns / scale
            tx = e.x - (e.x - tx) * f; ty = e.y - (e.y - ty) * f; scale = ns
            if (ns == fit) center()
            invalidate(); return true
        }
    })

    fun setImage(b: Bitmap) {
        val old = bmp
        bmp = b
        if (old == null || width == 0) post { reset() } else {
            // schärferes Bild: gleiche Lage beibehalten
            val f = old.width.toFloat() / b.width; scale *= f; fit *= f; invalidate()
        }
    }
    private fun reset() {
        val b = bmp ?: return
        if (width == 0 || height == 0) return
        fit = min(width.toFloat() / b.width, height.toFloat() / b.height); scale = fit; center(); invalidate()
    }
    private fun center() { val b = bmp ?: return; tx = (width - b.width * scale) / 2f; ty = (height - b.height * scale) / 2f }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { reset() }
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean { scaler.onTouchEvent(e); gestures.onTouchEvent(e); return true }
    override fun onDraw(c: Canvas) {
        val b = bmp ?: return
        m.reset(); m.postScale(scale, scale); m.postTranslate(tx, ty)
        c.drawBitmap(b, m, paint)
    }
}
