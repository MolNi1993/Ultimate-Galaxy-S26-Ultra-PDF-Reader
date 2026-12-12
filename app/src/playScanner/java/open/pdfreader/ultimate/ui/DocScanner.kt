package open.pdfreader.ultimate.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.result.IntentSenderRequest
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult

/**
 * V48: Brücke zum Dokumentscanner der Google Play-Dienste (Rahmen erkennen, Zuschneiden, Filter, mehrere Seiten).
 * Diese Fassung wird nur mit `playServicesScanner=true` in edition.properties gebaut; sonst gilt die Fassung in
 * src/noPlayScanner, und das Werkzeug „Kamera“ nimmt einzelne Fotos mit der Kamera-App auf.
 */
object DocScanner {
    const val AVAILABLE = true

    /** Scanner starten; [unavailable] wird gerufen, wenn er auf dem Gerät nicht zur Verfügung steht. */
    fun start(a: ReaderActivity, unavailable: (Throwable?) -> Unit) {
        try {
            val opts = GmsDocumentScannerOptions.Builder()
                .setGalleryImportAllowed(true)
                .setPageLimit(30)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                .build()
            GmsDocumentScanning.getClient(opts).getStartScanIntent(a)
                .addOnSuccessListener { sender -> a.scanLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
                .addOnFailureListener { e -> unavailable(e) }
        } catch (e: Throwable) {
            unavailable(e)
        }
    }

    /** Bilder der gescannten Seiten aus dem Ergebnis des Scanners. */
    fun pages(data: Intent?): List<Uri> =
        try { GmsDocumentScanningResult.fromActivityResultIntent(data)?.pages?.map { it.imageUri }.orEmpty() } catch (e: Throwable) { emptyList() }
}
