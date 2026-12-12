package open.pdfreader.ultimate.io

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import androidx.preference.PreferenceManager
import open.pdfreader.ultimate.core.MarkType

/** Einstellungen (Schlüssel identisch mit res/xml/settings.xml). */
class Prefs(ctx: Context) {
    val sp: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(ctx)

    // Stift
    /** handles = vormarkieren + Anfasser (wie Xodo-Seitenansicht), stroke = Strich markiert sofort (V1). */
    var markMode: String
        get() = sp.getString("mark_mode", "handles") ?: "handles"
        set(v) = sp.edit().putString("mark_mode", v).apply()
    val handleMode get() = markMode == "handles"
    val magnifier get() = sp.getBoolean("magnifier", true)
    /** Finger lange drücken: "select" = Text auswählen (Kopieren, Markieren …), "mark" = sofort markieren (V1). */
    val longPressSelect get() = (sp.getString("longpress_action", "select") ?: "select") == "select"
    /** Mit dem Finger zeichnen/markieren, wenn ein Werkzeug aktiv ist (dann zwei Finger zum Scrollen). */
    var fingerDraw: Boolean
        get() = sp.getBoolean("finger_draw", false)
        set(v) = sp.edit().putBoolean("finger_draw", v).apply()
    /** Standardwerkzeug des Stifts in der Seitenansicht (Name von Tool). */
    var defaultPenTool: String
        get() = sp.getString("default_pen_tool", "HIGHLIGHT") ?: "HIGHLIGHT"
        set(v) = sp.edit().putString("default_pen_tool", v).apply()
    val continuousAnnot get() = sp.getBoolean("continuous_annot", true)
    /** V40 (Punkt 5): Formularfelder beim Verschieben an Textzeilen ausrichten. */
    val fieldSnap get() = sp.getBoolean("field_snap", true)
    /** V40 (Punkt 7): zuletzt gesuchte Begriffe (PDF-Suche), neueste zuerst. */
    var searchHistory: List<String>
        get() = (sp.getString("search_history", "") ?: "").split('\n').filter { it.isNotBlank() }
        set(v) { sp.edit().putString("search_history", v.filter { it.isNotBlank() }.distinct().take(30).joinToString("\n")).apply() }
    val snapAngles get() = sp.getBoolean("snap_angles", true)
    /** V14: Messwerkzeuge – Anzeigeeinheit und Maßstab 1 : measureScale. */
    var measureUnit: String
        get() = sp.getString("measure_unit", "cm") ?: "cm"
        set(v) { sp.edit().putString("measure_unit", v).apply() }
    var measureScale: Float
        get() = (sp.getString("measure_scale", "1") ?: "1").replace(',', '.').toFloatOrNull()?.takeIf { it > 0f } ?: 1f
        set(v) { sp.edit().putString("measure_scale", v.toString()).apply() }
    val tapTurn get() = sp.getBoolean("tap_turn", false)
    val readerNotices get() = sp.getBoolean("reader_notices", false)
    var ttsLang: String
        get() = sp.getString("tts_lang", "de") ?: "de"
        set(v) = sp.edit().putString("tts_lang", v).apply()
    var ttsRate: Float
        get() = sp.getFloat("tts_rate", 1f)
        set(v) = sp.edit().putFloat("tts_rate", v).apply()
    /** Standard-Ansicht neuer Dokumente: "reflow" (Lesemodus) oder "page" (Seitenansicht). */
    val defaultView get() = sp.getString("default_view", "reflow") ?: "reflow"
    val penAuto get() = sp.getBoolean("pen_auto", true)
    val fingerLongPress get() = sp.getBoolean("finger_longpress", true)
    /** S-Pen-Taste gedrückt halten (beim Zug über den Text): erase | scroll | copy | select | underline | strike | search | translate | none */
    val penButton get() = sp.getString("pen_button", "erase") ?: "erase"
    /** V23: S-Pen-Taste kurz drücken (Stift über dem Bildschirm): dieselben Aktionen, auf die aktuelle Auswahl bezogen. */
    val penButtonClick get() = sp.getString("pen_button_click", "none") ?: "none"
    /** V23: Bei ausgewählter Markierung den Anmerkungstext statt des markierten Textes kopieren. */
    val copyNoteText get() = sp.getBoolean("copy_note_text", true)
    /** V23: runder Scroll-Griff auch im Lesemodus (Status quo bis V22); Standard aus. */
    val readScrollThumb get() = sp.getBoolean("read_scroll_thumb", false)
    /** V23: Übersetzen – Zielsprache und Anbieter (google | deepl; DeepL braucht einen kostenlosen API-Schlüssel). */
    var translateTarget: String
        get() = sp.getString("translate_target", "de") ?: "de"
        set(v) = sp.edit().putString("translate_target", v).apply()
    val translateProvider get() = sp.getString("translate_provider", "google") ?: "google"
    val deeplKey get() = sp.getString("deepl_key", "")?.trim().orEmpty()
    /** V32: aufgeklappte Gliederungspunkte bleiben aufgeklappt (Standard). */
    val outlineKeepExpanded get() = sp.getBoolean("outline_keep_expanded", true)
    /** V34 (Punkt 1): Reiter „Anhänge“ auch bei PDFs ohne Anhänge zeigen (Standard: nur mit Anhängen). */
    val attachmentsTabAlways get() = sp.getBoolean("attachments_tab_always", false)
    /** V43 (D): Hinweis „Diese PDF enthält … Anhang/Anhänge. Anzeigen“ beim Öffnen – standardmäßig aus. */
    val attachmentsHint get() = sp.getBoolean("attachments_hint", false)
    /** V33 (Punkt 4): Lesemodus erst beim ersten Wechsel in den Lesemodus vorbereiten ("first") oder schon beim Öffnen ("open"). */
    val reflowWhen get() = sp.getString("reflow_when", "first") ?: "first"
    /** V33 (Punkt 4): eigener Ordner (Baum-URI) für die Lesemodus-Daten; null = App-Speicher. */
    var reflowFolder: String?
        get() = sp.getString("reflow_folder", null)
        set(v) { sp.edit().putString("reflow_folder", v).apply() }
    /** V31: kostenloser Mistral-Schlüssel (erster Ersatz vor Google). V46: auch für den KI-Assistenten. */
    var mistralKey: String
        get() = sp.getString("mistral_key", "")?.trim().orEmpty()
        set(v) = sp.edit().putString("mistral_key", v.trim()).apply()

