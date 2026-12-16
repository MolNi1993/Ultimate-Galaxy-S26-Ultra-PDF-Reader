package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import open.pdfreader.ultimate.i18n.trc
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import androidx.preference.PreferenceManager
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.ShapeKind
import org.json.JSONArray
import org.json.JSONObject

/** Werkzeuge der Anmerkungsleiste. */
enum class Tool(val label: String, val markType: MarkType? = null, val shape: ShapeKind? = null, val pageOnly: Boolean = true) {
    HIGHLIGHT(tr("Textmarker"), markType = MarkType.HIGHLIGHT, pageOnly = false),
    /** V29/V31: Textmarker, dessen Anmerkung die Vokabel (Grundform) ist – Symbol „V“, feste Farbe (Standard Gelb). */
    VOCAB(tr("Vokabel-Textmarker"), markType = MarkType.HIGHLIGHT, pageOnly = false),
    /** V31: Textmarker, dessen Anmerkung der markierte Text 1 zu 1 ist – Symbol „O“, feste Farbe (Standard Orange). */
    ORIGINAL(tr("Original-Textmarker"), markType = MarkType.HIGHLIGHT, pageOnly = false),
    /** V45: wie der Original-Textmarker (Anmerkung = markierter Text 1 zu 1) – Symbol „A“ (Ausdruck), feste Farbe (Standard Hellblau). */
    EXPRESSION(tr("Ausdruck-Textmarker"), markType = MarkType.HIGHLIGHT, pageOnly = false),
    UNDERLINE(tr("Unterstreichen"), markType = MarkType.UNDERLINE, pageOnly = false),
    STRIKEOUT(tr("Durchstreichen"), markType = MarkType.STRIKEOUT, pageOnly = false),
    SQUIGGLY(tr("Wellenlinie"), markType = MarkType.SQUIGGLY, pageOnly = false),
    SMART(tr("Intelligenter Textmarker"), markType = MarkType.HIGHLIGHT),
    /** V16 (Xodo „Intelligenter Stift“): über Text → Textmarkierung, sonst Freihand. */
    SMART_PEN(tr("Intelligenter Stift"), shape = ShapeKind.INK),
    PEN(trc("Werkzeug", "Stift"), shape = ShapeKind.INK),
    MARKER(tr("Freihand-Textmarker"), shape = ShapeKind.INK),
    ERASER(tr("Radierer"), pageOnly = false),
    RECT(tr("Rechteck"), shape = ShapeKind.RECT),
    /** V34 (Punkt 3): Rechteck mit verdeckter Lösung – antippen zeigt sie ohne Tastatur und ohne Fenster. */
    SPOILER(tr("Spoiler"), shape = ShapeKind.RECT),
    ELLIPSE(tr("Ellipse"), shape = ShapeKind.ELLIPSE),
    LINE(tr("Linie"), shape = ShapeKind.LINE),
    ARROW(tr("Pfeil"), shape = ShapeKind.ARROW),
    POLYGON("Polygon", shape = ShapeKind.POLYGON),
    POLYLINE(tr("Polylinie"), shape = ShapeKind.POLYLINE),
    CLOUD(tr("Wolke"), shape = ShapeKind.CLOUD),
    TEXTBOX(tr("Textfeld"), shape = ShapeKind.FREETEXT),
    /** V16 (Xodo „Legende“): Textfeld mit Hinweislinie und Pfeil. */
    CALLOUT(tr("Legende"), shape = ShapeKind.FREETEXT),
    NOTE(tr("Haftnotiz"), shape = ShapeKind.NOTE),
    CARET(tr("Einfügen"), shape = ShapeKind.CARET),
    TEXT(tr("Text einfügen"), shape = ShapeKind.FREETEXT),
    /** V36 (Xodo): Text direkt auf der Seite schreiben – ohne Eingabekarte, startet immer in diesem Modus. */
    TEXT_INLINE(tr("Text direkt einfügen"), shape = ShapeKind.FREETEXT),
    /** V49 (Punkt 14): wie „Text einfügen“ bzw. „Text direkt einfügen“, der Text kommt aus der Spracheingabe (offline). */
    TEXT_VOICE(tr("Text per Sprache einfügen"), shape = ShapeKind.FREETEXT),
    TEXT_INLINE_VOICE(tr("Text per Sprache direkt einfügen"), shape = ShapeKind.FREETEXT),
    /** V17 (Xodo „Ausfüllen und Unterschreiben“): einzeiliger Text mit einstellbarem Zeichenabstand (für Kammfelder). */
    COMB(tr("Text mit Zeichenabstand"), shape = ShapeKind.FREETEXT),
    /** V17: Datum per Kalender einsetzen (Format wählbar). */
    DATE(tr("Datum"), shape = ShapeKind.FREETEXT),
    /** V17: Ausfüllzeichen wie Xodo/Acrobat (Stempel FILL_CHECK, FILL_CROSS, FILL_DOT). */
    CHECK(tr("Häkchen"), shape = ShapeKind.STAMP),
    CROSS(tr("Kreuz"), shape = ShapeKind.STAMP),
    DOT(trc("Werkzeug", "Punkt"), shape = ShapeKind.STAMP),
    IMAGE(tr("Bild"), shape = ShapeKind.IMAGE),
    /** V49 (Punkt 18): Audio- bzw. Videodatei vom Gerät an der Stelle einbetten (wie „Bild“). */
    AUDIO_FILE(tr("Audio"), shape = ShapeKind.ATTACH),
    VIDEO_FILE(tr("Video"), shape = ShapeKind.ATTACH),
    STAMP(tr("Stempel"), shape = ShapeKind.STAMP),
    SIGNATURE(tr("Unterschrift"), shape = ShapeKind.SIGNATURE),
    SIGFIELD(tr("Unterschriftsfeld")),
    REDACT(tr("Schwärzen"), pageOnly = false),
    /** V38 (Video 5): Rechteck aufziehen – die Fläche wird zum Schwärzen vorgemerkt (auch Bilder, Scans). */
    REDACT_AREA(tr("Bereichsredaktion"), shape = ShapeKind.RECT),
    /** V38 (Video 5): aktuelle Seite oder Seitenbereich ganz zum Schwärzen vormerken (Dialog). */
    REDACT_PAGE(tr("Seitenredaktion"), pageOnly = false),
    /** V38 (Video 3): Text suchen, Treffer auswählen und zum Schwärzen vormerken. */
    REDACT_SEARCH(tr("Schwärzung durch Suche"), pageOnly = false),
    /** V38 (Video 6): Link auf eine Website oder Seite dieser PDF. */
    LINK("Link", shape = ShapeKind.LINK),
    /** V38 (Video 9): Audio aufnehmen und als Ton-Anmerkung einfügen. */
    SOUND(tr("Audio aufnehmen"), shape = ShapeKind.SOUND),
    /** V49 (Punkt 16): Video mit der Kamera aufnehmen und als Anhang an der Stelle einbetten. */
    VIDEO_REC(tr("Video aufnehmen"), shape = ShapeKind.ATTACH),
    /** V38 (Video 8): Datei als Anhang (Büroklammer) einfügen. */
    ATTACH(tr("Anhang"), shape = ShapeKind.ATTACH),
    /** V40 (Punkt 10): Schaltfläche, die beim Antippen ein verknüpftes Audio (Anhang der PDF oder Datei) abspielt. */
    AUDIO_BTN(tr("Audio-Button"), shape = ShapeKind.AUDIO_BTN),
    /** V39 (Punkt 3): Link in vorhandenen Text – Text markieren, Ziel wählen; der Text wird blau (Website) bzw. lila (Seite). */
    TEXT_LINK(tr("Text-Link")),
    /** V39 (Videos 5a/5b): Dokument scannen und die Seiten hinter der aktuellen Seite einfügen. */
    /** V49 (Punkt 16): bisher „Kamera“. */
    CAMERA(tr("Bild aufnehmen")),
    /** V39 (Punkt 7): Bildschirmbereich (Rechteck, frei, eingebettetes Bild) als JPEG speichern. V49 (Punkt 4): auch im Lesemodus. */
    SNAPSHOT(tr("Ausschnitt als JPEG"), pageOnly = false),
    /** V49 (Punkt 15): dasselbe als PNG bzw. als PDF. */
    SNAPSHOT_PNG(tr("Ausschnitt als PNG"), pageOnly = false),
    SNAPSHOT_PDF(tr("Ausschnitt als PDF"), pageOnly = false),
    /** V49 (Punkt 17): Bildschirm aufnehmen wie die Bildschirmaufnahme des Systems (MediaProjection). */
    SCREEN_REC(tr("Bildschirmaufnahme"), pageOnly = false),
    /** V39 (Video 6): Formularfelder in einer nicht ausfüllbaren PDF erkennen (Linien, Kästchen, Unterstriche). */
    FIELD_DETECT(tr("Formularfelder erkennen"), pageOnly = false),
    // V39 (Video 6): Leiste „Konvertieren“ – alles offline auf dem Gerät
    TO_WORD(tr("PDF zu Word"), pageOnly = false),
    TO_PPT(tr("PDF zu PowerPoint"), pageOnly = false),
    TO_EXCEL(tr("PDF zu Excel"), pageOnly = false),
    TO_JPG(tr("PDF zu JPG"), pageOnly = false),
    TO_PNG(tr("PDF zu PNG"), pageOnly = false),
    TO_PDFA(tr("PDF zu PDF/A"), pageOnly = false),
    TO_HTML(tr("PDF zu HTML"), pageOnly = false),
    // V14: „Formular vorbereiten“ (wie Xodo)
    FIELD_TEXT(tr("Formular-Textfeld")),
    FIELD_CHECK(tr("Kontrollkästchen")),
    FIELD_RADIO(tr("Optionsfeld")),
    FIELD_LIST(tr("Auswahlliste")),
    // V14: „Messen“ (wie Xodo)
    MEASURE_DIST(tr("Distanz"), shape = ShapeKind.LINE),
    MEASURE_PERIM(tr("Umfang"), shape = ShapeKind.POLYLINE),
    MEASURE_AREA(tr("Fläche"), shape = ShapeKind.POLYGON),
    // V49 (Punkt 3): Funktionsmarker – Text wie beim Auswählen überstreichen, beim Loslassen läuft die Funktion; keine Markierung
    F_TRANSLATE(tr("Funktionsmarker: Übersetzen"), pageOnly = false),
    F_SHARE(tr("Funktionsmarker: Teilen"), pageOnly = false),
    F_SUMMARY(tr("Funktionsmarker: Zusammenfassen (KI)"), pageOnly = false),
    F_ASK_KI(tr("Funktionsmarker: KI fragen"), pageOnly = false),
    F_CHATGPT(tr("Funktionsmarker: ChatGPT fragen"), pageOnly = false),
    F_CLAUDE(tr("Funktionsmarker: Claude fragen"), pageOnly = false),
    F_GEMINI(tr("Funktionsmarker: Gemini fragen"), pageOnly = false),
    F_SPEAK(tr("Funktionsmarker: Vorlesen"), pageOnly = false),
    F_COPY(tr("Funktionsmarker: Text in Zwischenablage kopieren"), pageOnly = false),
    F_WEB(tr("Funktionsmarker: Websuche"), pageOnly = false),
    F_VOCAB(tr("Funktionsmarker: Zu Vokabel umwandeln"), pageOnly = false),
    F_FLATTEN(tr("Funktionsmarker: Abflachen"), pageOnly = false),
    MULTI(tr("Mehrfachauswahl")),
    /** V17 (Xodo „Lasso“): Anmerkungen mit freier Umrandung auswählen. */
    LASSO(tr("Lasso-Auswahl")),
    SELECT(tr("Auswählen"), pageOnly = false);

