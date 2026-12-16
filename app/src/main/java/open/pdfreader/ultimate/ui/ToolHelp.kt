package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * V37 (Punkt 3): Reiter „Erklärung“ unter „Alle“ – alle Werkzeugsymbole, nur zur Information. Antippen eines Symbols
 * zeigt, was das Werkzeug tut, wie man es benutzt und welche Einstellungen es hat. Die Leiste erscheint nicht beim
 * Bearbeiten der Werkzeugleisten und wählt kein Werkzeug.
 */
object ToolHelp {
    /** Funktion, Bedienung, Einstellungen (je ein Punkt) und optional ein Tipp. */
    data class Info(val what: String, val how: String, val settings: List<String>, val tip: String? = null)

    // ------------------------------------------------------------------ Bausteine der Einstellungen

    private val FARBE: String get() = tr("Farbe – Palette, Favoriten, zuletzt benutzte Farben oder Farbkreis mit Hex-Eingabe")
    private val RANDFARBE: String get() = tr("Randfarbe – Farbe der Linie bzw. des Rahmens")
    private val DECKKRAFT: String get() = tr("Deckkraft in % – der Wert lässt sich antippen und eintippen")
    private val STRICH: String get() = tr("Strich – Linienstärke in pt")
    private val DRUCK: String get() = tr("Druck – die Strichbreite folgt dem Druck des S-Pens")
    private val FUELLUNG: String get() = tr("Füllfarbe – Fläche innen (auch „keine Farbe“)")
    private val STRICHSTIL: String get() = tr("Strichstil – durchgezogen, gestrichelt oder Wolkenrand")
    private val LINIENSTIL: String get() = tr("Strichstil – durchgezogen oder gestrichelt")
    private val ENDEN: String get() = tr("Linienanfang und Linienende – ohne, offener oder geschlossener Pfeil, umgekehrter Pfeil, Querstrich, Kreis, Raute, Quadrat, Schrägstrich")
    private val VOREINST: String get() = tr("Voreinstellungen – vier gespeicherte Stile in der unteren Leiste; Antippen wechselt, jede Stiländerung wird in der aktiven Voreinstellung gespeichert")
    private val TEXTFARBE: String get() = tr("Textfarbe (Aa)")
    private val HINTERGRUND: String get() = tr("Hintergrundfarbe des Kastens (auch „keine Farbe“)")
    private val TEXTGROESSE: String get() = tr("Textgröße in pt")
    private val SCHRIFT: String get() = tr("Schriftart – Sans, Serif, Mono oder eigene Schrift (TTF/OTF)")
    private val AUSRICHTUNG: String get() = tr("Ausrichtung – links, Mitte, rechts sowie oben, Mitte, unten")
    private val FORMAT: String get() = tr("Erweitertes Textformat – fett, kursiv, unterstrichen")
    private val TEXTSTIL_HINWEIS: String get() = tr("Stil öffnen: lange auf das Symbol in der Leiste drücken oder im Schnellmenü der Anmerkung auf „Stil“ tippen.")

    private val textBox = listOf(TEXTFARBE, RANDFARBE, HINTERGRUND, STRICH + tr(" (Rahmen)"), TEXTGROESSE, DECKKRAFT, SCHRIFT, AUSRICHTUNG, FORMAT, VOREINST)
    private val markup = listOf(FARBE, DECKKRAFT, VOREINST + tr(" (Standard: Gelb, Türkis, Grün, Rot)"))
    private val form = listOf(tr("Name des Feldes und Optionen – beim Anlegen; später über das Schnellmenü des Feldes änderbar"))