    // V46: KI-Assistent (Mistral)
    /** V47: Standard „auto“ – bestes Mistral-Modell, das der Plan erlaubt. */
    val kiModel get() = sp.getString("ki_model", KiClient.AUTO) ?: KiClient.AUTO
    /** V47: Anbieter des KI-Assistenten: auto (Mistral, bei Ablehnung Gemini), mistral, gemini. */
    val kiProvider get() = sp.getString("ki_provider", KiClient.AUTO) ?: KiClient.AUTO
    /** V47: kostenloser Gemini-Schlüssel (Google AI Studio). */
    var geminiKey: String
        get() = sp.getString("gemini_key", "")?.trim().orEmpty()
        set(v) = sp.edit().putString("gemini_key", v.trim()).apply()
    val kiGeminiModel get() = sp.getString("ki_gemini_model", KiClient.AUTO) ?: KiClient.AUTO
    /** V47: Einstellungen für eine KI-Anfrage. */
    fun kiConfig() = KiClient.Config(mistralKey, kiModel, geminiKey, kiGeminiModel, kiProvider)
    /** V47: Schlüssel für den eingestellten Anbieter vorhanden? */
    val kiHasKey get() = when (kiProvider) {
        KiClient.MISTRAL -> mistralKey.isNotBlank(); KiClient.GEMINI -> geminiKey.isNotBlank()
        else -> mistralKey.isNotBlank() || geminiKey.isNotBlank()
    }
    /** Sprache der Antworten und Zusammenfassungen: de, fr, en, lb oder "doc" (Sprache des Dokuments). */
    val kiLang get() = sp.getString("ki_lang", "de") ?: "de"
    /** Länge der Zusammenfassungen: short (3 Sätze), bullets (Stichpunkte), long (ausführlich). */
    var kiSummaryLen: String
        get() = sp.getString("ki_summary_len", "bullets") ?: "bullets"
        set(v) = sp.edit().putString("ki_summary_len", v).apply()
    /** Zusätzliche eigene Anweisung für Zusammenfassungen (leer = keine). */
    val kiSummaryExtra get() = sp.getString("ki_summary_extra", "")?.trim().orEmpty()
    val kiOutlineAi get() = sp.getBoolean("ki_outline_ai", true)
    val kiOutlineDepth get() = (sp.getString("ki_outline_depth", "2") ?: "2").toIntOrNull()?.coerceIn(1, 4) ?: 2
    /** Vor jeder Anfrage bestätigen (Standard aus; einmaliger Hinweis beim ersten Mal immer). */
    val kiConfirmEach get() = sp.getBoolean("ki_confirm_each", false)
    var kiNoticeShown: Boolean
        get() = sp.getBoolean("ki_notice_shown", false)
        set(v) = sp.edit().putBoolean("ki_notice_shown", v).apply()
    /** Farbe der KI-Notizen (Haftnotiz). */
    val kiNoteColor get() = sp.getInt("ki_note_color", 0xFFB388FF.toInt())
    /** V23: Auswahlmenüs (Seitenansicht / Lesemodus), kommagetrennte Aktions-IDs; leer = Standard. */
    var selMenuPage: String
        get() = sp.getString("selmenu_page", "") ?: ""
        set(v) = sp.edit().putString("selmenu_page", v).apply()
    var selMenuRead: String
        get() = sp.getString("selmenu_read", "") ?: ""
        set(v) = sp.edit().putString("selmenu_read", v).apply()
    /** V45 (13b): erweiterte Menüs („⋮“ im Auswahlmenü) je Ansicht; leer = Standard, „-“ = keine Befehle. */
    /** V45 (Punkt 4): Gliederung beim Zusammenführen. */
    val mergeOutline get() = open.pdfreader.ultimate.core.PageOps.MergeOutline.of(sp.getString("merge_outline", "keep"))
    var selMorePage: String
        get() = sp.getString("selmore_page", "") ?: ""
        set(v) = sp.edit().putString("selmore_page", v).apply()
    var selMoreRead: String
        get() = sp.getString("selmore_read", "") ?: ""
        set(v) = sp.edit().putString("selmore_read", v).apply()
    val snapWords get() = sp.getBoolean("snap_words", true)
    val includePunct get() = sp.getBoolean("include_punct", true)
    val mergeOverlap get() = sp.getBoolean("merge_overlap", true)
    val palmRejection get() = sp.getBoolean("palm_rejection", true)

