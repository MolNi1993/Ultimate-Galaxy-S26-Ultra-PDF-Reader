package open.pdfreader.ultimate.io

import android.content.Context
import org.json.JSONArray

/**
 * V18: Offene Registerkarten dauerhaft merken (wie Xodo). Sie bleiben erhalten, wenn der Leser mit „Zurück“
 * verlassen, die App beendet oder vom System geschlossen wird; nur das Schließen eines Tabs entfernt ihn.
 */
object TabStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("tabs", Context.MODE_PRIVATE)

    data class State(val sources: List<DocSource>, val active: String?)

    fun load(ctx: Context): State {
        val p = sp(ctx)
        val list = try {
            val a = JSONArray(p.getString("open", "[]"))
            (0 until a.length()).mapNotNull { i -> runCatching { DocSource.fromJson(a.getJSONObject(i)) }.getOrNull() }
        } catch (_: Exception) { emptyList() }
        // doppelte Einträge (gleiche Datei über verschiedene Wege) nur einmal
        val out = ArrayList<DocSource>()
        for (s in list) if (out.none { it.isSameDocument(s) }) out.add(s)
        return State(out, p.getString("active", null))
    }

    fun save(ctx: Context, sources: List<DocSource>, active: DocSource?) {
        val a = JSONArray()
        for (s in sources) a.put(s.toJson())
        sp(ctx).edit().putString("open", a.toString()).putString("active", active?.uri?.toString()).apply()
    }

    fun count(ctx: Context) = load(ctx).sources.size

    fun clear(ctx: Context) = sp(ctx).edit().clear().apply()
}