    val isText get() = markType != null
    val followsText get() = isText || this == REDACT || this == TEXT_LINK || isFunc
    /** V49 (Punkt 3): Funktionsmarker (Text überstreichen → Funktion, keine Markierung). */
    val isFunc get() = name.startsWith("F_")
    /** V49 (Punkte 4, 15): Ausschnitt als JPEG, PNG oder PDF. */
    val isSnapshot get() = this == SNAPSHOT || this == SNAPSHOT_PNG || this == SNAPSHOT_PDF
    /** V49 (Punkt 14): Text per Spracheingabe. */
    val isVoice get() = this == TEXT_VOICE || this == TEXT_INLINE_VOICE
    /** V49: Werkzeuge, die wie „Text einfügen“ ein Textfeld ohne Rahmen anlegen. */
    val isPlainText get() = this == TEXT || this == TEXT_INLINE || isVoice
    /** V49 (Punkte 16, 18): Video aufnehmen, Audio- und Videodatei einfügen (Stelle antippen). */
    val isMediaInsert get() = this == VIDEO_REC || this == AUDIO_FILE || this == VIDEO_FILE
    /** V14: Werkzeuge, die Punkt für Punkt gesetzt werden. */
    val isPoly get() = this == POLYGON || this == POLYLINE || this == CLOUD || this == MEASURE_PERIM || this == MEASURE_AREA
    /** V17: Ausfüllzeichen (antippen setzt ✓, ✗ oder ●). */
    val fillMark: String? get() = when (this) { CHECK -> "check"; CROSS -> "cross"; DOT -> "dot"; else -> null }
    /** V17: Auswahlwerkzeuge (Rechteck oder Lasso). */
    val isSelect get() = this == MULTI || this == LASSO
    /** V14: Formularfeld-Werkzeuge (Rahmen aufziehen oder antippen). */
    val isFormField get() = this == FIELD_TEXT || this == FIELD_CHECK || this == FIELD_RADIO || this == FIELD_LIST || this == SIGFIELD
    /**
     * V40 (Punkte 3, 6): Werkzeuge, die etwas platzieren oder einen Bereich wählen, arbeiten auch mit dem Finger (wie in
     * Xodo) – Zeichnen, Textmarkieren und Formen bleiben dem S-Pen vorbehalten (Finger blättert), außer
     * „Mit dem Finger zeichnen“ ist eingeschaltet.
     */
    val fingerOk get() = isFormField || this == LINK || this == ATTACH || this == SOUND || isSnapshot || this == REDACT_AREA || isMediaInsert || isVoice ||
        this == IMAGE || this == STAMP || this == NOTE || this == TEXTBOX || this == TEXT || this == TEXT_INLINE || this == COMB ||
        this == DATE || this == CHECK || this == CROSS || this == DOT || this == AUDIO_BTN || this == SIGNATURE || this == SIGFIELD
    /** V14: Messwerkzeug → Art der Messung. */
    val measure: String? get() = when (this) { MEASURE_DIST -> "dist"; MEASURE_PERIM -> "perim"; MEASURE_AREA -> "area"; else -> null }
    /** V38: Werkzeuge, die beim Antippen sofort einen Dialog öffnen (Seitenredaktion, Schwärzung durch Suche) statt aktiv zu bleiben. */
    val isAction get() = this == REDACT_PAGE || this == REDACT_SEARCH || this == CAMERA || this == FIELD_DETECT || isConvert || this == SCREEN_REC
    /** V39: Umwandeln (Leiste „Konvertieren“). */
    val isConvert get() = this == TO_WORD || this == TO_PPT || this == TO_EXCEL || this == TO_JPG || this == TO_PNG || this == TO_PDFA || this == TO_HTML
    /** V38: zum Schwärzen gehörende Werkzeuge (Leiste „Redigieren“ mit ANWENDEN). */
    val isRedaction get() = this == REDACT || this == REDACT_AREA || this == REDACT_PAGE || this == REDACT_SEARCH
}