    // Markierung
    var toolType: MarkType
        get() = MarkType.entries.firstOrNull { it.name == sp.getString("tool_type", null) } ?: MarkType.HIGHLIGHT
        set(v) = sp.edit().putString("tool_type", v.name).apply()
    var toolColor: Int
        get() = sp.getInt("tool_color", Color.rgb(255, 255, 0))
        set(v) = sp.edit().putInt("tool_color", v).apply()
    val opacity get() = (sp.getInt("opacity", 80) / 100f).coerceIn(0.1f, 1f)

    /** V4: gespeicherte Deckkraft je Farbe (RGB ohne Alpha → 0..1). */
    var colorOpacities: Map<Int, Float>
        get() = try {
            val o = org.json.JSONObject(sp.getString("color_opacity", "{}") ?: "{}")
            o.keys().asSequence().associate { it.toInt() to o.getDouble(it).toFloat() }
        } catch (_: Exception) { emptyMap() }
        set(v) = sp.edit().putString("color_opacity", org.json.JSONObject().apply { v.forEach { (k, f) -> put((k and 0xFFFFFF).toString(), f.toDouble()) } }.toString()).apply()

    fun opacityFor(color: Int): Float? = colorOpacities[color and 0xFFFFFF]
    fun setOpacityFor(color: Int, op: Float?) {
        val m = colorOpacities.toMutableMap()
        if (op == null) m.remove(color and 0xFFFFFF) else m[color and 0xFFFFFF] = op.coerceIn(0.05f, 1f)
        colorOpacities = m
    }

