from pathlib import Path
from io import BytesIO
import sys

import fitz
from PIL import Image, ImageDraw, ImageFont
from pypdf import PdfReader, PdfWriter
from reportlab.pdfgen import canvas

out = Path(sys.argv[1])
out.mkdir(parents=True, exist_ok=True)
text = fitz.open()
for i in range(8):
    page = text.new_page(width=612 if i != 4 else 792, height=792 if i != 4 else 612)
    page.insert_text((60, 64), f"QA-INDEX-{i + 1:02d}", fontsize=24)
    page.insert_text((60, 125), "Angefuehrt wurde dieses Beispiel. Hier ist der zweite Satz.", fontsize=14)
    page.insert_text((60, 161), "Café, Grüße und Überprüfung. Eindeutiges Suchwort: PAPIERFALTER.", fontsize=13)
    page.insert_text((60, 200), "In dieser Zeile beginnt ein neuer Absatz.", fontsize=14)
    if i == 1:
        page.set_rotation(90)
    if i == 3:
        page.set_cropbox(fitz.Rect(20, 20, 585, 763))
text.set_toc([[1, "Kapitel Eins", 1], [2, "Abschnitt Eins", 2], [1, "Kapitel Zwei", 5]])
text.set_page_labels([{"startpage": 0, "style": "r", "prefix": "V-", "firstpagenum": 1},
                      {"startpage": 2, "style": "D", "prefix": "", "firstpagenum": 1}])
text.save(out / "reader.pdf")
page = text[0]
for word, author, rgb in [("Beispiel", "Autor A", (1, 1, 0)), ("zweite", "Autor B", (0, 1, 0))]:
    annot = page.add_highlight_annot(page.search_for(word))
    annot.set_info(title=author, content=f"Notiz: {word}")
    annot.set_colors(stroke=rgb)
    annot.update()
page.add_text_annot((160, 300), "Hinweis zur Testdatei")
text.save(out / "annotations.pdf")
text.close()

layers = fitz.open()
page = layers.new_page()
one = layers.add_ocg("Ebene sichtbar", on=True)
two = layers.add_ocg("Ebene ausgeblendet", on=False)
page.insert_text((70, 100), "OCG-ON", fontsize=22, oc=one)
page.insert_text((70, 150), "OCG-OFF", fontsize=22, oc=two)
layers.save(out / "layers.pdf")

picture = Image.new("RGB", (1200, 900), "white")
draw = ImageDraw.Draw(picture)
font = ImageFont.load_default(size=46)
draw.text((95, 150), "TESTZEILE EINS - SCAN OHNE TEXTEBENE", font=font, fill="black")
draw.text((95, 260), "TESTZEILE ZWEI - UNTERER ABSATZ", font=font, fill="black")
draw.rectangle((130, 520, 390, 610), fill=(242, 21, 108))
draw.rectangle((450, 520, 715, 610), fill=(44, 164, 220))
picture.save(out / "image.png")
scan = fitz.open()
page = scan.new_page(width=612, height=792)
page.insert_image(fitz.Rect(60, 80, 552, 460), filename=str(out / "image.png"))
scan.save(out / "scan.pdf")
redaction = fitz.open()
page = redaction.new_page()
page.insert_text((60, 104), "QA_PRIVATE_TOKEN_A91", fontsize=22)
page.insert_text((60, 140), "QA_PUBLIC_TEXT", fontsize=22)
page.insert_image(fitz.Rect(60, 200, 540, 560), filename=str(out / "image.png"))
page.draw_rect(fitz.Rect(70, 570, 185, 620), color=None, fill=(1, 0, 1))
page.insert_text((65, 675), "QA_VIEWER_ROUND_TRIP", fontsize=13)
redaction.save(out / "redaction.pdf")

buf = BytesIO()
c = canvas.Canvas(buf)
for y, label in [(732, "Name"), (671, "Zusage"), (610, "Auswahl"), (520, "Sprache")]:
    c.drawString(60, y, label)
a = c.acroForm
a.textfield(name="name", x=185, y=716, width=245, height=27)
a.checkbox(name="consent", x=185, y=660, size=18)
a.radio(name="choice", value="A", selected=True, x=185, y=595, size=18)
a.radio(name="choice", value="B", selected=False, x=240, y=595, size=18)
a.choice(name="language", options=["Deutsch", "Français", "English"], value="Deutsch", x=185, y=505, width=170, height=26, fieldFlags="combo")
c.showPage()
c.save()
assert set(PdfReader(buf).get_fields()) == {"name", "consent", "choice", "language"}
(out / "forms.pdf").write_bytes(buf.getvalue())

writer = PdfWriter(clone_from=out / "reader.pdf")
writer.encrypt("qa-pass")
writer.write(out / "locked.pdf")
(out / "invalid.pdf").write_text("Invalid test file, intentionally.")
large = fitz.open()
for i in range(160):
    p = large.new_page()
    p.insert_textbox(fitz.Rect(56, 60, 535, 745),
                     f"Lasttest Seite {i+1:04d}\n\n" + "\n\n".join(
                         f"Absatz {n:02d} der Seite {i+1:04d}. Die PDF bleibt bewusst klein, hat aber viele Seiten und Textkoordinaten."
                         for n in range(10)), fontsize=11)
large.save(out / "large.pdf", deflate=True)
