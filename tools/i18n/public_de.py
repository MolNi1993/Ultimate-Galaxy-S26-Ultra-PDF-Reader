"""Public-edition German wording: clearer names for specialised functions, neutral wording (stylus instead of S-Pen,
no references to other products). Produces the source texts for translators and assets/i18n/de_public.txt.

usage: public_de.py <project root> <work dir>
"""
import sys, os, re, json

ROOT, OUT = sys.argv[1], sys.argv[2]
keys = json.load(open(os.path.join(OUT, 'keys.json'), encoding='utf-8'))

# whole-string overrides (private German text -> public German text)
EXACT = {
    'GPT': 'KI-App',
    'Nach links': 'Links drehen',
    'Nach rechts': 'Rechts drehen',
    'Spoiler': 'Verdeckte Lösung (Spoiler)',
    'Vokabel': 'Grundform',
    'Vokabel-Textmarker (V): Anmerkung = Grundform als Vokabel': 'Vokabel-Textmarker: Notiz = Grundform des Wortes (Französisch)',
    'Original-Textmarker (O): Anmerkung = markierter Text 1 zu 1': 'Zitat-Textmarker: Notiz = markierter Text, unverändert',
    'Ausdruck-Textmarker (A): Anmerkung = markierter Text 1 zu 1': 'Redewendungs-Textmarker: Notiz = markierter Text, eigene Farbe',
    'Vokabel-Textmarker (V): die Anmerkung wird die Grundform des markierten Wortes (s\'étale → s\'étaler). Original-Textmarker (O): die Anmerkung ist der markierte Text 1 zu 1. Ausdruck-Textmarker (A): wie O, eigene Farbe für Ausdrücke. Jedes Werkzeug hat eine feste Farbe, die nur hier geändert wird.':
        'Drei Textmarker zum Sprachenlernen. Vokabel-Textmarker: Die Notiz wird die Grundform des markierten Wortes (Französisch, z. B. s\'étale → s\'étaler). Zitat-Textmarker: Die Notiz ist der markierte Text, unverändert. Redewendungs-Textmarker: wie der Zitat-Textmarker, mit eigener Farbe für Redewendungen. Jedes Werkzeug hat eine feste Farbe, die nur hier geändert wird.',
    'Textmarker für Ausdrücke: Die Anmerkung ist – wie beim Original-Textmarker – der markierte Text 1 zu 1; die eigene Farbe unterscheidet Ausdrücke bei der Weiterverarbeitung.':
        'Textmarker für Redewendungen: Die Notiz ist – wie beim Zitat-Textmarker – der markierte Text, unverändert; die eigene Farbe unterscheidet Redewendungen von einzelnen Wörtern.',
    'Textmarker, dessen Anmerkung der markierte Text 1 zu 1 ist.': 'Textmarker, der den markierten Text unverändert in die Notiz schreibt.',
    'Als Anmerkung (Original = Übersetzung)': 'Als Notiz (Original = Übersetzung)',
    'Als Vokabel: Grundform des Wortes (wie „Zu Vokabel umwandeln“)': 'Grundform des Wortes (wie „Notiz in Grundform umwandeln“)',
    'Version {1} ({2}) · arbeitet offline (Internet nur für „Übersetzen“, Wiktionary und den KI-Assistenten) · liest PDF und DjVu · Markierungen als PDF-Anmerkungen (Highlight/Underline/StrikeOut) mit Notiz = markierter Text, wie Xodo. Markiermodus Anfasser oder Strich.':
        'Version {1} ({2}) · arbeitet offline (Internet nur für „Übersetzen“, Wiktionary und den KI-Assistenten) · liest PDF und DjVu · Markierungen sind echte PDF-Anmerkungen (Highlight/Underline/StrikeOut) mit Notiz = markierter Text und in anderen PDF-Programmen sichtbar. Markiermodus Anfasser oder Strich.',
    'Wie „Text einfügen“, aber immer direkt auf der Seite – ohne Eingabekarte (wie Xodo).': 'Wie „Text einfügen“, aber immer direkt auf der Seite – ohne Eingabekarte.',
    'Legt ein ausfüllbares Formular-Textfeld (AcroForm) an – wie „Textfeld“ in Xodo, ausfüllbar auch in anderen Programmen.': 'Legt ein ausfüllbares Formular-Textfeld (AcroForm) an – ausfüllbar auch in anderen Programmen.',
    'In der PDF als Ton-Anmerkung (16 Bit, 22,05 kHz) – Xodo und Acrobat spielen sie ab; die App listet sie auch unter „Anhänge“.': 'In der PDF als Ton-Anmerkung (16 Bit, 22,05 kHz) – andere PDF-Programme wie Acrobat spielen sie ab; die App listet sie auch unter „Anhänge“.',
    'Gelb (wie Xodo)': 'Gelb (klassisch)',
    'Wie Xodo: der Text der Markierung steht automatisch in der Notiz der Anmerkung.': 'Der Text der Markierung steht automatisch in der Notiz der Anmerkung.',
    'Der S-Pen markiert/zeichnet ohne Gedrückthalten – anders als bei Xodo auch im Lesemodus. Der Finger scrollt und zoomt.': 'Der Stift markiert und zeichnet ohne Gedrückthalten – auch im Lesemodus. Der Finger scrollt und zoomt.',
    'Kurz drücken, während der Stift über dem Bildschirm schwebt. Öffnet sich stattdessen Samsungs Air Command, in den Samsung-Einstellungen unter S Pen das Öffnen von Air Command per Taste ausschalten.':
        'Kurz drücken, während der Stift über dem Bildschirm schwebt. Öffnet sich auf Samsung-Geräten stattdessen Air Command, in den Samsung-Einstellungen unter „S Pen“ das Öffnen von Air Command per Taste ausschalten.',
    'Erteilt – „Öffnen mit“ aus „Eigene Dateien“ speichert direkt in die Datei; Export „neben der Original-PDF“ möglich.': 'Erteilt – „Öffnen mit“ aus dem Dateimanager speichert direkt in die Datei; Export „neben der Original-PDF“ möglich.',
    'Noch keine Anmerkungen.\n\nZiehe den S-Pen über den Text, um ihn zu markieren.': 'Noch keine Anmerkungen.\n\nZiehe den Stift über den Text, um ihn zu markieren – oder drücke mit dem Finger lange auf ein Wort.',
}