/** Stil eines Werkzeugs (Farbe, Deckkraft, Linienstärke, Füllung, Schrift). */
data class ToolStyle(
    val color: Int, val opacity: Float, val width: Float, val fill: Int? = null,
    val font: String = "Sans", val fontSize: Float = 12f, val textColor: Int = Color.BLACK, val name: String = "",
    /** V16 (Xodo „Druck“): Strichbreite folgt dem Stiftdruck. */
    val pressure: Boolean = false,
    /** V16 (Xodo „Symbolauswahl“): Symbol der Notiz (PDF /Name). */
    val icon: String = "Comment",
    /** V16: Textausrichtung horizontal 0 links, 1 Mitte, 2 rechts; vertikal 0 oben, 1 Mitte, 2 unten. */
    val hAlign: Int = 0, val vAlign: Int = 0,
    /** V16 Radierer: Pixel (Teile von Freihandstrichen) statt ganzer Striche; nur Freihand löschen. */
    val eraserPixel: Boolean = false, val inkOnly: Boolean = true,
    /** V16 intelligenter Stift: Art der Textmarkierung über Text (HIGHLIGHT, UNDERLINE, STRIKEOUT, SQUIGGLY). */
    val markType: String = "HIGHLIGHT", val markColor: Int = 0xFFFFFF00.toInt(), val markOpacity: Float = 0.8f,
    /** V17 Strichstil: 0 durchgezogen, 1 gestrichelt, 2 Wolke (Rechteck, Ellipse, Polygon). */
    val dash: Int = 0,
    /** V17 Linienanfang/-ende (PDF /LE: None, OpenArrow, ClosedArrow, ROpenArrow, RClosedArrow, Butt, Circle, Diamond, Square, Slash). */
    val lineStart: String = "None", val lineEnd: String = "None",
    /** V17 Zeichenabstand (pt) für „Text mit Zeichenabstand“. */
    val spacing: Float = 0f,
    /** V17 Datumsformat (SimpleDateFormat-Muster). */
    val dateFormat: String = "dd.MM.yyyy",
    /** V17 „Erweitertes Textformat“: Fett, Kursiv, Unterstrichen. */
    val rich: Boolean = false, val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false,
) {
    fun json(): JSONObject = JSONObject().put("color", color).put("opacity", opacity.toDouble()).put("width", width.toDouble())
        .put("fill", fill ?: JSONObject.NULL).put("font", font).put("fontSize", fontSize.toDouble()).put("textColor", textColor).put("name", name)
        .put("pressure", pressure).put("icon", icon).put("hAlign", hAlign).put("vAlign", vAlign)
        .put("eraserPixel", eraserPixel).put("inkOnly", inkOnly).put("markType", markType).put("markColor", markColor).put("markOpacity", markOpacity.toDouble())
        .put("dash", dash).put("lineStart", lineStart).put("lineEnd", lineEnd).put("spacing", spacing.toDouble()).put("dateFormat", dateFormat)
        .put("rich", rich).put("bold", bold).put("italic", italic).put("underline", underline)

    companion object {
        fun from(o: JSONObject) = ToolStyle(o.getInt("color"), o.optDouble("opacity", 1.0).toFloat(), o.optDouble("width", 1.5).toFloat(),
            if (o.isNull("fill")) null else o.optInt("fill"), o.optString("font", "Sans"), o.optDouble("fontSize", 12.0).toFloat(),
            o.optInt("textColor", Color.BLACK), o.optString("name"), o.optBoolean("pressure", false), o.optString("icon", "Comment"),
            o.optInt("hAlign", 0), o.optInt("vAlign", 0), o.optBoolean("eraserPixel", false), o.optBoolean("inkOnly", true),
            o.optString("markType", "HIGHLIGHT"), o.optInt("markColor", 0xFFFFFF00.toInt()), o.optDouble("markOpacity", 0.8).toFloat(),
            o.optInt("dash", 0), o.optString("lineStart", "None"), o.optString("lineEnd", "None"), o.optDouble("spacing", 0.0).toFloat(),
            o.optString("dateFormat", "dd.MM.yyyy"), o.optBoolean("rich"), o.optBoolean("bold"), o.optBoolean("italic"), o.optBoolean("underline"))

        fun default(t: Tool): ToolStyle = when (t) {
            Tool.HIGHLIGHT, Tool.SMART, Tool.VOCAB -> ToolStyle(Color.rgb(255, 255, 0), 0.8f, 0f)
            Tool.ORIGINAL -> ToolStyle(0xFFFFB040.toInt(), 0.8f, 0f)
            Tool.EXPRESSION -> ToolStyle(open.pdfreader.ultimate.io.Prefs.PALETTE[2], 0.8f, 0f)
            Tool.UNDERLINE -> ToolStyle(Color.rgb(30, 136, 229), 1f, 0f)
            Tool.STRIKEOUT -> ToolStyle(Color.rgb(229, 57, 53), 1f, 0f)
            Tool.SQUIGGLY -> ToolStyle(Color.rgb(67, 160, 71), 1f, 0f)
            Tool.PEN -> ToolStyle(Color.rgb(21, 101, 192), 1f, 1.5f)
            Tool.SMART_PEN -> ToolStyle(0xFFE44234.toInt(), 1f, 1.5f)
            Tool.CALLOUT -> ToolStyle(0xFFE44234.toInt(), 1f, 1f, fill = null, fontSize = 14f, textColor = 0xFFE44234.toInt())
            Tool.MARKER -> ToolStyle(Color.rgb(255, 235, 59), 0.5f, 12f)
            Tool.RECT, Tool.ELLIPSE, Tool.POLYGON -> ToolStyle(0xFFE44234.toInt(), 1f, 2f)
            // V34: grünes, deckendes Kästchen wie die Lösungskästchen in N1
            Tool.SPOILER -> ToolStyle(0xFF00CC63.toInt(), 0.8f, 1f, fill = 0xFF00CC63.toInt())
            Tool.CLOUD -> ToolStyle(0xFFE44234.toInt(), 1f, 2f, dash = 2)
            Tool.LINE, Tool.POLYLINE -> ToolStyle(0xFFE44234.toInt(), 1f, 2f)
            Tool.ARROW -> ToolStyle(0xFFE44234.toInt(), 1f, 2f, lineEnd = "OpenArrow")
            Tool.COMB -> ToolStyle(0xFFE44234.toInt(), 1f, 0f, fill = null, fontSize = 16f, textColor = 0xFFE44234.toInt(), spacing = 6f)
            Tool.DATE -> ToolStyle(0xFFE44234.toInt(), 1f, 0f, fill = null, fontSize = 16f, textColor = 0xFFE44234.toInt(), dateFormat = "dd.MM.yyyy")
            Tool.CHECK, Tool.CROSS, Tool.DOT -> ToolStyle(Color.BLACK, 1f, 1f)
            Tool.TEXTBOX -> ToolStyle(Color.rgb(21, 101, 192), 1f, 1f, fill = Color.rgb(255, 253, 231), fontSize = 12f, textColor = Color.rgb(13, 71, 161))
            Tool.NOTE -> ToolStyle(Color.rgb(255, 193, 7), 1f, 0f)
            Tool.CARET -> ToolStyle(Color.rgb(229, 57, 53), 1f, 0f)
            Tool.TEXT, Tool.TEXT_INLINE, Tool.TEXT_VOICE, Tool.TEXT_INLINE_VOICE -> ToolStyle(Color.BLACK, 1f, 0f, fill = null, fontSize = 12f, textColor = Color.BLACK)
            Tool.STAMP -> ToolStyle(Color.rgb(198, 40, 40), 1f, 2f)
            Tool.SIGNATURE -> ToolStyle(Color.rgb(13, 71, 161), 1f, 1.6f)
            Tool.REDACT -> ToolStyle(Color.BLACK, 1f, 0f, fill = Color.WHITE, textColor = Color.BLACK)
            // V38: Bereichsredaktion – roter Rahmen beim Aufziehen, geschwärzt wird schwarz
            Tool.REDACT_AREA -> ToolStyle(0xFFE44234.toInt(), 1f, 1.5f, fill = Color.BLACK, textColor = Color.WHITE)
            Tool.LINK -> ToolStyle(0xFF4E7DE9.toInt(), 1f, 1f)
            Tool.TEXT_LINK -> ToolStyle(LinkColors.WEB, 1f, 0f)
            Tool.ATTACH, Tool.AUDIO_FILE, Tool.VIDEO_FILE, Tool.VIDEO_REC -> ToolStyle(0xFF4E7DE9.toInt(), 1f, 1f)
            Tool.SOUND -> ToolStyle(0xFFE44234.toInt(), 1f, 1f)
            Tool.AUDIO_BTN -> ToolStyle(0xFF1E88E5.toInt(), 1f, 1f)
            // V38 (Video 2): Formular-Textfeld wie Xodo – Textfarbe, Textgröße, Schriftart
            Tool.FIELD_TEXT -> ToolStyle(Color.BLACK, 1f, 1f, fontSize = 12f, textColor = Color.BLACK)
            Tool.MEASURE_DIST, Tool.MEASURE_PERIM, Tool.MEASURE_AREA -> ToolStyle(Color.rgb(229, 57, 53), 1f, 1.5f)
            Tool.ERASER -> ToolStyle(Color.BLACK, 1f, 10f)
            else -> ToolStyle(Color.BLACK, 1f, 1f)
        }
    }
}

/** V4: benannte Werkzeugleiste (eingebaut oder eigene). */
data class Toolbar(val name: String, val tools: List<Tool>, val builtin: Boolean)

object Toolbars {
    // V14: Namen und Reihenfolge wie Xodo (Annotieren, Zeichnen, Ausfüllen und Unterschreiben, Formular vorbereiten,
    // Einfügen, Messen, Stifte, Redigieren, Favoriten); „Alle“ und eigene Leisten folgen.
    val BUILTIN = listOf(
        // V16: Reihenfolge wie Xodo „Annotieren“
        Toolbar("Annotieren", listOf(Tool.SMART_PEN, Tool.SMART, Tool.HIGHLIGHT, Tool.VOCAB, Tool.ORIGINAL, Tool.EXPRESSION, Tool.MARKER, Tool.UNDERLINE, Tool.PEN, Tool.TEXT, Tool.TEXT_INLINE,
            Tool.TEXT_VOICE, Tool.TEXT_INLINE_VOICE, Tool.STRIKEOUT, Tool.SQUIGGLY, Tool.NOTE, Tool.ERASER, Tool.CALLOUT, Tool.MULTI), true),
        // V49 (Punkt 3): Funktionsmarker
        Toolbar("Funktionsmarker", listOf(Tool.F_TRANSLATE, Tool.F_SHARE, Tool.F_SUMMARY, Tool.F_ASK_KI, Tool.F_CHATGPT, Tool.F_CLAUDE, Tool.F_GEMINI,
            Tool.F_SPEAK, Tool.F_COPY, Tool.F_WEB, Tool.F_VOCAB, Tool.F_FLATTEN), true),
        // V17: Reihenfolge wie Xodo „Zeichnen“ bzw. „Ausfüllen und Unterschreiben“
        Toolbar("Zeichnen", listOf(Tool.PEN, Tool.ERASER, Tool.RECT, Tool.ELLIPSE, Tool.POLYGON, Tool.CLOUD, Tool.LINE, Tool.ARROW, Tool.POLYLINE, Tool.MULTI, Tool.LASSO), true),
        Toolbar("Ausfüllen und Unterschreiben", listOf(Tool.SIGNATURE, Tool.TEXT, Tool.COMB, Tool.DATE, Tool.CHECK, Tool.CROSS, Tool.DOT, Tool.STAMP, Tool.MULTI), true),
        Toolbar("Formular vorbereiten", listOf(Tool.FIELD_TEXT, Tool.FIELD_CHECK, Tool.FIELD_RADIO, Tool.FIELD_LIST, Tool.SIGFIELD, Tool.FIELD_DETECT), true),
        Toolbar("Einfügen", listOf(Tool.IMAGE, Tool.STAMP, Tool.TEXT, Tool.TEXT_INLINE, Tool.TEXTBOX, Tool.CALLOUT, Tool.NOTE, Tool.SPOILER, Tool.CARET, Tool.SIGNATURE,
            Tool.LINK, Tool.TEXT_LINK, Tool.SOUND, Tool.ATTACH, Tool.AUDIO_BTN, Tool.CAMERA, Tool.AUDIO_FILE, Tool.VIDEO_FILE, Tool.VIDEO_REC), true),
        Toolbar("Messen", listOf(Tool.MEASURE_DIST, Tool.MEASURE_PERIM, Tool.MEASURE_AREA, Tool.ERASER), true),
        Toolbar("Stifte", listOf(Tool.SMART_PEN, Tool.PEN, Tool.MARKER, Tool.HIGHLIGHT, Tool.VOCAB, Tool.ORIGINAL, Tool.EXPRESSION, Tool.ERASER), true),
        // V38 (Videos 3 und 5): Textschwärzung, Bereichs-, Seitenredaktion, Schwärzung durch Suche; vorn „ANWENDEN“
        Toolbar("Redigieren", listOf(Tool.REDACT, Tool.REDACT_AREA, Tool.REDACT_PAGE, Tool.REDACT_SEARCH, Tool.ERASER), true),
        // V39 (Video 6): Konvertieren wie Xodo, dazu „Ausschnitt als JPEG“ (Punkt 7)
        // V49 (Punkte 15, 17): Ausschnitt als PNG/PDF, Bildschirmaufnahme
        Toolbar("Konvertieren", listOf(Tool.TO_WORD, Tool.TO_PPT, Tool.TO_EXCEL, Tool.TO_JPG, Tool.TO_PNG, Tool.TO_PDFA, Tool.TO_HTML, Tool.SNAPSHOT,
            Tool.SNAPSHOT_PNG, Tool.SNAPSHOT_PDF, Tool.SCREEN_REC), true),
        Toolbar("Alle", Tool.entries.filter { it != Tool.SELECT }, true),
    )
    const val FAVORITES = "Favoriten"
    /** V37: Reiter „Erklärung“ unter „Alle“ – alle Symbole, nur zur Information; keine Leiste zum Bearbeiten. */
    const val EXPLAIN = "Erklärung"
    fun explain() = Toolbar(EXPLAIN, Tool.entries.filter { it != Tool.SELECT && Modules.visible(it) }, true)

    /** V14: frühere Leistennamen → Xodo-Namen. */
    val RENAMED = mapOf("Markieren" to "Annotieren", "Schwärzen" to "Redigieren", "Ausfüllen & Unterschreiben" to "Ausfüllen und Unterschreiben")
    fun canonical(name: String) = RENAMED[name] ?: name

