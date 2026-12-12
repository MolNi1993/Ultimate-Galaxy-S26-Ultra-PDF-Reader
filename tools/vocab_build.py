# V27: erzeugt app/src/main/assets/vocab/fr_lemmas.tsv (Form\tGrundform1|Grundform2, nach UTF-8-Bytes sortiert).
# Quellen: lemmatization-fr.txt aus https://github.com/michmech/lemmatization-lists (ODbL) als /tmp/v27/lem/fr.tsv
# (BOM und CR entfernt) und das französische Wörterbuch von simplemma 2.0.0 (pip install simplemma, MIT).
# Aufruf: python3 vocab_build.py fr_lemmas.tsv
import sys, unicodedata
from simplemma.strategies.dictionaries.dictionary_factory import _load_dictionary_from_disk
sm = _load_dictionary_from_disk('fr')
print('simplemma fr', len(sm), file=sys.stderr)
cand = {}
def add(form, lemma):
    form = unicodedata.normalize('NFC', form.strip()); lemma = unicodedata.normalize('NFC', lemma.strip())
    if not form or not lemma or '\t' in form or '|' in lemma: return
    l = cand.setdefault(form, [])
    if lemma not in l: l.append(lemma)
# 1) michmech (ODbL): lemma \t form
for line in open('/tmp/v27/lem/fr.tsv', encoding='utf-8'):
    p = line.rstrip('\n').split('\t')
    if len(p) == 2: add(p[1], p[0])
n1 = len(cand)
# 2) simplemma (MIT)
for k, v in sm.items():
    add(k.decode('utf-8'), v.decode('utf-8'))
print('forms', n1, '->', len(cand), file=sys.stderr)
# 3) jede Grundform verweist (zuletzt) auch auf sich selbst: „été“ → être|été
lemmas = {l for ls in cand.values() for l in ls}
for l in lemmas:
    ls = cand.setdefault(l, [])
    if l not in ls: ls.append(l)
print('mit Grundformen', len(cand), file=sys.stderr)
rows = sorted(((f.encode('utf-8'), '|'.join(l).encode('utf-8')) for f, l in cand.items()), key=lambda r: r[0])
with open(sys.argv[1], 'wb') as o:
    for f, l in rows: o.write(f + b'\t' + l + b'\n')
