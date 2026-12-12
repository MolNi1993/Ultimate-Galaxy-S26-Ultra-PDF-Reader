package open.pdfreader.ultimate

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import open.pdfreader.ultimate.core.PageBox
import open.pdfreader.ultimate.ui.PageView
import open.pdfreader.ultimate.ui.PageRenderQueue
import open.pdfreader.ultimate.ui.Rasterizer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V6ReaderTest {
    @Test fun smartMarkerFollowsAnImageLineWithoutTextLayer() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val view = PageView(context)
        val mode = View.MeasureSpec.EXACTLY
        view.measure(View.MeasureSpec.makeMeasureSpec(600, mode), View.MeasureSpec.makeMeasureSpec(800, mode))
        view.layout(0, 0, 600, 800)
        val box = PageBox(0f, 0f, 600f, 800f, 0)
        val image = object : Rasterizer {
            override fun render(page: Int, bmp: Bitmap, m: Matrix) {
                bmp.eraseColor(Color.WHITE)
                val canvas = android.graphics.Canvas(bmp)
                val ink = android.graphics.Paint().apply { color = Color.BLACK }
                canvas.drawRect(bmp.width * 0.1f, bmp.height * 0.24f, bmp.width * 0.9f, bmp.height * 0.26f, ink)
            }
            override fun close() = Unit
        }
        view.setDocument(listOf(box), image)
        val width = view.baseWidth(0)
        view.queue.requestBase(0, width, 600f, 800f)
        val deadline = System.nanoTime() + 3_000_000_000L
        while (view.queue.base(0, width) == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        try {
            assertNotNull(view.queue.base(0, width))
            val band = requireNotNull(view.smartBand(0, 96f, 597f, 280f, 597f))
            assertTrue(band[1] < 600f && band[3] > 600f)
            assertTrue(band[3] - band[1] in 15f..23f)
            assertNull(view.smartBand(0, 96f, 450f, 280f, 450f))
        } finally {
            view.queue.release()
        }
    }

    @Test fun continuousNavigationGeometryAndZoomPolicy() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val view = PageView(ctx)
        val width = 900
        val height = 1300
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, height)
        view.setDocument(List(6) { PageBox(0f, 0f, 600f, 800f, 0) }, null)
        assertTrue(view.screenRect(0)!!.top < view.screenRect(1)!!.top)
        view.zoomBy(1.5f)
        assertTrue(view.zoom > 1f)
        view.goToPage(2)
        assertEquals(1f, view.zoom, 0.01f)
        assertEquals(2, view.currentPage)
        view.cfg = PageView.Cfg(horizontal = true, rtl = true, keepZoom = true, fit = 1)
        assertTrue(view.screenRect(0)!!.left > view.screenRect(1)!!.left)
        view.resetZoom()
        assertTrue(view.screenRect(2)!!.height() in 1000f..1300f)
        view.zoomBy(1.4f)
        view.goToPage(4)
        assertEquals(1.4f, view.zoom, 0.01f)
        view.cfg = PageView.Cfg(spread = 2, continuous = false, fit = 0)
        view.goToPage(0)
        assertTrue(view.screenRect(0)!!.right < view.screenRect(1)!!.left)
        assertNull(view.screenRect(2))
        view.nextPage(1)
        assertNotNull(view.screenRect(2))
        assertNotNull(view.screenRect(3))
        assertNull(view.screenRect(0))
        view.queue.release()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun oldTabRenderCannotReplaceTheNewTabCache() {
        val queue = PageRenderQueue {}
        val posted = CountDownLatch(1)
        fun renderer(color: Int, close: () -> Unit = {}) = object : Rasterizer {
            override fun render(page: Int, bmp: Bitmap, m: Matrix) { bmp.eraseColor(color) }
            override fun close() { close() }
        }
        try {
            queue.setRasterizer(renderer(Color.RED) { posted.countDown() })
            queue.requestBase(0, 8, 8f, 8f)
            val deadline = System.nanoTime() + 2_000_000_000L
            while (queue.base(0, 8) == null && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(Color.RED, queue.base(0, 8)?.getPixel(0, 0))
            queue.requestBase(0, 9, 9f, 9f)
            val oldFrameQueued = CountDownLatch(1)
            val worker = org.robolectric.util.ReflectionHelpers.getField<android.os.Handler>(queue, "bg")
            worker.post { oldFrameQueued.countDown() }
            assertTrue(oldFrameQueued.await(2, TimeUnit.SECONDS))
            queue.setRasterizer(renderer(Color.BLUE))
            assertTrue(posted.await(2, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(queue.base(0, 9))
            queue.requestBase(0, 9, 9f, 9f)
            val waitForBlue = System.nanoTime() + 2_000_000_000L
            while (queue.base(0, 9) == null && System.nanoTime() < waitForBlue) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(Color.BLUE, queue.base(0, 9)?.getPixel(0, 0))
        } finally {
            queue.release()
        }
    }
}