    private fun sp(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)

    fun favorites(ctx: Context): List<Tool> {
        var l = names(sp(ctx).getString("fav_tools", null) ?: "[\"HIGHLIGHT\",\"VOCAB\",\"ORIGINAL\",\"EXPRESSION\",\"UNDERLINE\",\"PEN\",\"ERASER\",\"TEXT\",\"SIGNATURE\"]")
        val stored = sp(ctx).contains("fav_tools")
        var changed = false
        // V29: Vokabel-Textmarker einmalig direkt hinter den Textmarker der Favoriten setzen
        if (!sp(ctx).getBoolean("fav_vocab_added", false)) {
            sp(ctx).edit().putBoolean("fav_vocab_added", true).apply()
            // nur wenn der Textmarker in den Favoriten ist (wer ihn entfernt hat, bekommt auch die Kopie nicht aufgedrängt)
            val i = l.indexOf(Tool.HIGHLIGHT)
            if (Tool.VOCAB !in l && i >= 0) { l = l.toMutableList().apply { add(i + 1, Tool.VOCAB) }; changed = true }
        }
        // V31: Original-Textmarker einmalig direkt hinter den Vokabel-Textmarker setzen (dieser wurde in V31 aufgeteilt)
        if (!sp(ctx).getBoolean("fav_original_added", false)) {
            sp(ctx).edit().putBoolean("fav_original_added", true).apply()
            val i = l.indexOf(Tool.VOCAB)
            if (Tool.ORIGINAL !in l && i >= 0) { l = l.toMutableList().apply { add(i + 1, Tool.ORIGINAL) }; changed = true }
        }
        // V45: Ausdruck-Textmarker einmalig direkt hinter den Original-Textmarker setzen
        if (!sp(ctx).getBoolean("fav_expression_added", false)) {
            sp(ctx).edit().putBoolean("fav_expression_added", true).apply()
            val i = l.indexOf(Tool.ORIGINAL)
            if (Tool.EXPRESSION !in l && i >= 0) { l = l.toMutableList().apply { add(i + 1, Tool.EXPRESSION) }; changed = true }
        }
        if (changed && stored) setFavorites(ctx, l)
        return l
    }
    fun setFavorites(ctx: Context, l: List<Tool>) = sp(ctx).edit().putString("fav_tools", JSONArray(l.map { it.name }).toString())
        .putBoolean("fav_vocab_added", true).putBoolean("fav_original_added", true).putBoolean("fav_expression_added", true).apply()

    private fun names(json: String): List<Tool> = try {
        val a = JSONArray(json); (0 until a.length()).mapNotNull { i -> try { Tool.valueOf(a.getString(i)) } catch (_: Exception) { null } }
    } catch (_: Exception) { emptyList() }

    /** Eigene Leisten + angepasste eingebaute Leisten. */
    fun custom(ctx: Context): List<Toolbar> = try {
        val a = JSONArray(sp(ctx).getString("toolbars", "[]"))
        List(a.length()) { i -> val o = a.getJSONObject(i); Toolbar(canonical(o.getString("name")), names(o.getJSONArray("tools").toString()), o.optBoolean("builtin")) }
    } catch (_: Exception) { emptyList() }

    fun saveCustom(ctx: Context, l: List<Toolbar>) = sp(ctx).edit().putString("toolbars", JSONArray().apply {
        l.forEach { t -> put(JSONObject().put("name", t.name).put("builtin", t.builtin).put("tools", JSONArray(t.tools.map { it.name }))) }
    }.toString()).apply()

    /** Alle Leisten in Anzeigereihenfolge (Favoriten zuerst). */
    fun all(ctx: Context): List<Toolbar> {
        val cust = custom(ctx)
        val out = ArrayList<Toolbar>()
        for (b in BUILTIN) {
            if (b.name == "Alle") out.add(Toolbar(FAVORITES, favorites(ctx), true))
            // V18: eingebaute Leisten behalten ihre Werkzeuge (Leistenbereich); gespeichert wird nur die Reihenfolge.
            // Neue Werkzeuge einer späteren Version erscheinen am Ende.
            val o = cust.firstOrNull { it.builtin && it.name == b.name }
            out.add(if (o == null) b else b.copy(tools = o.tools.filter { it in b.tools }.distinct() + b.tools.filter { it !in o.tools }))
        }
        out.addAll(cust.filter { !it.builtin })
        // V48: Werkzeuge ausgeschalteter Zusatzmodule erscheinen in keiner Leiste
        return if (Modules.learn) out else out.map { it.copy(tools = Modules.visible(it.tools)) }
    }

    fun byName(ctx: Context, name: String) = canonical(name).let { n -> if (n == EXPLAIN) explain() else all(ctx).firstOrNull { it.name == n } } ?: BUILTIN[0]

    fun update(ctx: Context, old: String?, t: Toolbar) {
        if (t.name == FAVORITES) { setFavorites(ctx, t.tools); return }
        val l = custom(ctx).filter { it.name != old && it.name != t.name }.toMutableList()
        l.add(t); saveCustom(ctx, l)
    }

    fun delete(ctx: Context, name: String) = saveCustom(ctx, custom(ctx).filter { it.name != name })
}

/** V16: Xodo-Voreinstellungen – je Werkzeug vier Stile in der unteren Leiste. */
object Slots {
    const val COUNT = 4
    val RED = 0xFFE44234.toInt(); val GREEN = 0xFF00CC63.toInt(); val BLUE = 0xFF4E7DE9.toInt(); val CYAN = 0xFF25D2D1.toInt()
    val YELLOW = 0xFFFFFF00.toInt(); val BLACK = Color.BLACK
    private val LINES = listOf(RED, GREEN, BLUE, BLACK)
    private val MARKERS = listOf(YELLOW, CYAN, GREEN, RED)

    // V31: Vokabel- und Original-Textmarker haben feste Farben – keine Farbvoreinstellungen
    fun has(t: Tool) = t in setOf(Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY, Tool.SMART, Tool.SMART_PEN, Tool.MARKER, Tool.PEN,
        Tool.RECT, Tool.SPOILER, Tool.ELLIPSE, Tool.LINE, Tool.ARROW, Tool.POLYGON, Tool.POLYLINE, Tool.CLOUD, Tool.TEXT, Tool.TEXT_INLINE, Tool.TEXT_VOICE, Tool.TEXT_INLINE_VOICE, Tool.TEXTBOX, Tool.CALLOUT,
        Tool.NOTE, Tool.CARET, Tool.ERASER, Tool.MEASURE_DIST, Tool.MEASURE_PERIM, Tool.MEASURE_AREA, Tool.COMB, Tool.DATE,
        Tool.REDACT_AREA, Tool.LINK, Tool.ATTACH, Tool.SOUND, Tool.AUDIO_BTN, Tool.FIELD_TEXT)
    /** V17: Formen wie Xodo (Rot, Grün, Blau, Ocker). */
    private val SHAPES = listOf(RED, GREEN, BLUE, 0xFFD99A00.toInt())

    fun defaults(t: Tool): List<ToolStyle> {
        val b = ToolStyle.default(t)
        return when (t) {
            Tool.HIGHLIGHT, Tool.SMART, Tool.MARKER -> MARKERS.map { b.copy(color = it) }
            Tool.TEXT, Tool.TEXT_INLINE, Tool.TEXT_VOICE, Tool.TEXT_INLINE_VOICE, Tool.TEXTBOX, Tool.CALLOUT, Tool.COMB, Tool.DATE -> LINES.map { b.copy(textColor = it, color = if (t.isPlainText || t == Tool.COMB || t == Tool.DATE) it else b.color) }
            Tool.RECT, Tool.ELLIPSE, Tool.POLYGON, Tool.CLOUD -> SHAPES.map { b.copy(color = it) }
            Tool.SPOILER -> listOf(0xFF00CC63.toInt(), 0xFF1E88E5.toInt(), 0xFFFFB040.toInt(), 0xFF9E9E9E.toInt()).map { b.copy(color = it, fill = it) }
            Tool.NOTE -> listOf(b.copy(color = 0xFFFECC44.toInt(), icon = "Comment"), b.copy(color = CYAN, icon = "Star"),
                b.copy(color = GREEN, icon = "Check"), b.copy(color = RED, icon = "Cross"))
            Tool.ERASER -> listOf(4f, 10f, 20f, 40f).map { b.copy(width = it) }
            Tool.SMART_PEN -> LINES.map { b.copy(color = it) }
            Tool.FIELD_TEXT -> LINES.map { b.copy(textColor = it, color = it) }
            Tool.REDACT_AREA -> listOf(Color.BLACK, Color.WHITE, 0xFF616161.toInt(), RED).map { b.copy(fill = it) }
            Tool.SOUND, Tool.ATTACH -> listOf(RED, GREEN, BLUE, 0xFF9E9E9E.toInt()).map { b.copy(color = it) }
            Tool.AUDIO_BTN -> listOf(0xFF1E88E5.toInt(), 0xFF43A047.toInt(), 0xFFE53935.toInt(), 0xFF424242.toInt()).map { b.copy(color = it) }
            else -> LINES.map { b.copy(color = it) }
        }
    }
}

/** Gespeicherte Stile je Werkzeug, eigene Vorlagen und Lieblingsfarben. */
class Styles(ctx: Context) {
    private val sp = PreferenceManager.getDefaultSharedPreferences(ctx)

    fun get(t: Tool): ToolStyle {
        val s = sp.getString("style_${t.name}", null)?.let { try { ToolStyle.from(JSONObject(it)) } catch (_: Exception) { null } } ?: ToolStyle.default(t)
        return fixedColor(t)?.let { s.copy(color = it) } ?: s
    }

