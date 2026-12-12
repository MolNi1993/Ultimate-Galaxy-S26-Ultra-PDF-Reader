"""usage: assemble.py <project root> <work dir> <lang>
Merges <work>/tr/<lang>/out_*.tsv into all.json and writes assets/i18n/<lang>.txt (aligned with keys.txt)."""
import sys, os, json, glob
ROOT, OUT, LANG = sys.argv[1:4]
d = os.path.join(OUT, 'tr', LANG)
src = {str(e['id']): e for e in json.load(open(os.path.join(OUT, 'source.json'), encoding='utf-8'))}
p = os.path.join(d, 'all.json')
allt = json.load(open(p, encoding='utf-8')) if os.path.exists(p) else {}
def unesc(s):
    o = []; i = 0
    while i < len(s):
        if s[i] == '\\' and i + 1 < len(s):
            o.append({'n': '\n', 't': '\t', '\\': '\\'}.get(s[i + 1], s[i:i + 2])); i += 2
        else: o.append(s[i]); i += 1
    return ''.join(o)
for f in ([] if '--write-only' in sys.argv else sorted(glob.glob(os.path.join(d, 'out_*.tsv')))):
    for ln in open(f, encoding='utf-8').read().split('\n'):
        if not ln.strip(): continue
        a = ln.split('\t')
        if len(a) != 2 or a[0] not in src: continue
        allt[a[0]] = dict(t=unesc(a[1]), de=src[a[0]]['de'])
fx = os.path.join(OUT, 'fixes', LANG + '.tsv')
if os.path.exists(fx) and '--write-only' not in sys.argv:
    for ln in open(fx, encoding='utf-8').read().split('\n'):
        if not ln.strip() or ln.startswith('#'): continue
        a = ln.split('\t')
        if len(a) == 2 and a[0] in src: allt[a[0]] = dict(t=unesc(a[1]), de=src[a[0]]['de'])
json.dump(allt, open(p, 'w', encoding='utf-8'), ensure_ascii=False, indent=0)
keys = json.load(open(os.path.join(OUT, 'keys.json'), encoding='utf-8'))
def esc(s): return s.replace('\\', '\\\\').replace('\n', '\\n').replace('\t', '\\t')
miss = 0; stale = 0
with open(os.path.join(ROOT, 'app/src/main/assets/i18n', LANG + '.txt'), 'w', encoding='utf-8') as f:
    for e in keys:
        t = allt.get(str(e['id']))
        if e['dead']: f.write('\n'); continue
        if t is None: miss += 1; f.write('\n'); continue
        if t['de'] != src[str(e['id'])]['de']: stale += 1
        f.write(esc(t['t']) + '\n')
print(LANG, 'translated', len(allt), 'missing', miss, 'stale', stale)