    fun info(t: Tool): Info = when (t) {
        Tool.HIGHLIGHT -> Info(
            tr("Hinterlegt Text farbig – wie ein Leuchtstift auf Papier."),
            tr("Mit dem S-Pen über den Text ziehen (mit dem Finger: lange drücken und ziehen). Funktioniert im Lesemodus und in der Seitenansicht und folgt den Zeichen, auch im Blocksatz. Eine Markierung antippen öffnet ihr Menü (Kopieren, Vorlesen, Suchen, Notiz, Typ, Löschen …)."),
            markup, tr("Anfasser an Anfang und Ende einer gewählten Markierung vergrößern oder verkleinern sie."))
        Tool.VOCAB -> Info(
            tr("Textmarker für Vokabeln: Die Anmerkung der Markierung ist die Grundform des Wortes (z. B. „frugaux“ → „frugal“)."),
            tr("Wie den Textmarker über ein Wort oder eine Wendung ziehen. Die Grundform wird automatisch als Anmerkung gespeichert – auf Wunsch online im Wiktionary nachgeschlagen."),
            listOf(DECKKRAFT, tr("Farbe – fest (Standard Gelb); änderbar nur unter Einstellungen › Anmerkungen › „Vokabel- und Original-Textmarker“"),
                tr("Grundform online nachschlagen – ebenda ein- oder ausschalten")),
            tr("„In Originaltext umwandeln“ im Menü einer Markierung macht daraus eine O-Markierung."))
        Tool.ORIGINAL -> Info(
            tr("Textmarker, dessen Anmerkung der markierte Text 1 zu 1 ist."),
            tr("Wie den Textmarker über den Text ziehen; der Text wird unverändert als Anmerkung gespeichert."),
            listOf(DECKKRAFT, tr("Farbe – fest (Standard Orange); änderbar nur unter Einstellungen › Anmerkungen › „Vokabel- und Original-Textmarker“")),
            tr("„Zu Vokabel umwandeln“ im Menü einer Markierung macht daraus eine V-Markierung."))
        Tool.EXPRESSION -> Info(
            tr("Textmarker für Ausdrücke: Die Anmerkung ist – wie beim Original-Textmarker – der markierte Text 1 zu 1; die eigene Farbe unterscheidet Ausdrücke bei der Weiterverarbeitung."),
            tr("Wie den Textmarker über den Ausdruck ziehen; der Text wird unverändert als Anmerkung gespeichert."),
            listOf(DECKKRAFT, tr("Farbe – fest (Standard Hellblau); änderbar nur unter Einstellungen › Anmerkungen › „Vokabel-, Original- und Ausdruck-Textmarker“")),
            null)
        Tool.UNDERLINE -> Info(tr("Unterstreicht Text."), tr("Mit dem S-Pen über den Text ziehen – im Lesemodus und in der Seitenansicht."),
            markup, tr("Den Typ einer Markierung (Textmarker, Unterstreichen, Durchstreichen, Wellenlinie) ändert ihr Stil-Blatt."))
        Tool.STRIKEOUT -> Info(tr("Streicht Text durch."), tr("Mit dem S-Pen über den Text ziehen – im Lesemodus und in der Seitenansicht."),
            markup, tr("Den Typ einer Markierung ändert ihr Stil-Blatt."))
        Tool.SQUIGGLY -> Info(tr("Setzt eine Wellenlinie unter Text – z. B. für Fehler oder Fragen."), tr("Mit dem S-Pen über den Text ziehen – im Lesemodus und in der Seitenansicht."),
            markup, tr("Den Typ einer Markierung ändert ihr Stil-Blatt."))
        Tool.SMART -> Info(
            tr("Textmarker, der auch auf Scans ohne Textebene funktioniert."),
            tr("In der Seitenansicht über die Zeile ziehen. Gibt es eine Textebene, wird der Text markiert; sonst markiert das Werkzeug den dunklen Zeilenstreifen unter dem Strich (Bildanalyse)."),
            listOf(FARBE, DECKKRAFT, VOREINST))
        Tool.SMART_PEN -> Info(
            tr("Stift und Textmarker in einem: Ein Strich über Text wird zur Textmarkierung, anderswo bleibt er ein Freihandstrich."),
            tr("In der Seitenansicht einfach schreiben bzw. über Text streichen – das Werkzeug entscheidet selbst."),
            listOf(tr("Reiter TINTE: {1}; {2}; Deckkraft; Druck; Voreinstellungen", FARBE, STRICH),
                tr("Reiter TEXTMARKIERUNG: Typ (Textmarker, Unterstreichen, Durchstreichen, Wellenlinie), Farbe, Deckkraft")))
        Tool.PEN -> Info(
            tr("Freihand schreiben und zeichnen."),
            tr("In der Seitenansicht mit dem S-Pen schreiben; der Finger scrollt (mit der Einstellung „Mit dem Finger zeichnen“ zeichnet auch der Finger, gescrollt wird dann mit zwei Fingern). Kurz aufeinanderfolgende Striche werden zu einer Anmerkung zusammengefasst."),
            listOf(FARBE, STRICH, DECKKRAFT, DRUCK, VOREINST + tr(" (Standard: Rot, Grün, Blau, Schwarz)")))
        Tool.MARKER -> Info(
            tr("Breiter, halbtransparenter Freihandstrich – wie ein Leuchtstift, aber unabhängig vom Text (z. B. für Bilder oder Scans)."),
            tr("In der Seitenansicht über die gewünschte Stelle malen."),
            listOf(FARBE, STRICH, DECKKRAFT, VOREINST))
        Tool.ERASER -> Info(
            tr("Löscht Anmerkungen durch Überfahren."),
            tr("Über Freihandstriche, Formen oder Markierungen fahren – auch im Lesemodus (Markierungen). Ein Radiervorgang ist ein Rückgängig-Schritt."),
            listOf(tr("Strich – Größe des Radierkreises"), tr("Nur Tinte löschen – schützt Markierungen und Formen"),
                tr("Tintenradiermodus – Pixel (nur die überfahrenen Teile) oder Strich (ganze Striche)"), tr("Voreinstellungen – vier Radierergrößen")),
            tr("Je nach Einstellung radiert der S-Pen auch mit gedrückter Taste (Einstellungen › Stift › „S-Pen-Taste gedrückt halten“)."))
        Tool.RECT -> Info(tr("Zeichnet ein Rechteck."), tr("In der Seitenansicht diagonal aufziehen. Danach verschieben, in der Größe ändern oder kommentieren."),
            listOf(RANDFARBE, FUELLUNG, STRICH, DECKKRAFT, STRICHSTIL, VOREINST))
        Tool.SPOILER -> Info(
            tr("Verdeckte Lösung: ein farbiges Kästchen, das die hinterlegte Lösung erst beim Antippen zeigt – ohne Tastatur und ohne neues Fenster."),
            tr("Kästchen aufziehen und die Lösung eingeben. Später genügt ein Tipp auf das Kästchen; Tippen daneben, Blättern oder Zurück schließt die Lösung wieder. Der Stift in der Lösungskarte öffnet „Lösung bearbeiten“."),
            listOf(tr("Farbe – Rand und Fläche des Kästchens"), DECKKRAFT, VOREINST),
            tr("In der PDF ist der Spoiler ein Rechteck mit Notiz (Betreff „Spoiler“); andere Programme zeigen die Lösung als Notiz."))
        Tool.ELLIPSE -> Info(tr("Zeichnet eine Ellipse oder einen Kreis."), tr("In der Seitenansicht aufziehen; danach verschieben oder in der Größe ändern."),
            listOf(RANDFARBE, FUELLUNG, STRICH, DECKKRAFT, STRICHSTIL, VOREINST))
        Tool.LINE -> Info(tr("Zeichnet eine gerade Linie."), tr("In der Seitenansicht vom Anfang zum Ende ziehen. Mit „Intelligentes Einrasten“ rastet sie in 15°-Schritten ein."),
            listOf(FARBE, STRICH, DECKKRAFT, LINIENSTIL, ENDEN, VOREINST))
        Tool.ARROW -> Info(tr("Zeichnet einen Pfeil."), tr("In der Seitenansicht vom Anfang zur Spitze ziehen; rastet mit „Intelligentes Einrasten“ in 15°-Schritten ein."),
            listOf(FARBE, STRICH, DECKKRAFT, LINIENSTIL, ENDEN, VOREINST))
        Tool.POLYGON -> Info(
            tr("Zeichnet eine geschlossene Vieleckform."),
            tr("Punkt für Punkt antippen. Die Leiste zeigt dabei „FERTIG | ↶ ↷“: ↶ nimmt den letzten Punkt zurück, ↷ stellt ihn wieder her. FERTIG, Doppeltippen oder Antippen des ersten Punkts schließt die Form."),
            listOf(RANDFARBE, FUELLUNG, STRICH, DECKKRAFT, STRICHSTIL, VOREINST))
        Tool.POLYLINE -> Info(
            tr("Zeichnet einen offenen Linienzug aus mehreren Abschnitten."),
            tr("Punkt für Punkt antippen; FERTIG oder Doppeltippen beendet. ↶ nimmt den letzten Punkt zurück."),
            listOf(FARBE, STRICH, DECKKRAFT, LINIENSTIL, ENDEN, VOREINST))
        Tool.CLOUD -> Info(
            tr("Wolkenform zum Hervorheben eines Bereichs (z. B. Korrekturen in Plänen)."),
            tr("Punkt für Punkt um den Bereich antippen; FERTIG oder Doppeltippen schließt die Wolke."),
            listOf(RANDFARBE, FUELLUNG, STRICH, DECKKRAFT, STRICHSTIL, VOREINST))
        Tool.TEXTBOX -> Info(
            tr("Text in einem Kasten mit Rahmen."),
            tr("Rahmen aufziehen oder Stelle antippen, dann den Text in der Karte eingeben (↙ in der Karte: direkt auf der Seite weiterschreiben). Der Kasten wächst mit dem Text."),
            textBox, TEXTSTIL_HINWEIS)
        Tool.CALLOUT -> Info(
            tr("Legende: Textkasten mit Hinweislinie und Pfeil, der auf eine Stelle zeigt."),
            tr("Von der Pfeilspitze zum Textkasten ziehen (oder antippen) und den Text eingeben. Pfeilspitze und Knick lassen sich danach verschieben."),
            textBox, TEXTSTIL_HINWEIS)
        Tool.NOTE -> Info(
            tr("Haftnotiz: kleines Symbol auf der Seite mit einem Kommentar dahinter."),
            tr("Stelle antippen und den Kommentar eingeben. Antippen des Symbols zeigt bzw. bearbeitet die Notiz."),
            listOf(FARBE, DECKKRAFT, tr("Symbol – Kommentar, Notiz, Hilfe, Einfügen, Schlüssel, Absatz, Neuer Absatz, Stern, Häkchen, Kreuz, Kreis, Pfeil"), VOREINST))
        Tool.CARET -> Info(
            tr("Einfügezeichen (^): markiert eine Stelle im Text, an der etwas ergänzt werden soll; der zu ergänzende Text steht als Kommentar dabei."),
            tr("In der Seitenansicht zwischen zwei Buchstaben antippen – das Zeichen rastet an der Textstelle ein – und den einzufügenden Text eingeben."),
            listOf(FARBE, VOREINST),
            tr("„Ersetzen“ im Auswahlmenü kombiniert Durchstreichen und Einfügezeichen mit neuem Text."))
        Tool.TEXT -> Info(
            tr("Freitext ohne Rahmen auf die Seite schreiben."),
            tr("Stelle antippen (oder Rahmen aufziehen) und den Text in der Karte eingeben. ↙ unten links in der Karte schreibt stattdessen direkt auf der Seite und merkt sich diesen Modus; ↖ neben dem Text wechselt zurück zur Karte."),
            textBox + tr("Text direkt auf der Seite schreiben – auch unter Einstellungen › Anmerkungen"),
            TEXTSTIL_HINWEIS)
        Tool.TEXT_INLINE -> Info(
            tr("Wie „Text einfügen“, aber immer direkt auf der Seite – ohne Eingabekarte (wie Xodo)."),
            tr("Stelle antippen und lostippen; Schrift, Größe und Farbe sind wie auf der Seite. Woanders tippen, Zurück oder ein Werkzeugwechsel speichert; ein leerer Text wird verworfen. ↖ neben dem Text öffnet für diesen Text die Karte."),
            textBox, tr("Der gemerkte Modus von „Text einfügen“ bleibt davon unberührt."))
        Tool.COMB -> Info(
            tr("Einzeiliger Text mit festem Zeichenabstand – für Kästchenfelder (Kammfelder) wie Postleitzahl oder Kundennummer."),
            tr("Stelle antippen und den Text eingeben; das Feld wächst mit dem Text. Den Abstand so einstellen, dass jedes Zeichen in einem Kästchen steht."),
            listOf(TEXTFARBE, RANDFARBE, FUELLUNG, STRICH + tr(" (Rahmen)"), TEXTGROESSE, DECKKRAFT, SCHRIFT, tr("Zeichenabstand in pt"), VOREINST))
        Tool.DATE -> Info(
            tr("Setzt ein Datum per Kalender."),
            tr("Stelle antippen und das Datum im Kalender wählen (OK). „Datum bearbeiten“ im Schnellmenü öffnet den Kalender erneut."),
            listOf(TEXTFARBE, RANDFARBE, FUELLUNG, STRICH + tr(" (Rahmen)"), TEXTGROESSE, DECKKRAFT, SCHRIFT,
                tr("Datumsformat – z. B. 16.11.2026, 16. November 2026, 2026-11-16 (Wechsel schreibt das Datum neu)"), VOREINST))
        Tool.CHECK -> Info(tr("Setzt ein Häkchen ✓ – zum Ausfüllen von Formularen."), tr("Stelle antippen – auch mit dem Finger."), listOf(FARBE, DECKKRAFT))
        Tool.CROSS -> Info(tr("Setzt ein Kreuz ✗ – zum Ausfüllen von Formularen."), tr("Stelle antippen – auch mit dem Finger."), listOf(FARBE, DECKKRAFT))
        Tool.DOT -> Info(tr("Setzt einen Punkt ● – zum Ausfüllen von Formularen."), tr("Stelle antippen – auch mit dem Finger."), listOf(FARBE, DECKKRAFT))
        Tool.IMAGE -> Info(
            tr("Fügt ein Bild aus deinen Dateien auf der Seite ein."),
            tr("Stelle antippen oder Rahmen aufziehen und ein Bild wählen. Danach verschieben und an den Ecken proportional skalieren."),
            listOf(DECKKRAFT))
        Tool.STAMP -> Info(
            tr("Setzt einen Stempel wie GENEHMIGT, VERTRAULICH, ENTWURF, ABGELEHNT oder HIER UNTERSCHREIBEN – oder einen eigenen."),
            tr("Stelle antippen oder Rahmen aufziehen. Auf der Seite „Stempel“ unter STANDARD oder BENUTZERDEFINIERT wählen; „+“ legt einen eigenen Stempel an (Text, Datum, Zeit, Form, Farbe)."),
            listOf(FARBE, DECKKRAFT))
        Tool.SIGNATURE -> Info(
            tr("Setzt deine handschriftliche Unterschrift (optisch, keine digitale Zertifikatssignatur)."),
            tr("Stelle antippen oder Rahmen aufziehen und eine gespeicherte Unterschrift wählen – oder „Erstellen“: zeichnen, tippen oder als Bild, auf Wunsch speichern. „Verwalten“ löscht gespeicherte Unterschriften."),
            listOf(FARBE, STRICH))
        Tool.SIGFIELD -> Info(
            tr("Legt ein leeres Unterschriftsfeld (Formularfeld) an. Antippen des Feldes setzt später eine Unterschrift ein."),
            tr("In der Seitenansicht einen Rahmen aufziehen."),
            form)
        Tool.REDACT -> Info(
            tr("Textschwärzung: entfernt Text dauerhaft aus der PDF."),
            tr("Über den Text ziehen – die Bereiche werden zuerst nur vorgemerkt (rote Umrandung). Erst „ANWENDEN“ vorn in der Leiste „Redigieren“ (oder „Redigieren“ im Schnellmenü) entfernt nach Bestätigung Text und Bildpunkte endgültig."),
            listOf(tr("Füllfarbe der Schwärzung"), tr("Ersatztext und Vormerkung löschen – in der Vorschau einer vorgemerkten Fläche")),
            tr("Nach dem Anwenden lässt sich das Schwärzen nicht rückgängig machen."))
        Tool.FIELD_TEXT -> Info(
            tr("Legt ein ausfüllbares Formular-Textfeld (AcroForm) an – wie „Textfeld“ in Xodo, ausfüllbar auch in anderen Programmen."),
            tr("Rahmen aufziehen oder Stelle antippen – das Feld entsteht sofort (Name automatisch) und zeigt das Schnellmenü: Stil, Eigenschaften (Name, mehrzeilig), Löschen. Später das Feld antippen und direkt hineintippen; woanders tippen speichert, „Weiter“ auf der Tastatur springt zum nächsten Feld. Ein vorhandenes Feld bearbeiten: mit aktivem Werkzeug antippen."),
            listOf(TEXTFARBE, TEXTGROESSE, tr("Schriftart – Sans (Helvetica), Serif (Times) oder Mono (Courier), damit jedes Programm das Feld gleich zeigt"), VOREINST))
        Tool.FIELD_CHECK -> Info(tr("Legt ein Kontrollkästchen (Formularfeld) an."),
            tr("Stelle antippen (Finger oder S-Pen) – das Kästchen entsteht sofort ohne Namensabfrage und ist ausgewählt: innen ziehen verschiebt, an einem Rand ziehen ändert die Größe. Später: antippen kreuzt an, lange drücken wählt aus (verschieben, Größe, Eigenschaften mit dem Namen, Löschen)."), form)
        Tool.FIELD_RADIO -> Info(
            tr("Legt ein Optionsfeld an. Felder mit gleichem Gruppennamen bilden eine Gruppe, von der nur eines gewählt sein kann."),
            tr("Stelle antippen – das Feld entsteht sofort in der zuletzt benutzten Gruppe (anfangs „Optionsfeld“). Gruppenname ändern: lange drücken › Eigenschaften."), form)
        Tool.FIELD_LIST -> Info(
            tr("Legt eine Auswahlliste an – als Dropdown (eine Zeile mit ▾) oder Liste (alle Optionen untereinander sichtbar, direkt antippen)."),
            tr("Rahmen aufziehen oder Stelle antippen – die Liste entsteht sofort, ohne Namensabfrage und ohne Optionen. Optionen, Name und „Als Liste statt Dropdown“: lange drücken › Eigenschaften (Antippen einer leeren Liste bietet es auch an)."), form)
        Tool.MEASURE_DIST -> Info(
            tr("Misst eine Strecke; der Messwert steht als Etikett an der Linie."),
            tr("In der Seitenansicht vom Anfang zum Ende ziehen."),
            listOf(FARBE, STRICH, DECKKRAFT, VOREINST, tr("Einheit (mm, cm, m, in, ft, pt) und Maßstab 1 : x – auch unter Einstellungen › Anmerkungen › Messen")))
        Tool.MEASURE_PERIM -> Info(
            tr("Misst den Umfang bzw. die Länge eines Linienzugs."),
            tr("Punkte antippen; Doppeltippen oder FERTIG beendet die Messung."),
            listOf(FARBE, STRICH, DECKKRAFT, VOREINST, tr("Einheit und Maßstab 1 : x")))
        Tool.MEASURE_AREA -> Info(
            tr("Misst eine Fläche."),
            tr("Eckpunkte antippen; Doppeltippen oder FERTIG schließt die Fläche und zeigt den Wert."),
            listOf(FARBE, STRICH, DECKKRAFT, VOREINST, tr("Einheit und Maßstab 1 : x")))
        Tool.MULTI -> Info(
            tr("Wählt mehrere Anmerkungen auf einmal aus."),
            tr("In der Seitenansicht ein Rechteck um die Anmerkungen ziehen. Die Leiste bietet dann Löschen, Abflachen und Fertig."),
            emptyList())
        Tool.LASSO -> Info(
            tr("Wie die Mehrfachauswahl, aber mit freier Umrandung."),
            tr("Die gewünschten Anmerkungen frei umfahren; danach Löschen, Abflachen oder Fertig."),
            emptyList())
        // V38
        Tool.REDACT_AREA -> Info(
            tr("Bereichsredaktion: eine rechteckige Fläche – Text, Bilder, Scans – zum Schwärzen vormerken."),
            tr("In der Seitenansicht ein Rechteck aufziehen; es erscheint rot gestrichelt. Antippen der Vormerkung: REDIGIEREN, Stil, Ersatztext, Löschen. „ANWENDEN“ vorn in der Leiste schwärzt alle Vormerkungen endgültig."),
            listOf(tr("Füllfarbe der Schwärzung"), VOREINST + tr(" (Schwarz, Weiß, Grau, Rot)")), tr("Nach dem Anwenden lässt sich das Schwärzen nicht rückgängig machen."))
        Tool.REDACT_PAGE -> Info(
            tr("Seitenredaktion: ganze Seiten zum Schwärzen vormerken."),
            tr("Werkzeug antippen. Im Dialog „Aktuelle Seite markieren“ oder „Bestimmten Seitenbereich markieren“ (von – bis) wählen und REDAKTION MARKIEREN. Die Seiten erhalten einen roten Rahmen; „ANWENDEN“ schwärzt sie endgültig."),
            listOf(tr("Füllfarbe – wie bei der Bereichsredaktion")))
        Tool.REDACT_SEARCH -> Info(
            tr("Schwärzung durch Suche: alle Fundstellen eines Wortes, Namens oder einer Zahl finden und zum Schwärzen vormerken."),
            tr("Werkzeug antippen und den Suchbegriff eingeben. Treffer (mit Kapitel, Seite und Textausschnitt) einzeln oder mit „Alle auswählen“ ankreuzen, dann REDAKTION MARKIEREN. „ANWENDEN“ schwärzt endgültig."),
            listOf(tr("⋮ neben dem Suchfeld – Groß-/Kleinschreibung beachten, nur ganze Wörter"), tr("Füllfarbe – wie bei der Textschwärzung")))
        Tool.LINK -> Info(
            tr("Link: Rechteck auf der Seite, das eine Website öffnet oder zu einer Seite dieser PDF springt."),
            tr("Rechteck aufziehen, dann „Link zu einer Website“ (Adresse, auch aus den Vorlagen) oder „Link zu einer Seite in diesem PDF“ (Seitenzahl) wählen und OK. Antippen eines Links fragt „Webseite öffnen?“ bzw. springt zur Seite. Bearbeiten oder löschen: mit aktivem Link-Werkzeug den Link antippen."),
            listOf(tr("Farbe des Rahmens"), tr("Strich – Rahmenstärke in pt (0 = ohne sichtbaren Rahmen)"), VOREINST,
                tr("Website-Vorlagen – gespeicherte Adressen im Link-Dialog (▾ Vorlagen) und unter Einstellungen › Anmerkungen › „Website-Vorlagen für Links“")))
        Tool.TEXT_LINK -> Info(
            tr("Text-Link: vorhandenen Text auf der Seite mit einer Website oder einer Seite dieser PDF verknüpfen – der Text wird blau (Website) bzw. lila (Seite)."),
            tr("Mit dem S-Pen über den Text ziehen (Tippen = ein Wort), dann „Link zu einer Website“ oder „Link zu einer Seite in diesem PDF“ wählen. Antippen folgt dem Link; lange drücken wählt ihn aus (Link bearbeiten, öffnen, Farbe, Löschen). Schwebt der S-Pen über dem Text, erscheint das Ziel klein und leicht durchsichtig (lange Adressen gekürzt)."),
            listOf(tr("Farben – Einstellungen › Anmerkungen › „Linkfarben“ (Standard Blau und Lila)"), tr("Farbe eines einzelnen Links – Schnellmenü › Farbe"),
                tr("Website-Vorlagen – wie beim Link-Werkzeug")),
            tr("In der PDF ein normaler Link über den Textzeilen; andere Programme folgen ihm ebenfalls."))
        Tool.CAMERA -> if (!DocScanner.AVAILABLE) Info(
            tr("Bild aufnehmen: Papierseiten fotografieren und hinter der aktuellen Seite einfügen."),
            tr("Antippen öffnet die Kamera-App für ein Foto. Danach erscheint die Seite zur Kontrolle (Nach links, Nach rechts, Löschen), „SPEICHERN“ fügt sie ein. Für weitere Seiten das Werkzeug erneut antippen."),
            listOf(tr("Keine Einstellungen – Bildqualität wie von der Kamera-App geliefert (JPEG)")),
            tr("Rückgängig über den Pfeil."))
        else Info(
            tr("Bild aufnehmen: Papierseiten scannen und hinter der aktuellen Seite einfügen."),
            tr("Antippen öffnet den Dokumentscanner (Google Play-Dienste): Seite in den Rahmen halten – „Automatische Aufnahme“ löst selbst aus, „Manuell“ mit dem Auslöser. Danach zuschneiden, drehen, Filter, Säubern; weitere Seiten mit +. „Weiter“ zeigt die Seiten zur Kontrolle (Nach links, Nach rechts, Löschen), „SPEICHERN“ fügt sie ein."),
            listOf(tr("Keine Einstellungen – Bildqualität wie vom Scanner geliefert (JPEG)")),
            tr("Ohne Play-Dienste öffnet die Kamera-App für ein einzelnes Foto. Rückgängig über den Pfeil."))
        Tool.SNAPSHOT, Tool.SNAPSHOT_PNG, Tool.SNAPSHOT_PDF -> Info(
            when (t) {
                Tool.SNAPSHOT_PNG -> tr("Ausschnitt als PNG: einen Bereich des Bildschirms als verlustfreies Bild speichern.")
                Tool.SNAPSHOT_PDF -> tr("Ausschnitt als PDF: einen Bereich des Bildschirms als einseitige PDF speichern.")
                else -> tr("Ausschnitt als JPEG: einen Bereich des Bildschirms als Bild speichern.")
            },
            tr("Unten den Modus wählen: Rechteck (Rahmen aufziehen), Frei (Umriss zeichnen, außerhalb wird weiß) oder Bilder (eingebettete Bilder der sichtbaren Seiten werden umrandet – antippen speichert das Bild in Originalauflösung). Funktioniert auch im Lesemodus (Rechteck oder Frei). Der Hinweis danach bietet „Teilen“."),
            listOf(tr("Modus – Rechteck, Frei oder Bilder (untere Leiste)"), tr("Speicherort – Einstellungen › Speicherorte festlegen")),
            tr("Rechteck und Frei speichern in Bildschirmauflösung, so wie zu sehen (mit Anmerkungen)."))
        Tool.SCREEN_REC -> Info(
            tr("Bildschirmaufnahme: den Bildschirm als Video aufnehmen – wie die Bildschirmaufnahme des Systems."),
            tr("Antippen, wählen, ob der Ton des Mikrofons mit aufgenommen wird, und die Abfrage des Systems bestätigen (ganzer Bildschirm oder nur eine App). Oben im Leser zeigt ein roter Punkt mit Zeit die laufende Aufnahme; antippen oder das Werkzeug erneut antippen beendet sie. Außerhalb der App beendet die Benachrichtigung die Aufnahme."),
            listOf(tr("Mikrofon – beim Start wählbar"), tr("Speicherort – Einstellungen › Speicherorte festlegen (Standard: Filme/{1})", open.pdfreader.ultimate.BuildConfig.FOLDER_NAME)),
            tr("Ton anderer Apps nimmt das System nicht auf, nur das Mikrofon."))
        Tool.TEXT_VOICE, Tool.TEXT_INLINE_VOICE -> Info(
            if (t == Tool.TEXT_VOICE) tr("Wie „Text einfügen“, der Text kommt aber aus der Spracheingabe.") else tr("Wie „Text direkt einfügen“, der Text kommt aber aus der Spracheingabe."),
            tr("Stelle antippen (oder Rahmen aufziehen) und sprechen; ■ beendet die Aufnahme. Die Spracherkennung läuft offline auf dem Gerät (Deutsch, Französisch, Englisch; Sprache unten in der Aufnahmeleiste wählbar). Der erkannte Text erscheint zum Prüfen wie bei „Text einfügen“. Die Aufnahme selbst wird als Audio-Anhang neben dem Text in die PDF eingebettet."),
            textBox + tr("Sprache der Spracheingabe – in der Aufnahmeleiste"),
            tr("Beim ersten Mal das Mikrofon erlauben. Lange Aufnahmen brauchen einige Sekunden zum Erkennen."))
        Tool.VIDEO_REC -> Info(
            tr("Video aufnehmen: ein Video mit der Kamera aufnehmen und als Anhang auf der Seite einbetten."),
            tr("Stelle antippen; die Kamera-App nimmt das Video auf. Danach steht an der Stelle ein Filmsymbol – antippen: Öffnen, Exportieren, Stil, Löschen. Das Video steht auch im Reiter „Anhänge“."),
            listOf(FARBE, DECKKRAFT, VOREINST), tr("Videos machen die PDF groß – kurze Aufnahmen sind besser."))
        Tool.AUDIO_FILE, Tool.VIDEO_FILE -> Info(
            if (t == Tool.AUDIO_FILE) tr("Audio: eine Audiodatei vom Gerät auf der Seite einbetten.") else tr("Video: eine Videodatei vom Gerät auf der Seite einbetten."),
            tr("Stelle antippen und die Datei wählen. Antippen des Symbols: Abspielen bzw. Öffnen, Exportieren, Stil, Löschen. Die Datei steht auch im Reiter „Anhänge“."),
            listOf(FARBE, DECKKRAFT, VOREINST))
        Tool.F_TRANSLATE, Tool.F_SHARE, Tool.F_SUMMARY, Tool.F_ASK_KI, Tool.F_CHATGPT, Tool.F_CLAUDE, Tool.F_GEMINI, Tool.F_SPEAK,
        Tool.F_COPY, Tool.F_WEB, Tool.F_VOCAB, Tool.F_FLATTEN -> Info(
            when (t) {
                Tool.F_TRANSLATE -> tr("Übersetzungsmarker: überstrichenen Text sofort übersetzen.")
                Tool.F_SHARE -> tr("Teilen-Marker: überstrichenen Text an eine App teilen.")
                Tool.F_SUMMARY -> tr("Zusammenfassen-Marker: überstrichenen Text mit dem KI-Assistenten zusammenfassen.")
                Tool.F_ASK_KI -> tr("KI-fragen-Marker: Fragen zum überstrichenen Text an den KI-Assistenten stellen.")
                Tool.F_CHATGPT, Tool.F_CLAUDE, Tool.F_GEMINI -> tr("Marker, der den überstrichenen Text direkt an die KI-App {1} übergibt.", FuncMarkers.appName(t))
                Tool.F_SPEAK -> tr("Vorlese-Marker: ab dem überstrichenen Text vorlesen.")
                Tool.F_COPY -> tr("Kopier-Marker: überstrichenen Text in die Zwischenablage kopieren.")
                Tool.F_WEB -> tr("Websuche-Marker: überstrichenen Text im Internet suchen.")
                Tool.F_VOCAB -> tr("Vokabel-Marker: Markierungen im überstrichenen Bereich zu Vokabeln (Grundform) umwandeln; ohne Markierung die Grundform anzeigen.")
                else -> tr("Abflachen-Marker: Markierungen im überstrichenen Bereich fest in die Seite einbetten.")
            },
            tr("Text mit dem Stift überstreichen – wie beim Auswählen von Text. Beim Loslassen läuft die Funktion; auf dem Text bleibt keine Markierung zurück. Antippen eines Wortes wirkt auf dieses Wort. Im Lesemodus und in der Seitenansicht; mit dem Finger, wenn „Mit dem Finger zeichnen“ eingeschaltet ist."),
            listOf(tr("Keine")),
            tr("Funktionsmarker lassen sich wie alle Werkzeuge in die Favoriten legen oder per dreifachem Antippen frei auf dem Bildschirm platzieren."))
        Tool.FIELD_DETECT -> Info(
            tr("Formularfelder erkennen: macht ein nicht ausfüllbares Formular ausfüllbar."),
            tr("Antippen sucht auf allen Seiten Linien zum Beschriften, Unterstriche (____), Punktreihen und kleine Kästchen und schlägt Textfelder und Kontrollkästchen vor. Die Liste zeigt jeden Fund; „Anlegen“ erstellt die gewählten Felder."),
            listOf(tr("Keine – die Felder lassen sich danach wie andere verschieben, in der Größe ändern und umbenennen")),
            tr("Erkannt wird ohne Internet anhand der Zeichnung der Seite; gescannte Formulare (nur Bild) enthalten keine Linien zum Erkennen."))
        Tool.TO_WORD, Tool.TO_PPT, Tool.TO_EXCEL, Tool.TO_JPG, Tool.TO_PNG, Tool.TO_PDFA, Tool.TO_HTML -> Info(
            when (t) {
                Tool.TO_WORD -> tr("PDF zu Word: Text und Absätze als bearbeitbares Word-Dokument (.docx).")
                Tool.TO_PPT -> tr("PDF zu PowerPoint: jede Seite als Folie (.pptx).")
                Tool.TO_EXCEL -> tr("PDF zu Excel: Text in Zeilen und Spalten (.xlsx), je Seite ein Tabellenblatt.")
                Tool.TO_JPG -> tr("PDF zu JPG: Seiten als Bilder (.jpg).")
                Tool.TO_PNG -> tr("PDF zu PNG: Seiten als Bilder (.png).")
                Tool.TO_PDFA -> tr("PDF zu PDF/A: Archivfassung (PDF/A-2b) mit Farbprofil und Kennzeichnung.")
                else -> tr("PDF zu HTML: Text und Bilder als Webseite (.html).")
            },
            tr("Antippen, Seiten wählen (Seitenbereich wie „1-3,5“ oder Vorschaubilder antippen) und „KONVERTIEREN“. Ziel wählen; mehrere Bilder kommen in eine ZIP-Datei. Alles geschieht offline auf dem Gerät."),
            listOf(tr("Seitenbereich"), if (t == Tool.TO_JPG || t == Tool.TO_PNG) tr("Auflösung (96, 150, 300 dpi)") else tr("Keine weiteren")),
            when (t) {
                Tool.TO_WORD, Tool.TO_EXCEL, Tool.TO_HTML -> tr("Übernommen werden Text, Überschriften und Bilder; komplexe Layouts (Spalten, Tabellenrahmen) werden vereinfacht.")
                Tool.TO_PPT -> tr("Die Folien zeigen die Seiten als Bild – bearbeitbar sind sie als Bild, nicht als Text.")
                Tool.TO_PDFA -> tr("Streng konform ist die Datei nur, wenn alle Schriften eingebettet sind – sonst sagt die App es.")
                else -> ""
            })
        Tool.SOUND -> Info(
            tr("Audio aufnehmen: eine Sprachnotiz mit dem Mikrofon aufnehmen und als Lautsprecher auf die Seite setzen."),
            tr("Stelle antippen (beim ersten Mal das Mikrofon erlauben). Unten erscheint die Aufnahmeleiste: ● nimmt auf, ■ beendet, ▶ spielt ab, ✓ fügt ein, ✕ verwirft. Antippen des Lautsprechers: Abspielen, Exportieren, Stil, Löschen."),
            listOf(FARBE, VOREINST), tr("In der PDF als Ton-Anmerkung (16 Bit, 22,05 kHz) – Xodo und Acrobat spielen sie ab; die App listet sie auch unter „Anhänge“."))
        Tool.ATTACH -> Info(
            tr("Anhang: eine beliebige Datei (PDF, Bild, Audio …) als Büroklammer auf der Seite einbetten."),
            tr("Stelle antippen und die Datei wählen. Antippen der Büroklammer: Öffnen bzw. Abspielen, Exportieren, Stil, Löschen. Alle Anhänge stehen auch im Reiter „Anhänge“."),
            listOf(FARBE, DECKKRAFT, VOREINST))
        Tool.AUDIO_BTN -> Info(
            tr("Audio-Button: eine Schaltfläche (▶ mit Beschriftung), die beim Antippen ein Audio abspielt – einen Audio-Anhang dieser PDF oder eine Audiodatei vom Gerät."),
            tr("Stelle antippen oder Rahmen aufziehen, dann das Audio wählen. Antippen des Buttons spielt ab (nochmals antippen hält an). Lange drücken wählt ihn aus: verschieben, Größe am Rand ändern, „Audio wählen“, „Beschriftung“, Stil, Löschen."),
            listOf(FARBE, VOREINST), tr("In der PDF ein Link mit Schaltflächen-Darstellung; eine Datei vom Gerät wird am Button eingebettet (steht dann auch unter „Anhänge“). Andere Apps zeigen den Button, spielen aber nichts ab."))
        Tool.SELECT -> Info(tr("Auswählen."), tr("Anmerkung antippen."), emptyList())
    }