    /** V4: Stift benutzt das zuletzt gewählte Werkzeug („last“) oder ein festes („fixed“). */
    val penToolLast get() = (sp.getString("pen_tool_mode", "last") ?: "last") == "last"
    /** V4: Werkzeugleiste ein- oder zweizeilig, gewählte Leiste. */
    var toolbarRows: Int
        get() = if (sp.getBoolean("single_row_toolbar", sp.getInt("toolbar_rows", 1) == 1)) 1 else 2
        set(v) = sp.edit().putInt("toolbar_rows", v).putBoolean("single_row_toolbar", v == 1).apply()
    /** V36: Reihenfolge der Werkzeugleiste umkehren (Hand ganz rechts, Verschiebe-Griff ganz links). */
    var toolbarReversed: Boolean
        get() = sp.getBoolean("toolbar_reversed", false)
        set(v) = sp.edit().putBoolean("toolbar_reversed", v).apply()
    /** V36: „Text einfügen“ schreibt direkt auf der Seite statt in der Eingabekarte (in der Karte umschaltbar). */
    var textInline: Boolean
        get() = sp.getBoolean("text_inline", false)
        set(v) = sp.edit().putBoolean("text_inline", v).apply()
    var toolbarName: String
        get() = (sp.getString("toolbar_name", "Annotieren") ?: "Annotieren").let { open.pdfreader.ultimate.ui.Toolbars.canonical(it) }
        set(v) = sp.edit().putString("toolbar_name", v).apply()
    val copyToNote get() = sp.getBoolean("copy_to_note", true)
    /** V27: Notiz beim Markieren – "text" = markierter Text (bisher), "vocab" = Grundform als Vokabel. */
    val noteMode get() = sp.getString("note_mode", "text") ?: "text"
    val vocabMode get() = noteMode == "vocab"
    /** V27: unbekannte Wörter im französischen Wiktionary nachschlagen. */
    val vocabOnline get() = sp.getBoolean("vocab_online", true)
    /**
     * V31: aktuelles Textmarker-Werkzeug (Markierungstyp jeweils Textmarker): "highlight" = Textmarker,
     * "vocab" = Vokabel-Textmarker (V), "original" = Original-Textmarker (O). Bis V30: Schalter „tool_vocab“.
     */
    var textToolKind: String
        get() = sp.getString("text_tool_kind", null) ?: if (sp.getBoolean("tool_vocab", false)) "vocab" else "highlight"
        set(v) = sp.edit().putString("text_tool_kind", v).remove("tool_vocab").apply()
    /** V31: Anmerkung des aktuellen Textwerkzeugs: "vocab" (V), "copy" (O) oder null (= „Anmerkung beim Markieren“). */
    val textToolMode: String? get() = when (textToolKind) { "vocab" -> "vocab"; "original", "expression" -> "copy"; else -> null }
    /** V31: feste Farben – Vokabel-Textmarker (Standard Gelb) und Original-Textmarker (Standard Orange). */
    val vocabToolVocabColor get() = colorPref(sp, "vocab_tool_vocab_color", PALETTE[0])
    val vocabToolCopyColor get() = colorPref(sp, "vocab_tool_copy_color", PALETTE[4])
    /** V45: Ausdruck-Textmarker (A), Standard Hellblau. */
    val vocabToolExprColor get() = colorPref(sp, "vocab_tool_expr_color", PALETTE[2])
    /** V31: feste Farbe des aktuellen Textwerkzeugs (null beim normalen Textmarker). */
    val fixedToolColor: Int? get() = when (textToolKind) { "vocab" -> vocabToolVocabColor; "original" -> vocabToolCopyColor; "expression" -> vocabToolExprColor; else -> null }
    val writePdf get() = sp.getBoolean("write_pdf", true)
    val author get() = sp.getString("author", "")?.trim() ?: ""
    val backups get() = sp.getBoolean("backups", true)

    // Lesemodus
    var textSizeSp: Float
        get() = sp.getInt("text_size", 20).toFloat().coerceIn(10f, 48f)
        set(v) = sp.edit().putInt("text_size", v.toInt().coerceIn(10, 48)).apply()
    val lineSpacing get() = sp.getInt("line_spacing", 135) / 100f
    val fontFamily get() = sp.getString("font_family", "sans") ?: "sans"
    val theme get() = sp.getString("theme", "system") ?: "system"
    val marginDp get() = sp.getInt("margin", 16)
    val keepScreenOn get() = sp.getBoolean("keep_screen_on", false)
    // V14: Einstellungen wie Xodo
    val fullscreenStart get() = sp.getBoolean("fullscreen_start", false)
    val rememberLastPage get() = sp.getBoolean("remember_last_page", true)
    val autoSelectAnnot get() = sp.getBoolean("auto_select_annot", true)
    val inkSmoothing get() = sp.getBoolean("ink_smoothing", true)
    val justify get() = sp.getBoolean("justify", false)
    /** V42: Bilder der PDF im Lesemodus zeigen. */
    val readerImages get() = sp.getBoolean("reader_images", true)
    /** V42: Bildgröße im Lesemodus: original, fit (angepasst), thumb (Miniatur), percent. */
    val readerImageSize get() = sp.getString("reader_image_size", "original") ?: "original"
    /** V42: Bildgröße in Prozent der Originalgröße (Modus „Prozent“). */
    val readerImagePercent get() = sp.getInt("reader_image_percent", 100)

