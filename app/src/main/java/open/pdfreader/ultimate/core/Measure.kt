package open.pdfreader.ultimate.core

import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

/**
 * V14: Messwerkzeuge wie in Xodo (Distanz, Umfang, Fläche).
 * Daten im Shape (JSON): {"measure":"dist|perim|area","unit":"cm","scale":1.0}
 * scale = Maßstabszahl (Maßstab 1 : scale), unit = Anzeigeeinheit; Wert = Länge auf der Seite in unit × scale.
 */
object Measure {
    val UNITS = listOf("mm", "cm", "m", "in", "ft", "pt")

    fun data(kind: String, unit: String, scale: Float): String =
        JSONObject().put("measure", kind).put("unit", unit).put("scale", scale.toDouble()).toString()

    fun info(s: Shape): Triple<String, String, Float>? {
        if (s.data.isBlank() || !s.data.contains("measure")) return null
        return try {
            val o = JSONObject(s.data)
            val k = o.optString("measure").takeIf { it.isNotEmpty() } ?: return null
            Triple(k, o.optString("unit", "cm"), o.optDouble("scale", 1.0).toFloat())
        } catch (_: Exception) { null }
    }

    /** Punkte (PDF-pt) → Einheit auf der Seite. */
    fun ptTo(unit: String, v: Float): Float = when (unit) {
        "mm" -> v / 72f * 25.4f
        "cm" -> v / 72f * 2.54f
        "m" -> v / 72f * 0.0254f
        "in" -> v / 72f
        "ft" -> v / 72f / 12f
        else -> v
    }

    fun value(s: Shape): Float? {
        val (k, unit, sc) = info(s) ?: return null
        val v = s.pts.firstOrNull() ?: return null
        return when (k) {
            "dist" -> if (v.size >= 4) ptTo(unit, hypot(v[2] - v[0], v[3] - v[1])) * sc else null
            "perim" -> {
                var len = 0f; var i = 2
                while (i + 1 < v.size) { len += hypot(v[i] - v[i - 2], v[i + 1] - v[i - 1]); i += 2 }
                ptTo(unit, len) * sc
            }
            "area" -> {
                var a2 = 0f; val n = v.size / 2
                for (i in 0 until n) { val j = (i + 1) % n; a2 += v[2 * i] * v[2 * j + 1] - v[2 * j] * v[2 * i + 1] }
                val one = ptTo(unit, 1f) * sc
                abs(a2) / 2f * one * one
            }
            else -> null
        }
    }

    fun label(s: Shape): String? {
        val (k, unit, _) = info(s) ?: return null
        val v = value(s) ?: return null
        val num = String.format(Locale.GERMANY, if (v >= 100) "%.1f" else "%.2f", v)
        return if (k == "area") "$num $unit²" else "$num $unit"
    }

    /** Ankerpunkt des Labels (Benutzerraum): Mitte (Distanz), letzter Punkt (Umfang), Schwerpunkt (Fläche). */
    fun anchor(s: Shape): FloatArray? {
        val (k, _, _) = info(s) ?: return null
        val v = s.pts.firstOrNull() ?: return null
        if (v.size < 4) return null
        return when (k) {
            "dist" -> floatArrayOf((v[0] + v[2]) / 2f, (v[1] + v[3]) / 2f)
            "perim" -> floatArrayOf(v[v.size - 2], v[v.size - 1])
            else -> { var x = 0f; var y = 0f; val n = v.size / 2; for (i in 0 until n) { x += v[2 * i]; y += v[2 * i + 1] }; floatArrayOf(x / n, y / n) }
        }
    }

    /** Maßstab als Text, z. B. „1 : 100, m“. */
    fun scaleText(unit: String, scale: Float) = "1 : ${trim(scale)}, $unit"
    private fun trim(f: Float) = if (f == f.toInt().toFloat()) f.toInt().toString() else String.format(Locale.GERMANY, "%.3f", f).trimEnd('0').trimEnd(',')
}
