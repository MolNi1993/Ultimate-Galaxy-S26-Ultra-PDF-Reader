package open.pdfreader.ultimate.io

import open.pdfreader.ultimate.App

/**
 * V48: Eigene Voreinstellungen. Liegt beim Bauen ein Ordner private/assets/defaults/ im Projekt, kommen seine Dateien
 * in die App (siehe app/build.gradle.kts). So lassen sich persönliche Standardtexte außerhalb des Quellcodes halten.
 *
 *   prompt_share.txt        Standardtext von „Zu KI mit Übersetzungsbefehl“
 *   prompt_annotations.txt  Auftrag der Taste „GPT“ im Dialog „Anmerkungen exportieren“
 */
object Defaults {
    private val cache = HashMap<String, String?>()

    fun text(name: String): String? = synchronized(cache) {
        if (name in cache) return cache[name]
        val t = try {
            App.instance?.assets?.open("defaults/$name.txt")?.bufferedReader(Charsets.UTF_8)?.use { it.readText().trim() }?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) { null }
        if (App.instance != null) cache[name] = t
        t
    }
}