CONTEXT_NOTES = {'Werkzeug/Stift': 'Name des Zeichenwerkzeugs: pen (drawing tool), not the stylus device', 'Werkzeug/Punkt': 'Name des Werkzeugs, das einen Punkt ● setzt: dot (fill mark)'}

# term substitutions, applied in order to every string that has no exact override
TERMS = [
    ('(Nach links, Nach rechts, Löschen)', '(Links drehen, Rechts drehen, Löschen)'),
    ('Zu KI mit Übersetzungsbefehl', 'An KI-App senden (mit Auftrag)'),
    ('Mit KI teilen', 'An KI-App senden (ohne Auftrag)'),
    ('Nur KI-Vorlagetext kopieren', 'Nur KI-Auftrag kopieren'),
    ('KI-Vorlagetext', 'KI-Auftrag'),
    ('Kein Vorlagetext festgelegt', 'Kein Auftragstext festgelegt'),
    ('Vokabel-, Original- und Ausdruck-Textmarker sowie Kästchen', 'Textmarker für Vokabeln, Zitate und Redewendungen sowie Kästchen'),
    ('Vokabel-, Original- und Ausdruck-Textmarker, „Zu Vokabel umwandeln“', 'Textmarker für Vokabeln, Zitate und Redewendungen, „Notiz in Grundform umwandeln“'),
    ('Vokabel-, Original- und Ausdruck-Textmarker', 'Sprachlern-Textmarker (Vokabel, Zitat, Redewendung)'),
    ('Vokabel- und Original-Textmarker', 'Sprachlern-Textmarker (Vokabel, Zitat, Redewendung)'),
    ('Farbe des Vokabel-Textmarkers (V)', 'Farbe des Vokabel-Textmarkers'),
    ('Farbe des Original-Textmarkers (O)', 'Farbe des Zitat-Textmarkers'),
    ('Farbe des Ausdruck-Textmarkers (A)', 'Farbe des Redewendungs-Textmarkers'),
    ('Vokabel-Textmarker (V)', 'Vokabel-Textmarker'),
    ('Original-Textmarker (O)', 'Zitat-Textmarker'),
    ('Ausdruck-Textmarker (A)', 'Redewendungs-Textmarker'),
    ('Original-Textmarker', 'Zitat-Textmarker'),
    ('Ausdruck-Textmarker', 'Redewendungs-Textmarker'),
    ('Zu Vokabel umwandeln', 'Notiz in Grundform umwandeln'),
    ('In Originaltext umwandeln', 'Notiz in markierten Text umwandeln'),
    ('eine V-Markierung', 'eine Vokabel-Markierung'),
    ('eine O-Markierung', 'eine Zitat-Markierung'),
    ('Textmarker für Vokabeln: Die Anmerkung der Markierung ist', 'Textmarker für Vokabeln (Französisch): Die Notiz der Markierung ist'),
    ('über den Ausdruck ziehen', 'über die Redewendung ziehen'),
    ('als Anmerkung gespeichert', 'als Notiz gespeichert'),
    ('Anmerkung der übrigen Textwerkzeuge', 'Notiz der übrigen Textwerkzeuge'),
    ('Lösung (Spoiler)', 'Verdeckte Lösung'),
    ('beim Antippen des Spoilers', 'beim Antippen des Kästchens'),
    ('Spoiler: Kästchen aufziehen', 'Verdeckte Lösung: Kästchen aufziehen'),
    ('Spoiler bearbeiten', 'Verdeckte Lösung bearbeiten'),
    ('In der PDF ist der Spoiler ein Rechteck', 'In der PDF ist die verdeckte Lösung ein Rechteck'),
    (' in {1} Artikeln', ' in {1} Abschnitten'),
    (' aus {1} Artikeln', ' aus {1} Abschnitten'),
    ('Stattdessen im Artikelformat exportieren', 'Stattdessen nach Abschnitten gegliedert exportieren'),
    ('Nach Artikeln gliedern', 'Nach Abschnitten gliedern'),
    ('Jeder Artikel auf neuer Seite', 'Jeder Abschnitt auf neuer Seite'),
    ('das Werkzeug „Spoiler“', 'das Werkzeug „Verdeckte Lösung (Spoiler)“'),
    ('die Taste „GPT“', 'die Taste „KI-App“'),
    ('Vokabel-, Original- und Ausdruck-Textmarker sowie Kästchen', 'Textmarker für Vokabeln, Zitate und Redewendungen sowie Kästchen'),
    # stylus
    ('S-Pen-Taste', 'Stifttaste'),
    ('des S-Pens', 'des Stifts'),
    ('S-Pens', 'Stifts'),
    ('S-Pen', 'Stift'),
]


