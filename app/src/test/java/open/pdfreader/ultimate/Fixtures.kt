package open.pdfreader.ultimate

import org.junit.Assume
import java.io.InputStream

/**
 * V48: Prüfdateien aus src/test/resources. Fehlt eine Datei (die Beispiel-PDFs sind nicht Teil des Quellcodes),
 * wird der betreffende Test übersprungen statt abgebrochen.
 */
object Fixtures {
    fun stream(name: String): InputStream {
        val s = Fixtures::class.java.classLoader!!.getResourceAsStream(name)
        Assume.assumeTrue("Prüfdatei $name fehlt – Test übersprungen", s != null)
        return s!!
    }
}