    /** Wo das Werkzeug arbeitet und in welchen Leisten es steht. */
    fun where(ctx: android.content.Context, t: Tool): String {
        val mode = if (t.pageOnly) tr("Nur in der Seitenansicht – im Lesemodus wechselt Antippen dorthin.") else tr("Im Lesemodus und in der Seitenansicht.")
        val bars = Toolbars.all(ctx).filter { it.builtin && it.name != "Alle" && t in it.tools }.map { tr(it.name) }
        return mode + if (bars.isEmpty()) "" else tr("\nLeisten: {1}, Alle.", bars.joinToString(", "))
    }

    // ------------------------------------------------------------------ Blätter

    var last: BottomSheetDialog? = null
        private set
    var lastTool: Tool? = null
        private set

    private const val SHEET = 0xFF2C2B30.toInt()

    private fun sheet(a: ReaderActivity, content: View): BottomSheetDialog {
        last?.dismiss()
        val sh = BottomSheetDialog(a)
        sh.setContentView(ScrollView(a).apply { addView(content); setBackgroundColor(SHEET); isVerticalScrollBarEnabled = false })
        sh.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
        sh.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sh.behavior.skipCollapsed = true
        // V38 (PDF 4): Scrollen darf das Blatt nicht mitziehen und schließen – geschlossen wird mit Zurück
        sh.behavior.isDraggable = false
        sh.setOnDismissListener { if (last === sh) last = null }
        last = sh
        sh.show()
        return sh
    }