    // Export
    val exportTarget get() = sp.getString("export_target", "ask") ?: "ask" // ask | folder | beside
    var exportFolder: String?
        get() = sp.getString("export_folder", null)
        set(v) = sp.edit().putString("export_folder", v).apply()
    // V20 (4b): Standardspeicherort für alle übrigen neuen Dateien
    val saveTarget get() = sp.getString("save_target", "ask") ?: "ask" // ask | folder | beside
    var saveFolder: String?
        get() = sp.getString("save_folder", null)
        set(v) = sp.edit().putString("save_folder", v).apply()
    // V22: Gestaltung des Anmerkungsexports („Summary of Annotations“, „#1 Highlight“, Seitenzahlen)
    var summaryTitle: Boolean
        get() = sp.getBoolean("summary_title", true)
        set(v) = sp.edit().putBoolean("summary_title", v).apply()
    var summaryItemHeader: Boolean
        get() = sp.getBoolean("summary_item_header", true)
        set(v) = sp.edit().putBoolean("summary_item_header", v).apply()
    var summaryByPage: Boolean
        get() = sp.getBoolean("summary_by_page", true)
        set(v) = sp.edit().putBoolean("summary_by_page", v).apply()
    val exportSuffix get() = sp.getString("export_suffix", tr("_Markierungen"))?.ifBlank { tr("_Markierungen") } ?: tr("_Markierungen")
    var exByArticle: Boolean
        get() = sp.getBoolean("ex_by_article", true)
        set(v) = sp.edit().putBoolean("ex_by_article", v).apply()
    var exNewPage: Boolean
        get() = sp.getBoolean("ex_new_page", true)
        set(v) = sp.edit().putBoolean("ex_new_page", v).apply()
    var exColorBars: Boolean
        get() = sp.getBoolean("ex_color_bars", true)
        set(v) = sp.edit().putBoolean("ex_color_bars", v).apply()
    var exNotes: Boolean
        get() = sp.getBoolean("ex_notes", true)
        set(v) = sp.edit().putBoolean("ex_notes", v).apply()
    var exPages: Boolean
        get() = sp.getBoolean("ex_pages", false)
        set(v) = sp.edit().putBoolean("ex_pages", v).apply()

    companion object {
        /** V31: als Text gespeicherte Farbe (ListPreference) lesen. */
        fun colorPref(sp: android.content.SharedPreferences, key: String, def: Int): Int = sp.getString(key, null)?.toIntOrNull() ?: def

        val PALETTE = intArrayOf(
            Color.rgb(255, 255, 0),   // Gelb (wie Xodo)
            Color.rgb(124, 232, 92),  // Grün
            Color.rgb(102, 198, 255), // Blau
            Color.rgb(255, 138, 216), // Rosa
            Color.rgb(255, 176, 64),  // Orange
            Color.rgb(255, 92, 92),   // Rot
            Color.rgb(190, 140, 255), // Lila
        )
        val PALETTE_NAMES = arrayOf(tr("Gelb"), tr("Grün"), tr("Hellblau"), tr("Rosa"), tr("Orange"), tr("Rot"), tr("Lila"))

        fun colorName(c: Int): String {
            val i = PALETTE.indexOfFirst { (it and 0xFFFFFF) == (c and 0xFFFFFF) }
            if (i >= 0) return PALETTE_NAMES[i]
            return when (c and 0xFFFFFF) {
                0x000000 -> tr("Schwarz"); 0xFFFFFF -> tr("Weiß"); 0x1565C0 -> tr("Dunkelblau"); 0xE53935 -> tr("Rot (Stift)")
                0x2E7D32 -> tr("Dunkelgrün"); 0x616161 -> tr("Grau"); 0xFFEB3B -> tr("Gelb (Marker)")
                else -> String.format("#%06X", c and 0xFFFFFF)
            }
        }
    }
}
