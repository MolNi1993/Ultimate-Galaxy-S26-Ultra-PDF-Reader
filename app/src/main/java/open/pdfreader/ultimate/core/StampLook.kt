package open.pdfreader.ultimate.core

/** V17: Aussehen der Stempel wie Xodo (Umriss, Tönung, Rand) – gemeinsam für Bildschirm und PDF. */
object StampLook {
    /** Länge der Pfeilspitze im Verhältnis zur Höhe. */
    const val TIP = 0.42f

    /** Umriss als Polygon (y beliebig gerichtet): 0 Kasten, 1 Spitze links, 2 Spitze rechts. */
    fun outline(x0: Float, y0: Float, x1: Float, y1: Float, form: Int): FloatArray {
        val h = kotlin.math.abs(y1 - y0); val t = h * TIP; val cy = (y0 + y1) / 2f
        return when (form) {
            1 -> floatArrayOf(x0 + t, y0, x1, y0, x1, y1, x0 + t, y1, x0, cy)
            2 -> floatArrayOf(x0, y0, x1 - t, y0, x1, cy, x1 - t, y1, x0, y1)
            else -> floatArrayOf(x0, y0, x1, y0, x1, y1, x0, y1)
        }
    }

    private fun mix(a: Int, b: Int, f: Float): Int {
        fun ch(sh: Int) = ((((a shr sh) and 0xFF) * (1 - f)) + (((b shr sh) and 0xFF) * f)).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Helle Tönung der Textfarbe (Xodo-Standardstempel). */
    fun tint(c: Int) = mix(c or 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0.82f)
    /** Rechte Seite des Verlaufs. */
    fun lighter(c: Int) = mix(c or 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0.55f)
    /** Randfarbe: Textfarbe, etwas aufgehellt. */
    fun border(text: Int, bg: Int) = mix(text or 0xFF000000.toInt(), bg or 0xFF000000.toInt(), 0.35f)

    /** Xodo „Neuer benutzerdefinierter Stempel“: sechs Farben (Grund, Text). */
    val CUSTOM_COLORS = listOf(
        0xFFD9EAD3.toInt() to 0xFF2E7D32.toInt(),
        0xFFF9D2D2.toInt() to 0xFFC62828.toInt(),
        0xFFDDE3F5.toInt() to 0xFF2B3990.toInt(),
        0xFFF4E838.toInt() to 0xFF3E3A00.toInt(),
        0xFF8E7CC3.toInt() to 0xFF1E1446.toInt(),
        0xFFD4553F.toInt() to 0xFF2A0904.toInt(),
    )
    val GREEN = 0xFF2E7D32.toInt(); val BLUE = 0xFF2B3990.toInt(); val RED = 0xFFB71C1C.toInt()
}