    /** V31: Vokabel- (V) und Original-Textmarker (O) haben feste Farben aus den Einstellungen – nicht in der Leiste änderbar. */
    fun fixedColor(t: Tool): Int? = when (t) {
        Tool.VOCAB -> open.pdfreader.ultimate.io.Prefs.colorPref(sp, "vocab_tool_vocab_color", open.pdfreader.ultimate.io.Prefs.PALETTE[0])
        Tool.ORIGINAL -> open.pdfreader.ultimate.io.Prefs.colorPref(sp, "vocab_tool_copy_color", open.pdfreader.ultimate.io.Prefs.PALETTE[4])
        Tool.EXPRESSION -> open.pdfreader.ultimate.io.Prefs.colorPref(sp, "vocab_tool_expr_color", open.pdfreader.ultimate.io.Prefs.PALETTE[2])
        else -> null
    }

    fun set(t: Tool, s: ToolStyle) {
        sp.edit().putString("style_${t.name}", s.json().toString()).apply()
        // V16: die aktive Voreinstellung (Xodo) folgt jeder Stiländerung
        if (Slots.has(t)) { val l = slots(t).toMutableList(); val i = activeSlot(t); if (i in l.indices && l[i] != s) { l[i] = s.copy(name = ""); saveSlots(t, l) } }
    }

    // ---------------------------------------------------------------- V16: 4 Voreinstellungen je Werkzeug (Xodo)

    fun slots(t: Tool): List<ToolStyle> {
        sp.getString("slots_${t.name}", null)?.let { js ->
            try { val a = JSONArray(js); if (a.length() == Slots.COUNT) return List(a.length()) { ToolStyle.from(a.getJSONObject(it)) } } catch (_: Exception) {}
        }
        val cur = sp.getString("style_${t.name}", null)?.let { try { ToolStyle.from(JSONObject(it)) } catch (_: Exception) { null } }
        return Slots.defaults(t).let { d -> if (cur != null) listOf(cur.copy(name = "")) + d.drop(1) else d }
    }

    fun saveSlots(t: Tool, l: List<ToolStyle>) = sp.edit().putString("slots_${t.name}", JSONArray().apply { l.forEach { put(it.json()) } }.toString()).apply()
    fun activeSlot(t: Tool) = sp.getInt("slot_active_${t.name}", 0).coerceIn(0, Slots.COUNT - 1)
    fun selectSlot(t: Tool, i: Int) {
        val l = slots(t)
        if (sp.getString("slots_${t.name}", null) == null) saveSlots(t, l)
        sp.edit().putInt("slot_active_${t.name}", i).putString("style_${t.name}", l[i].json().toString()).apply()
    }

    /** Zuletzt verwendete Farben (Xodo „Neueste“). */
    var recentColors: List<Int>
        get() = try { JSONArray(sp.getString("recent_colors", "[]")).let { a -> List(a.length()) { a.getInt(it) } } } catch (_: Exception) { emptyList() }
        set(v) = sp.edit().putString("recent_colors", JSONArray(v.take(12)).toString()).apply()
    fun useColor(c: Int) { recentColors = (listOf(c) + recentColors).distinctBy { it and 0xFFFFFF } }

    fun presets(t: Tool): List<ToolStyle> = try {
        val a = JSONArray(sp.getString("presets_${t.name}", null) ?: defaultPresets(t).let { l -> JSONArray().apply { l.forEach { put(it.json()) } }.toString() })
        List(a.length()) { ToolStyle.from(a.getJSONObject(it)) }
    } catch (_: Exception) { emptyList() }

    fun savePresets(t: Tool, l: List<ToolStyle>) = sp.edit().putString("presets_${t.name}", JSONArray().apply { l.forEach { put(it.json()) } }.toString()).apply()

    private fun defaultPresets(t: Tool): List<ToolStyle> = when (t) {
        Tool.PEN -> listOf(
            ToolStyle(Color.BLACK, 1f, 0.8f, name = tr("Fineliner schwarz")),
            ToolStyle(Color.rgb(21, 101, 192), 1f, 1.5f, name = tr("Kugelschreiber blau")),
            ToolStyle(Color.rgb(229, 57, 53), 1f, 3f, name = tr("Filzstift rot")),
        )
        Tool.MARKER -> listOf(
            ToolStyle(Color.rgb(255, 235, 59), 0.5f, 12f, name = tr("Marker gelb")),
            ToolStyle(Color.rgb(124, 232, 92), 0.5f, 12f, name = tr("Marker grün")),
        )
        Tool.HIGHLIGHT -> listOf(
            ToolStyle(Color.rgb(255, 255, 0), 0.8f, 0f, name = tr("Gelb (wie Xodo)")),
            ToolStyle(Color.rgb(124, 232, 92), 0.8f, 0f, name = tr("Grün")),
            ToolStyle(Color.rgb(255, 92, 92), 0.6f, 0f, name = tr("Rot")),
        )
        else -> emptyList()
    }

    var favorites: List<Int>
        get() = try { JSONArray(sp.getString("fav_colors", "[]")).let { a -> List(a.length()) { a.getInt(it) } } } catch (_: Exception) { emptyList() }
        set(v) = sp.edit().putString("fav_colors", JSONArray(v.take(12)).toString()).apply()
}

