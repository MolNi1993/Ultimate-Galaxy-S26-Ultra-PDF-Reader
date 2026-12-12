"""Cross-reference consistency: quoted names inside explanations must equal the translation of the referenced item.
usage: xref.py <work dir> <lang> [--fix]"""
import sys, os, re, json
OUT, LANG = sys.argv[1], sys.argv[2]
FIX = '--fix' in sys.argv
src = {str(e['id']): e for e in json.load(open(os.path.join(OUT, 'source.json'), encoding='utf-8')) if not e['dead']}
p = os.path.join(OUT, 'tr', LANG, 'all.json')
tr = json.load(open(p, encoding='utf-8'))
by_de = {}
for i, e in src.items():
    if i in tr: by_de.setdefault(e['de'], tr[i]['t'])
QUOTES = {'en': '“”', 'es': '“”', 'pt': '“”', 'zh': '“”', 'hi': '“”', 'bn': '“”', 'ur': '“”', 'fr': '«»', 'ru': '«»', 'ar': '«»'}
o, c = QUOTES[LANG]
rx_de = re.compile(r'„([^„“]+)“')
rx_t = re.compile(re.escape(o) + r'[\s  ]?([^' + o + c + r']+?)[\s  ]?' + re.escape(c))
bad = 0; fixed = 0; cnt_mismatch = 0
for i, e in src.items():
    if i not in tr: continue
    refs = rx_de.findall(e['de'])
    if not refs: continue
    t = tr[i]['t']
    segs = list(rx_t.finditer(t))
    if len(segs) != len(refs):
        cnt_mismatch += 1
        if '-v' in sys.argv: print('COUNT', i, len(refs), len(segs), t[:100])
        continue
    new = t
    for m, r in sorted(zip(segs, refs), key=lambda x: -x[0].start()):
        want = by_de.get(r)
        if want is None:
            # reference with trailing ellipsis or different case
            want = by_de.get(r + ' …') or by_de.get(r.rstrip(' …'))
            if want is None: continue
            want = want.rstrip(' …') if not r.endswith('…') else want
        if m.group(1) != want:
            bad += 1
            if '-v' in sys.argv: print('REF %s: %s  ->  %s' % (i, m.group(1), want))
            if FIX:
                new = new[:m.start(1)] + want + new[m.end(1):]; fixed += 1
    if FIX and new != t: tr[i]['t'] = new
if FIX: json.dump(tr, open(p, 'w', encoding='utf-8'), ensure_ascii=False, indent=0)
print(LANG, 'reference mismatches', bad, 'fixed', fixed, 'quote-count mismatches', cnt_mismatch)