    private fun dp(a: ReaderActivity, v: Float) = (v * a.resources.displayMetrics.density).toInt()

    private fun para(a: ReaderActivity, s: CharSequence, size: Float = 15.5f, color: Int = Xo.TEXT, top: Float = 4f) =
        Xo.text(a, s, size, color, medium = false, lines = 0).apply {
            setLineSpacing(0f, 1.15f); setPadding(dp(a, 20f), dp(a, top), dp(a, 20f), dp(a, 2f))
        }

    private fun heading(a: ReaderActivity, s: String) = Xo.text(a, s, 13.5f, Xo.ACCENT).apply {
        letterSpacing = 0.06f; setPadding(dp(a, 20f), dp(a, 16f), dp(a, 20f), dp(a, 2f))
    }

    private fun glyph(a: ReaderActivity, t: Tool, sizeDp: Float) = View(a).apply {
        background = ToolGlyph(t, a.styles.get(t).color, Xo.TEXT, a)
        layoutParams = LinearLayout.LayoutParams(dp(a, sizeDp), dp(a, sizeDp))
    }

    /** Info-Blatt zu einem Werkzeug. */
    fun show(a: ReaderActivity, t: Tool): BottomSheetDialog {
        val inf = info(t)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(a, 8f), 0, dp(a, 24f)) }
        col.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(a, 20f), dp(a, 12f), dp(a, 8f), dp(a, 4f))
            addView(FrameLayoutBox(a).apply { addView(glyph(a, t, 30f)) })
            addView(Xo.text(a, t.label, 20f, lines = 0).apply { setPadding(dp(a, 14f), 0, 0, 0); contentDescription = tr("Werkzeug {1}", t.label) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        col.addView(para(a, inf.what, 16.5f, top = 8f))
        col.addView(heading(a, tr("SO GEHT'S")))
        col.addView(para(a, inf.how))
        col.addView(heading(a, tr("EINSTELLUNGEN")))
        if (inf.settings.isEmpty()) col.addView(para(a, tr("Keine eigenen Stil-Einstellungen."), color = Xo.TEXT2))
        else {
            for (s in inf.settings) col.addView(para(a, "•  $s"))
            if (a.dialogs.hasToolStyle(t)) col.addView(para(a, tr("Stil öffnen: in einer Leiste lange auf das Symbol drücken."), 14f, Xo.TEXT2, 8f))
        }
        inf.tip?.let { col.addView(heading(a, tr("TIPP"))); col.addView(para(a, it)) }
        col.addView(heading(a, tr("WO")))
        col.addView(para(a, where(a, t), 14.5f, Xo.TEXT2))
        col.addView(Xo.text(a, tr("Alle Werkzeuge im Überblick ›"), 15f, Xo.ACCENT).apply {
            setPadding(dp(a, 20f), dp(a, 18f), dp(a, 20f), dp(a, 6f)); background = Xo.ripple(a)
            setOnClickListener { overview(a) }
        })
        lastTool = t
        a.prefs.sp.edit().putString("explain_last", t.name).apply()
        return sheet(a, col)
    }

    /**
     * V38 (PDF 4): Werkzeuge nach den Leisten gruppiert – je Leiste eine Überschrift und ihre Werkzeuge in der
     * Reihenfolge der Leiste; Werkzeuge in keiner Leiste unter „Weitere“.
     */
    fun groups(ctx: android.content.Context): List<Pair<String, List<Tool>>> {
        val bars = Toolbars.all(ctx).filter { it.builtin && it.name != Toolbars.FAVORITES && it.name != "Alle" }
            .map { b -> b.name to b.tools.filter { it in tools() } }.filter { it.second.isNotEmpty() }
        val rest = tools().filter { t -> bars.none { t in it.second } }
        return if (rest.isEmpty()) bars else bars + (tr("Weitere") to rest)
    }

    /** Überblick: alle Werkzeuge mit Symbol, Name und Kurzbeschreibung, nach Leisten gruppiert. */
    fun overview(a: ReaderActivity): BottomSheetDialog {
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(a, 8f), 0, dp(a, 24f)) }
        col.addView(Xo.text(a, tr("Werkzeuge im Überblick"), 20f).apply { setPadding(dp(a, 20f), dp(a, 16f), dp(a, 20f), dp(a, 4f)) })
        col.addView(para(a, tr("Antippen zeigt Bedienung und Einstellungen des Werkzeugs. Schließen mit Zurück."), 14f, Xo.TEXT2))
        for ((bar, list) in groups(a)) {
            col.addView(Xo.text(a, tr(bar), 17f, Xo.ACCENT).apply {
                setPadding(dp(a, 20f), dp(a, 22f), dp(a, 20f), dp(a, 4f)); tag = "group"; contentDescription = tr("Gruppe {1}", tr(bar))
            })
            for (t in list) addRow(a, col, t)
        }
        lastTool = null
        return sheet(a, col)
    }

    private fun addRow(a: ReaderActivity, col: LinearLayout, t: Tool) {
        col.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(a, 20f), dp(a, 10f), dp(a, 16f), dp(a, 10f)); background = Xo.ripple(a)
            addView(glyph(a, t, 26f))
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(a, 16f), 0, 0, 0)
                addView(Xo.text(a, t.label, 16f, lines = 0))
                addView(Xo.text(a, info(t).what, 13.5f, Xo.TEXT2, medium = false, lines = 0))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            contentDescription = t.label
            setOnClickListener { show(a, t) }
        })
    }

    /** Werkzeuge der Leiste „Erklärung“ (alle außer dem internen „Auswählen“). */
    fun tools() = Tool.entries.filter { it != Tool.SELECT && Modules.visible(it) }

    /** Rahmen um das große Symbol im Kopf. */
    private class FrameLayoutBox(a: ReaderActivity) : android.widget.FrameLayout(a) {
        init {
            val d = a.resources.displayMetrics.density
            background = GradientDrawable().apply { setColor(Xo.SEL); cornerRadius = 10 * d }
            val p = (9 * d).toInt(); setPadding(p, p, p, p)
        }
    }

    /** Ein kleines Info-Symbol für die Leiste (Überblick). */
    fun infoIcon(a: ReaderActivity) = LineIcon(a, Ic.INFO, Xo.ACCENT)
}
