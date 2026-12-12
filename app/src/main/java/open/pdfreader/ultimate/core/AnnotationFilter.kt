package open.pdfreader.ultimate.core

import open.pdfreader.ultimate.i18n.tr
import org.json.JSONArray
import org.json.JSONObject

internal data class AnnotationFilter(
    val mode: Mode = Mode.ALL,
    val types: Set<String> = emptySet(),
    val colors: Set<Int> = emptySet(),
) {
    enum class Mode(val label: String) {
        ALL(tr("Alle Anmerkungen anzeigen")),
        HIDDEN(tr("Alle Anmerkungen ausblenden")),
        BOTH(tr("Filter anwenden")),
        LIST(tr("Filter nur auf Anmerkungsliste anwenden")),
    }

    fun inDocument(kind: String, color: Int) = when (mode) {
        Mode.HIDDEN -> false
        Mode.BOTH -> matches(kind, color)
        else -> true
    }

    fun inList(kind: String, color: Int) = (mode != Mode.BOTH && mode != Mode.LIST) || matches(kind, color)

    private fun matches(kind: String, color: Int) =
        (types.isEmpty() || kind in types) && (colors.isEmpty() || (color and 0xFFFFFF) in colors)

    fun json() = JSONObject().put("mode", mode.name).put("types", JSONArray(types.toList())).put("colors", JSONArray(colors.toList()))

    companion object {
        fun from(o: JSONObject?): AnnotationFilter {
            if (o == null) return AnnotationFilter()
            val kinds = o.optJSONArray("types")
            val palette = o.optJSONArray("colors")
            return AnnotationFilter(
                Mode.entries.firstOrNull { it.name == o.optString("mode") } ?: Mode.ALL,
                List(kinds?.length() ?: 0) { kinds!!.optString(it) }.toSet(),
                List(palette?.length() ?: 0) { palette!!.optInt(it) }.toSet(),
            )
        }

        fun kind(shape: Shape) = ShapeData.label(shape)
    }
}