NOTES = {
    'Übersetze die Anmerkungen in dieser PDF ins Deutsche und gib mir das Ergebnis zurück.': 'default prompt for an AI app. Replace "ins Deutsche" by the name of YOUR target language (e.g. "into English" in the English version)',
    'Hier ist eine Übersicht meiner Anmerkungen als PDF. Fasse die wichtigsten Punkte zusammen und ordne sie nach Themen.': 'default prompt that the user sends to an AI app together with a PDF',
    'Los geht\'s': 'button that closes the introduction and starts the app: "Get started"',
    'Weiter': 'button: next page',
}


def public(k):
    if k in NOTES:
        return public_plain(k) + '   ⟦' + NOTES[k] + '⟧'
    return public_plain(k)


def public_plain(k):
    if '\x1f' in k:
        c, t = k.split('\x1f', 1)
        return public_plain(t) + '   ⟦' + CONTEXT_NOTES.get(c + '/' + t, c) + '⟧'
    if k in EXACT:
        return EXACT[k]
    s = k
    for a, b in TERMS:
        s = s.replace(a, b)
    return s


def file_escape(s):
    return s.replace('\\', '\\\\').replace('\n', '\\n').replace('\t', '\\t')


missing = [k for k in EXACT if not any(e['key'] == k for e in keys)]
if missing:
    print('WARN exact overrides without key:', [m[:50] for m in missing])
src = []
lines = []
n = 0
for e in keys:
    p = public(e['key'])
    ctxkey = '\x1f' in e['key'] or e['key'] in NOTES
    if p != e['key'] and not ctxkey:
        n += 1
    src.append(dict(id=e['id'], de=p, pdf=e['pdf'], dead=e['dead'], changed=p != e['key']))
    lines.append(file_escape(p) if p != e['key'] and not ctxkey else '')
json.dump(src, open(os.path.join(OUT, 'source.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=0)
open(os.path.join(ROOT, 'app/src/main/assets/i18n/de_public.txt'), 'w', encoding='utf-8').write('\n'.join(lines) + '\n')
print('public overrides:', n, 'of', len(keys))
if '--show' in sys.argv:
    for e, s in zip(keys, src):
        if s['changed']:
            print('%d | %s\n      -> %s' % (e['id'], e['key'].replace('\n', '⏎')[:150], s['de'].replace('\n', '⏎')[:170]))
