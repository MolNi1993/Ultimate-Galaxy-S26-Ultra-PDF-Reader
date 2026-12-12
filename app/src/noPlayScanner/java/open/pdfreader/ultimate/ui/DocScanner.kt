package open.pdfreader.ultimate.ui

import android.content.Intent
import android.net.Uri

/**
 * V48: Fassung ohne den Dokumentscanner der Google Play-Dienste (`playServicesScanner=false` in edition.properties).
 * Die App enthält dann keine Google-Bibliotheken; das Werkzeug „Kamera“ nimmt einzelne Fotos mit der Kamera-App auf.
 */
object DocScanner {
    const val AVAILABLE = false

    @Suppress("UNUSED_PARAMETER")
    fun start(a: ReaderActivity, unavailable: (Throwable?) -> Unit) = unavailable(null)

    @Suppress("UNUSED_PARAMETER")
    fun pages(data: Intent?): List<Uri> = emptyList()
}