/** Werkzeugsymbol, gezeichnet statt als Grafikdatei. */
class ToolGlyph(private val tool: Tool, private val accent: Int, private val tint: Int, private val ctx: Context, private val noteIcon: String? = null) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val size = (24 * ctx.resources.displayMetrics.density).toInt()

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size

    override fun draw(c: Canvas) {
        val b = bounds
        val s = b.width() / 24f
        c.save(); c.translate(b.left.toFloat(), b.top.toFloat()); c.scale(s, s)
        p.color = tint; p.strokeWidth = 2f; f.color = accent
        fun letterA(y: Float = 14f) {
            path.reset(); path.moveTo(6f, y + 2f); path.lineTo(12f, 3f); path.lineTo(18f, y + 2f); path.moveTo(8.2f, y - 3f); path.lineTo(15.8f, y - 3f)
            c.drawPath(path, p)
        }
        when (tool) {
            Tool.HIGHLIGHT, Tool.SMART -> {
                c.drawRoundRect(RectF(3f, 6f, 21f, 18f), 2f, 2f, f.apply { alpha = 170 }); f.alpha = 255; letterA(14f)
                if (tool == Tool.SMART) { f.color = tint; c.drawCircle(19.5f, 4.5f, 2.5f, f) }
            }
            Tool.VOCAB, Tool.ORIGINAL, Tool.EXPRESSION -> {
                c.drawRoundRect(RectF(3f, 6f, 21f, 18f), 2f, 2f, f.apply { alpha = 170 }); f.alpha = 255
                if (open.pdfreader.ultimate.BuildConfig.PUBLIC_EDITION && !open.pdfreader.ultimate.i18n.I18n.underTest) {
                    // V48 (öffentliche Ausführung): Anfangsbuchstabe des Werkzeugnamens in der gewählten Sprache
                    val name = tool.label.trim()
                    val ch = if (name.isEmpty()) "?" else name.substring(0, name.offsetByCodePoints(0, 1)).uppercase()
                    val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.color; textSize = 15.5f; typeface = android.graphics.Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
                    c.drawText(ch, 12f, 17.5f, tp)
                } else {
                    p.strokeWidth = 2.6f
                    when (tool) {
                        // V31: Textmarker mit „V“ (Vokabel)
                        Tool.VOCAB -> { path.reset(); path.moveTo(6.5f, 3.5f); path.lineTo(12f, 19.5f); path.lineTo(17.5f, 3.5f); c.drawPath(path, p) }
                        // V31: Textmarker mit „O“ (Original)
                        Tool.ORIGINAL -> c.drawOval(RectF(6.5f, 3.5f, 17.5f, 19.5f), p)
                        // V45: Textmarker mit „A“ (Ausdruck)
                        else -> {
                            path.reset(); path.moveTo(6f, 19.5f); path.lineTo(12f, 3.5f); path.lineTo(18f, 19.5f); path.moveTo(8.3f, 13.8f); path.lineTo(15.7f, 13.8f)
                            c.drawPath(path, p)
                        }
                    }
                    p.strokeWidth = 2f
                }
            }
            Tool.UNDERLINE -> { letterA(13f); p.color = accent; p.strokeWidth = 2.5f; c.drawLine(4f, 20f, 20f, 20f, p) }
            Tool.STRIKEOUT -> { letterA(16f); p.color = accent; p.strokeWidth = 2.5f; c.drawLine(4f, 12f, 20f, 12f, p) }
            Tool.SQUIGGLY -> {
                letterA(13f); p.color = accent; p.strokeWidth = 2f
                path.reset(); path.moveTo(3f, 20f); var x = 3f; var up = true
                while (x < 21f) { x += 2.5f; path.lineTo(x, if (up) 18f else 21f); up = !up }
                c.drawPath(path, p)
            }
            Tool.PEN -> {
                path.reset(); path.moveTo(4f, 20f); path.lineTo(5f, 15f); path.lineTo(16f, 4f); path.lineTo(20f, 8f); path.lineTo(9f, 19f); path.close(); c.drawPath(path, p)
                p.color = accent; p.strokeWidth = 2.2f; path.reset(); path.moveTo(3f, 22.5f); path.cubicTo(8f, 20f, 12f, 24f, 21f, 21f); c.drawPath(path, p)
            }
            Tool.MARKER -> {
                path.reset(); path.moveTo(5f, 17f); path.lineTo(15f, 4f); path.lineTo(20f, 8f); path.lineTo(10f, 21f); path.close(); c.drawPath(path, p)
                f.alpha = 170; c.drawRect(2f, 20.5f, 22f, 23.5f, f); f.alpha = 255
            }
            Tool.ERASER -> {
                path.reset(); path.moveTo(3f, 15f); path.lineTo(12f, 5f); path.lineTo(20f, 12f); path.lineTo(12f, 20f); path.lineTo(7f, 20f); path.close(); c.drawPath(path, p)
                c.drawLine(7.5f, 10.5f, 15.5f, 17f, p); c.drawLine(12f, 20f, 21f, 20f, p)
            }
            Tool.RECT -> { p.color = accent; c.drawRect(4f, 6f, 20f, 18f, p) }
            // V34: gefülltes Kästchen mit „?“ (verdeckte Lösung)
            Tool.SPOILER -> {
                f.color = accent; f.alpha = 200; c.drawRect(4f, 6f, 20f, 18f, f); f.alpha = 255
                p.color = accent; c.drawRect(4f, 6f, 20f, 18f, p)
                val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 10f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
                c.drawText("?", 12f, 15.6f, tp)
            }
            Tool.ELLIPSE -> { p.color = accent; c.drawOval(RectF(3f, 6f, 21f, 18f), p) }
            Tool.LINE -> { p.color = accent; c.drawLine(4f, 20f, 20f, 4f, p) }
            Tool.ARROW -> { p.color = accent; c.drawLine(4f, 20f, 20f, 4f, p); c.drawLine(20f, 4f, 13f, 5f, p); c.drawLine(20f, 4f, 19f, 11f, p) }
            Tool.POLYGON -> { p.color = accent; path.reset(); path.moveTo(5f, 18f); path.lineTo(4f, 8f); path.lineTo(13f, 4f); path.lineTo(20f, 11f); path.lineTo(15f, 20f); path.close(); c.drawPath(path, p) }
            Tool.POLYLINE -> { p.color = accent; path.reset(); path.moveTo(3f, 18f); path.lineTo(8f, 7f); path.lineTo(14f, 16f); path.lineTo(21f, 5f); c.drawPath(path, p) }
            Tool.CLOUD -> {
                p.color = accent; p.strokeWidth = 1.8f
                path.reset(); path.addCircle(7f, 13f, 4f, Path.Direction.CW); path.addCircle(12f, 9f, 5f, Path.Direction.CW); path.addCircle(17.5f, 13f, 4f, Path.Direction.CW)
                path.addCircle(12f, 15.5f, 4f, Path.Direction.CW); c.drawPath(path, p)
            }
            Tool.SMART_PEN -> {
                path.reset(); path.moveTo(7f, 21f); path.lineTo(8f, 16f); path.lineTo(17f, 7f); path.lineTo(21f, 11f); path.lineTo(12f, 20f); path.close(); c.drawPath(path, p)
                p.color = accent; p.strokeWidth = 1.6f
                c.drawLine(5f, 2f, 5f, 8f, p); c.drawLine(2f, 5f, 8f, 5f, p); c.drawLine(10.5f, 3f, 10.5f, 6f, p); c.drawLine(9f, 4.5f, 12f, 4.5f, p)
            }
            Tool.CALLOUT -> {
                p.strokeWidth = 1.6f; c.drawRect(9f, 3f, 22f, 14f, p)
                p.color = accent; p.strokeWidth = 2f; c.drawLine(9f, 11f, 6f, 15f, p); c.drawLine(6f, 15f, 2.5f, 21.5f, p)
                c.drawLine(2.5f, 21.5f, 3f, 17.5f, p); c.drawLine(2.5f, 21.5f, 6f, 20f, p)
            }
            Tool.TEXTBOX -> {
                p.strokeWidth = 1.6f; c.drawRect(3f, 4f, 21f, 20f, p)
                p.strokeWidth = 2.2f; p.color = accent; c.drawLine(8f, 8f, 16f, 8f, p); c.drawLine(12f, 8f, 12f, 17f, p)
            }
            Tool.NOTE -> if (noteIcon != null) NoteIcons.draw(c, noteIcon, RectF(2f, 2f, 22f, 22f), accent) else {
                f.alpha = 255
                path.reset(); path.addRoundRect(RectF(3f, 3f, 21f, 16f), 2.5f, 2.5f, Path.Direction.CW); path.moveTo(7f, 16f); path.lineTo(6f, 21f); path.lineTo(12f, 16f); path.close()
                c.drawPath(path, f); p.color = Color.WHITE; p.strokeWidth = 1.5f; c.drawLine(7f, 7.5f, 17f, 7.5f, p); c.drawLine(7f, 11.5f, 15f, 11.5f, p)
            }
            Tool.CARET -> {
                p.color = tint; p.strokeWidth = 1.6f; c.drawLine(3f, 9f, 21f, 9f, p)
                f.color = accent; path.reset(); path.moveTo(7f, 21f); path.lineTo(12f, 11f); path.lineTo(17f, 21f); path.lineTo(12f, 18f); path.close(); c.drawPath(path, f)
            }
            Tool.TEXT -> {
                p.color = accent; p.strokeWidth = 2.6f; c.drawLine(5f, 5f, 19f, 5f, p); c.drawLine(12f, 5f, 12f, 20f, p)
                p.color = tint; p.strokeWidth = 1.4f; c.drawLine(9f, 20f, 15f, 20f, p)
            }
            Tool.TEXT_INLINE -> {
                // V36: „T“ mit Schreibmarke daneben (direkt auf der Seite schreiben)
                p.color = accent; p.strokeWidth = 2.4f; c.drawLine(2.5f, 5f, 14.5f, 5f, p); c.drawLine(8.5f, 5f, 8.5f, 20f, p)
                p.color = tint; p.strokeWidth = 1.5f; c.drawLine(19.5f, 7f, 19.5f, 20f, p)
                c.drawLine(17.5f, 7f, 21.5f, 7f, p); c.drawLine(17.5f, 20f, 21.5f, 20f, p)
            }
            Tool.IMAGE -> {
                p.color = tint; p.strokeWidth = 1.6f; c.drawRoundRect(RectF(3f, 5f, 21f, 19f), 2f, 2f, p)
                f.color = accent; path.reset(); path.moveTo(4f, 18f); path.lineTo(9f, 11f); path.lineTo(13f, 15f); path.lineTo(16f, 12f); path.lineTo(20f, 18f); path.close(); c.drawPath(path, f)
                c.drawCircle(16f, 8.5f, 1.8f, f)
            }
            Tool.STAMP -> {
                f.color = accent; c.drawRoundRect(RectF(4f, 17f, 20f, 21f), 1f, 1f, f)
                p.color = tint; p.strokeWidth = 1.6f; path.reset(); path.moveTo(6f, 17f); path.lineTo(6f, 13f); path.lineTo(10f, 13f); path.lineTo(10f, 8f)
                path.cubicTo(7f, 7f, 8f, 2f, 12f, 2f); path.cubicTo(16f, 2f, 17f, 7f, 14f, 8f); path.lineTo(14f, 13f); path.lineTo(18f, 13f); path.lineTo(18f, 17f); c.drawPath(path, p)
            }
            Tool.SIGNATURE -> {
                p.color = accent; p.strokeWidth = 1.8f; path.reset(); path.moveTo(3f, 15f); path.cubicTo(6f, 4f, 9f, 6f, 8f, 14f); path.cubicTo(7f, 20f, 12f, 8f, 13f, 13f)
                path.cubicTo(14f, 17f, 17f, 10f, 21f, 12f); c.drawPath(path, p)
                p.color = tint; p.strokeWidth = 1.4f; c.drawLine(3f, 20f, 21f, 20f, p)
            }
            Tool.SIGFIELD -> {
                p.color = tint; p.strokeWidth = 1.5f; c.drawRect(2f, 6f, 22f, 18f, p)
                p.color = accent; p.strokeWidth = 1.6f; path.reset(); path.moveTo(5f, 14f); path.cubicTo(7f, 8f, 9f, 9f, 9f, 13f); path.cubicTo(10f, 16f, 13f, 9f, 18f, 12f); c.drawPath(path, p)
            }
            Tool.FIELD_TEXT -> {
                p.color = tint; p.strokeWidth = 1.5f; c.drawRect(2f, 7f, 22f, 17f, p)
                p.color = accent; p.strokeWidth = 1.8f; c.drawLine(7f, 9.5f, 7f, 14.5f, p); c.drawLine(5.5f, 9.5f, 8.5f, 9.5f, p); c.drawLine(5.5f, 14.5f, 8.5f, 14.5f, p)
            }
            Tool.FIELD_CHECK -> {
                p.color = tint; p.strokeWidth = 1.5f; c.drawRoundRect(RectF(4f, 4f, 20f, 20f), 2f, 2f, p)
                p.color = accent; p.strokeWidth = 2.4f; path.reset(); path.moveTo(7.5f, 12.5f); path.lineTo(10.5f, 15.5f); path.lineTo(16.5f, 8.5f); c.drawPath(path, p)
            }
            Tool.FIELD_RADIO -> {
                p.color = tint; p.strokeWidth = 1.5f; c.drawCircle(12f, 12f, 8f, p)
                f.color = accent; c.drawCircle(12f, 12f, 4f, f)
            }
            Tool.FIELD_LIST -> {
                p.color = tint; p.strokeWidth = 1.5f; c.drawRect(2f, 6f, 22f, 18f, p); c.drawLine(15f, 6f, 15f, 18f, p)
                p.color = accent; p.strokeWidth = 1.8f; path.reset(); path.moveTo(16.5f, 10.5f); path.lineTo(18.5f, 13f); path.lineTo(20.5f, 10.5f); c.drawPath(path, p)
                p.color = tint; p.strokeWidth = 1.4f; c.drawLine(5f, 12f, 12f, 12f, p)
            }
            Tool.MEASURE_DIST -> {
                p.color = accent; p.strokeWidth = 1.8f; c.drawLine(3f, 14f, 21f, 14f, p); c.drawLine(3f, 10f, 3f, 18f, p); c.drawLine(21f, 10f, 21f, 18f, p)
                p.color = tint; p.strokeWidth = 1.3f; c.drawLine(8f, 6f, 16f, 6f, p)
            }
            Tool.MEASURE_PERIM -> {
                p.color = accent; p.strokeWidth = 1.8f; path.reset(); path.moveTo(3f, 19f); path.lineTo(9f, 7f); path.lineTo(15f, 15f); path.lineTo(21f, 5f); c.drawPath(path, p)
                f.color = tint; for (q in listOf(3f to 19f, 9f to 7f, 15f to 15f, 21f to 5f)) c.drawCircle(q.first, q.second, 1.6f, f)
            }
            Tool.MEASURE_AREA -> {
                f.color = accent; f.alpha = 90; path.reset(); path.moveTo(4f, 19f); path.lineTo(5f, 6f); path.lineTo(18f, 4f); path.lineTo(20f, 17f); path.close(); c.drawPath(path, f); f.alpha = 255
                p.color = accent; p.strokeWidth = 1.6f; c.drawPath(path, p)
            }
            Tool.REDACT -> {
                f.color = Color.BLACK; c.drawRect(3f, 8f, 21f, 13f, f)
                p.color = tint; p.strokeWidth = 1.5f; c.drawLine(3f, 5f, 12f, 5f, p); c.drawLine(3f, 17f, 21f, 17f, p); c.drawLine(3f, 21f, 15f, 21f, p)
            }
            // V38: Bereichsredaktion – gestrichelter Rahmen mit schwarzer Fläche
            Tool.REDACT_AREA -> {
                p.color = tint; p.strokeWidth = 1.5f; p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(2.5f, 2f), 0f)
                c.drawRect(3f, 4f, 21f, 20f, p); p.pathEffect = null
                f.color = Color.BLACK; c.drawRect(7f, 8f, 17f, 16f, f); f.color = tint; c.drawRect(7f, 8f, 17f, 16f, p.apply { strokeWidth = 1f })
            }
            // V38: Seitenredaktion – Blatt mit geschwärztem Inhalt
            Tool.REDACT_PAGE -> {
                p.color = tint; p.strokeWidth = 1.6f
                path.reset(); path.moveTo(5f, 3f); path.lineTo(15f, 3f); path.lineTo(19f, 7f); path.lineTo(19f, 21f); path.lineTo(5f, 21f); path.close(); c.drawPath(path, p)
                f.color = Color.BLACK; c.drawRect(7.5f, 9f, 16.5f, 18.5f, f); p.strokeWidth = 0.8f; c.drawRect(7.5f, 9f, 16.5f, 18.5f, p)
            }
            // V38: Schwärzung durch Suche – Lupe mit schwarzem Balken
            Tool.REDACT_SEARCH -> {
                f.color = Color.BLACK; c.drawRect(2f, 3f, 12f, 7f, f); p.color = tint; p.strokeWidth = 0.8f; c.drawRect(2f, 3f, 12f, 7f, p)
                p.strokeWidth = 1.8f; c.drawCircle(13f, 13f, 5.5f, p); c.drawLine(17f, 17f, 21.5f, 21.5f, p)
            }
            // V38: Link – zwei verschränkte Kettenglieder
            Tool.LINK -> {
                p.color = tint; p.strokeWidth = 1.8f
                c.save(); c.rotate(-45f, 12f, 12f)
                c.drawRoundRect(RectF(3f, 9f, 13.5f, 15f), 3f, 3f, p); c.drawRoundRect(RectF(10.5f, 9f, 21f, 15f), 3f, 3f, p)
                c.restore()
                f.color = accent; c.drawCircle(12f, 12f, 1.3f, f)
            }
            // V38: Audio aufnehmen – Mikrofon
            Tool.SOUND -> {
                f.color = accent; c.drawRoundRect(RectF(9f, 3f, 15f, 14f), 3f, 3f, f)
                p.color = tint; p.strokeWidth = 1.6f
                c.drawArc(RectF(6f, 6f, 18f, 17f), 0f, 180f, false, p); c.drawLine(12f, 17f, 12f, 21f, p); c.drawLine(8.5f, 21f, 15.5f, 21f, p)
            }
            // V40: Audio-Button – abgerundete Schaltfläche mit ▶
            Tool.AUDIO_BTN -> {
                p.color = tint; p.strokeWidth = 1.6f
                c.drawRoundRect(RectF(2.5f, 6f, 21.5f, 18f), 4f, 4f, p)
                f.color = accent
                path.reset(); path.moveTo(7f, 8.8f); path.lineTo(12.5f, 12f); path.lineTo(7f, 15.2f); path.close(); c.drawPath(path, f)
                f.color = tint; c.drawRect(14.5f, 10.8f, 19f, 13.2f, f)
            }
            // V38: Anhang – Büroklammer
            Tool.ATTACH -> {
                p.color = tint; p.strokeWidth = 1.7f
                path.reset(); path.moveTo(15.5f, 7f); path.lineTo(15.5f, 16.5f)
                path.arcTo(RectF(9f, 13.5f, 15.5f, 20f), 0f, 180f); path.lineTo(9f, 5.5f)
                path.arcTo(RectF(9f, 2.5f, 13.5f, 7f), 180f, 180f); path.lineTo(13.5f, 15.5f)
                path.arcTo(RectF(11f, 14f, 13.5f, 16.5f), 0f, 180f); path.lineTo(11f, 8f)
                c.drawPath(path, p)
                f.color = accent; c.drawCircle(19f, 5f, 1.8f, f)
            }
            // V39: Text-Link – unterstrichener Text mit Kettenglied
            Tool.TEXT_LINK -> {
                p.color = tint; p.strokeWidth = 1.6f
                path.reset(); path.moveTo(3f, 12f); path.lineTo(6.5f, 3.5f); path.lineTo(10f, 12f); path.moveTo(4.3f, 9f); path.lineTo(8.7f, 9f); c.drawPath(path, p)
                p.color = accent; p.strokeWidth = 1.8f; c.drawLine(2.5f, 14.5f, 11f, 14.5f, p)
                p.color = tint; p.strokeWidth = 1.6f
                c.save(); c.rotate(-45f, 16.5f, 16.5f)
                c.drawRoundRect(RectF(11f, 14f, 17.5f, 19f), 2.5f, 2.5f, p); c.drawRoundRect(RectF(15.5f, 14f, 22f, 19f), 2.5f, 2.5f, p)
                c.restore()
            }
            // V39: Kamera (V49: „Bild aufnehmen“)
            Tool.CAMERA -> {
                p.color = tint; p.strokeWidth = 1.7f
                path.reset(); path.moveTo(3f, 8f); path.lineTo(7.5f, 8f); path.lineTo(9f, 5.5f); path.lineTo(15f, 5.5f); path.lineTo(16.5f, 8f); path.lineTo(21f, 8f)
                path.lineTo(21f, 19f); path.lineTo(3f, 19f); path.close(); c.drawPath(path, p)
                f.color = accent; c.drawCircle(12f, 13.2f, 3.4f, f); c.drawCircle(12f, 13.2f, 3.4f, p)
            }
            // V39: Ausschnitt – gestrichelter Rahmen mit Schere-Ecken; V49 (Punkt 15): PNG und PDF mit Kürzel
            Tool.SNAPSHOT, Tool.SNAPSHOT_PNG, Tool.SNAPSHOT_PDF -> {
                p.color = tint; p.strokeWidth = 1.6f; p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(2.5f, 2f), 0f)
                c.drawRect(4f, 6f, 20f, 18f, p); p.pathEffect = null
                p.strokeWidth = 2.2f
                c.drawLine(2f, 4f, 7f, 4f, p); c.drawLine(2f, 4f, 2f, 9f, p); c.drawLine(22f, 20f, 17f, 20f, p); c.drawLine(22f, 20f, 22f, 15f, p)
                if (tool == Tool.SNAPSHOT) { f.color = accent; c.drawCircle(12f, 12f, 2.4f, f) }
                else {
                    f.color = if (tool == Tool.SNAPSHOT_PDF) 0xFFB71C1C.toInt() else accent
                    c.drawRoundRect(RectF(5.5f, 8.5f, 18.5f, 15.5f), 1.5f, 1.5f, f)
                    val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD; textSize = 5.4f }
                    c.drawText(if (tool == Tool.SNAPSHOT_PDF) "PDF" else "PNG", 12f, 14f, tp)
                }
            }
            // V49 (Punkt 17): Bildschirmaufnahme – Bildschirm mit rotem Aufnahmepunkt
            Tool.SCREEN_REC -> {
                p.color = tint; p.strokeWidth = 1.6f
                c.drawRoundRect(RectF(6f, 2.5f, 18f, 21.5f), 2.5f, 2.5f, p); c.drawLine(10.5f, 19f, 13.5f, 19f, p)
                f.color = 0xFFE44234.toInt(); c.drawCircle(12f, 11f, 3.6f, f)
            }
            // V49 (Punkt 16): Video aufnehmen – Kamera mit Aufnahmepunkt; (Punkt 18) Video – Filmstreifen
            Tool.VIDEO_REC, Tool.VIDEO_FILE -> {
                p.color = tint; p.strokeWidth = 1.6f
                if (tool == Tool.VIDEO_REC) {
                    c.drawRoundRect(RectF(2.5f, 7f, 15.5f, 17f), 2f, 2f, p)
                    path.reset(); path.moveTo(15.5f, 10.5f); path.lineTo(21.5f, 7.5f); path.lineTo(21.5f, 16.5f); path.lineTo(15.5f, 13.5f); c.drawPath(path, p)
                    f.color = 0xFFE44234.toInt(); c.drawCircle(9f, 12f, 2.6f, f)
                } else {
                    c.drawRoundRect(RectF(3f, 4f, 21f, 20f), 1.5f, 1.5f, p)
                    c.drawLine(7f, 4f, 7f, 20f, p); c.drawLine(17f, 4f, 17f, 20f, p)
                    for (yy in listOf(7f, 12f, 17f)) { c.drawLine(3f, yy, 7f, yy, p); c.drawLine(17f, yy, 21f, yy, p) }
                    f.color = accent; path.reset(); path.moveTo(10f, 9f); path.lineTo(14.5f, 12f); path.lineTo(10f, 15f); path.close(); c.drawPath(path, f)
                }
            }
            // V49 (Punkt 18): Audio – Note mit Schallwelle
            Tool.AUDIO_FILE -> {
                p.color = tint; p.strokeWidth = 1.7f
                c.drawLine(10f, 17f, 10f, 4f, p); c.drawLine(10f, 4f, 16f, 6f, p)
                f.color = accent; c.drawOval(RectF(4.5f, 14.5f, 10.5f, 19.5f), f)
                c.drawArc(RectF(13f, 10f, 19f, 20f), -60f, 120f, false, p); c.drawArc(RectF(13f, 7f, 23f, 23f), -50f, 100f, false, p)
            }
            // V49 (Punkt 14): Text per Sprache – „T“ mit Mikrofon (direkt: mit Schreibmarke)
            Tool.TEXT_VOICE, Tool.TEXT_INLINE_VOICE -> {
                p.color = accent; p.strokeWidth = 2.4f; c.drawLine(2f, 4.5f, 12f, 4.5f, p); c.drawLine(7f, 4.5f, 7f, 17f, p)
                if (tool == Tool.TEXT_INLINE_VOICE) { p.color = tint; p.strokeWidth = 1.3f; c.drawLine(10.5f, 10f, 10.5f, 17f, p) }
                f.color = tint; c.drawRoundRect(RectF(15f, 8f, 19.5f, 16f), 2.25f, 2.25f, f)
                p.color = tint; p.strokeWidth = 1.4f
                c.drawArc(RectF(13f, 10.5f, 21.5f, 18.5f), 0f, 180f, false, p); c.drawLine(17.25f, 18.5f, 17.25f, 21.5f, p); c.drawLine(14.5f, 21.5f, 20f, 21.5f, p)
            }
            // V49 (Punkt 3): Funktionsmarker – Symbol der Funktion über einem Marker-Strich
            Tool.F_TRANSLATE, Tool.F_SHARE, Tool.F_SUMMARY, Tool.F_ASK_KI, Tool.F_SPEAK, Tool.F_COPY, Tool.F_WEB, Tool.F_FLATTEN -> {
                f.color = 0xFF23A6E0.toInt(); f.alpha = 150; c.drawRoundRect(RectF(2f, 18.5f, 22f, 23f), 1.5f, 1.5f, f); f.alpha = 255
                val ic = when (tool) { Tool.F_TRANSLATE -> Ic.TRANSLATE; Tool.F_SHARE -> Ic.SHARE; Tool.F_SUMMARY -> Ic.KI_SUMMARY; Tool.F_ASK_KI -> Ic.KI_ASK
                    Tool.F_SPEAK -> Ic.SPEAKER; Tool.F_COPY -> Ic.COPY; Tool.F_WEB -> Ic.WEB; else -> Ic.FLATTEN }
                c.save(); c.translate(3f, 0f); c.scale(0.75f, 0.75f)
                LineIcon(ctx, ic, tint, 24f).apply { setBounds(0, 0, 24, 24) }.draw(c)
                c.restore()
            }
            Tool.F_CHATGPT, Tool.F_CLAUDE, Tool.F_GEMINI, Tool.F_VOCAB -> {
                f.color = 0xFF23A6E0.toInt(); f.alpha = 150; c.drawRoundRect(RectF(2f, 18.5f, 22f, 23f), 1.5f, 1.5f, f); f.alpha = 255
                p.color = tint; p.strokeWidth = 1.5f
                if (tool == Tool.F_VOCAB) c.drawRoundRect(RectF(3f, 2f, 21f, 16f), 2f, 2f, p)
                else {
                    path.reset(); path.addRoundRect(RectF(2.5f, 2f, 21.5f, 13.5f), 3f, 3f, Path.Direction.CW); path.moveTo(7f, 13.5f); path.lineTo(6f, 17f); path.lineTo(10.5f, 13.5f)
                    c.drawPath(path, p)
                }
                val lab = when (tool) { Tool.F_CHATGPT -> "GPT"; Tool.F_CLAUDE -> "Cl"; Tool.F_GEMINI -> "Ge"; else -> "V→" }
                val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint; textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD; textSize = if (lab.length >= 3) 6.4f else 8f }
                c.drawText(lab, 12f, if (tool == Tool.F_VOCAB) 11.8f else 10.6f, tp)
            }
            // V39: Formularfelder erkennen – Formular mit Zauberstab-Funken
            Tool.FIELD_DETECT -> {
                p.color = tint; p.strokeWidth = 1.5f
                c.drawRect(3f, 4f, 16f, 20f, p); c.drawLine(5.5f, 9f, 13.5f, 9f, p); c.drawLine(5.5f, 13f, 13.5f, 13f, p); c.drawRect(5.5f, 15.5f, 8f, 18f, p)
                f.color = accent
                path.reset(); path.moveTo(19f, 3f); path.lineTo(20f, 6f); path.lineTo(23f, 7f); path.lineTo(20f, 8f); path.lineTo(19f, 11f); path.lineTo(18f, 8f); path.lineTo(15f, 7f); path.lineTo(18f, 6f); path.close()
                c.drawPath(path, f)
            }
            Tool.TO_WORD, Tool.TO_PPT, Tool.TO_EXCEL, Tool.TO_JPG, Tool.TO_PNG, Tool.TO_PDFA, Tool.TO_HTML -> {
                // V39: Blatt mit Kürzel des Zielformats (wie Xodo „In Word“, „In JPG“ …)
                p.color = tint; p.strokeWidth = 1.5f
                path.reset(); path.moveTo(5f, 2.5f); path.lineTo(14.5f, 2.5f); path.lineTo(19f, 7f); path.lineTo(19f, 21.5f); path.lineTo(5f, 21.5f); path.close(); c.drawPath(path, p)
                val (lab, col) = when (tool) {
                    Tool.TO_WORD -> "W" to 0xFF2B579A.toInt(); Tool.TO_PPT -> "P" to 0xFFD24726.toInt(); Tool.TO_EXCEL -> "X" to 0xFF217346.toInt()
                    Tool.TO_JPG -> "JPG" to accent; Tool.TO_PNG -> "PNG" to accent; Tool.TO_PDFA -> "A" to 0xFFB71C1C.toInt(); else -> "</>" to accent
                }
                f.color = col; c.drawRoundRect(RectF(2f, 10f, 17f, 18.5f), 1.5f, 1.5f, f)
                val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD
                    textSize = if (lab.length >= 3) 5.6f else 7.5f }
                c.drawText(lab, 9.5f, 16.8f, tp)
            }
            Tool.MULTI -> {
                p.color = tint
                p.strokeWidth = 1.7f
                p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(2.5f, 2f), 0f)
                c.drawRect(4f, 4f, 19f, 19f, p)
                p.pathEffect = null
                c.drawLine(16f, 19f, 23f, 19f, p)
                c.drawLine(19f, 16f, 19f, 23f, p)
            }
            Tool.COMB -> {
                // Xodo: Kasten mit „A|B“
                p.color = accent; p.strokeWidth = 1.6f; c.drawRoundRect(RectF(2.5f, 6f, 21.5f, 18f), 1.5f, 1.5f, p)
                p.strokeWidth = 1.3f; c.drawLine(12f, 6f, 12f, 18f, p)
                p.strokeWidth = 1.5f; path.reset(); path.moveTo(4.8f, 15.5f); path.lineTo(7.2f, 8.5f); path.lineTo(9.6f, 15.5f); path.moveTo(5.7f, 13f); path.lineTo(8.7f, 13f); c.drawPath(path, p)
                path.reset(); path.moveTo(14.5f, 8.5f); path.lineTo(14.5f, 15.5f); path.lineTo(17.4f, 15.5f); path.cubicTo(19.6f, 15.5f, 19.6f, 12f, 17.2f, 12f); path.lineTo(14.5f, 12f)
                path.moveTo(17f, 12f); path.cubicTo(19f, 12f, 19f, 8.5f, 17f, 8.5f); path.lineTo(14.5f, 8.5f); c.drawPath(path, p)
            }
            Tool.DATE -> {
                p.color = accent; p.strokeWidth = 1.6f; c.drawRoundRect(RectF(3.5f, 5f, 20.5f, 20.5f), 1.5f, 1.5f, p)
                c.drawLine(3.5f, 9.5f, 20.5f, 9.5f, p); c.drawLine(8f, 3f, 8f, 6.5f, p); c.drawLine(16f, 3f, 16f, 6.5f, p)
                f.color = accent; for (yy in listOf(13f, 17f)) for (xx in listOf(7.5f, 12f, 16.5f)) c.drawRect(xx - 1.1f, yy - 1.1f, xx + 1.1f, yy + 1.1f, f)
            }
            Tool.CHECK -> {
                p.color = tint; p.strokeWidth = 1.6f; c.drawRoundRect(RectF(4f, 4f, 20f, 20f), 1.5f, 1.5f, p)
                p.color = accent; p.strokeWidth = 2f; path.reset(); path.moveTo(7.5f, 12.5f); path.lineTo(10.5f, 15.5f); path.lineTo(16.5f, 8.5f); c.drawPath(path, p)
            }
            Tool.CROSS -> {
                p.color = tint; p.strokeWidth = 1.6f; c.drawRoundRect(RectF(4f, 4f, 20f, 20f), 1.5f, 1.5f, p)
                p.color = accent; p.strokeWidth = 1.8f; c.drawLine(8.5f, 8.5f, 15.5f, 15.5f, p); c.drawLine(15.5f, 8.5f, 8.5f, 15.5f, p)
            }
            Tool.DOT -> {
                p.color = tint; p.strokeWidth = 1.6f; c.drawRoundRect(RectF(4f, 4f, 20f, 20f), 1.5f, 1.5f, p)
                f.color = accent; c.drawCircle(12f, 12f, 3.6f, f)
            }
            Tool.LASSO -> {
                p.color = tint; p.strokeWidth = 1.6f
                p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(2.2f, 1.8f), 0f)
                path.reset(); path.moveTo(6f, 15f); path.cubicTo(1f, 12f, 4f, 4f, 12f, 4f); path.cubicTo(20f, 4f, 23f, 10f, 18f, 14f); path.cubicTo(15f, 16.5f, 10f, 16.5f, 8f, 15.5f)
                c.drawPath(path, p); p.pathEffect = null
                path.reset(); path.moveTo(8f, 15.5f); path.cubicTo(5f, 17f, 6f, 20f, 9f, 19.5f); path.lineTo(7f, 22.5f); c.drawPath(path, p)
            }
            Tool.SELECT -> {
                f.color = tint; path.reset(); path.moveTo(6f, 3f); path.lineTo(6f, 19f); path.lineTo(10f, 15f); path.lineTo(13f, 21f); path.lineTo(15.5f, 20f)
                path.lineTo(12.5f, 14f); path.lineTo(18f, 14f); path.close(); c.drawPath(path, f)
            }
        }
        c.restore()
    }

    override fun setAlpha(alpha: Int) { p.alpha = alpha; f.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
