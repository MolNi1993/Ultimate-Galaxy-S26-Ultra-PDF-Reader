from pathlib import Path
import json
import subprocess
import sys

import fitz
from pypdf import PdfReader

folder = Path(sys.argv[1])
evidence = {}
for name in ("audit-forms-saved.pdf","audit-forms-flattened.pdf","v4_geschwaerzt.pdf",
             "v3_gespeichert.pdf","v3_reduziert.pdf","audit-layers.pdf","v4_organisiert.pdf","export.pdf"):
    path = folder / name
    rd = PdfReader(path)
    with fitz.open(path) as doc:
        views = [p.get_pixmap(matrix=fitz.Matrix(0.4, 0.4)) for p in list(doc)[:2]]
        text = "\n".join(p.get_text() for p in doc)
    poppler = subprocess.run(["pdftotext",str(path),"-"],text=True,capture_output=True,check=True).stdout
    widgets = sum(1 for p in rd.pages for a in p.get("/Annots",[]) if a.get_object().get("/Subtype") == "/Widget")
    values = {k:str(v.get("/V")) for k,v in (rd.get_fields() or {}).items()}
    entry = {"Seiten":len(rd.pages),"Widgets":widgets,"Felder":values,
        "Anmerkungen":sum(len(p.get("/Annots",[])) for p in rd.pages),
        "Rendergroessen":[(p.width,p.height) for p in views],
        "Textlaenge_PyMuPDF":len(text),"Textlaenge_Poppler":len(poppler)}
    if name == "audit-forms-saved.pdf":
        assert widgets == 5 and values == {"name":"Test Müller","consent":"/Yes","choice":"/B","language":"Français"}
    if name == "audit-forms-flattened.pdf":
        assert widgets == 0 and values == {} and "Test Müller" in text and "Français" in poppler
    if name == "v4_geschwaerzt.pdf":
        assert "GEHEIM" not in text.upper() and "GEHEIM" not in poppler.upper()
        assert "Zweite Zeile" in text and "XXX" in poppler
    evidence[name] = entry
assert evidence["v3_reduziert.pdf"]["Anmerkungen"] < evidence["v3_gespeichert.pdf"]["Anmerkungen"]
print(json.dumps(evidence, ensure_ascii=False, indent=2))
