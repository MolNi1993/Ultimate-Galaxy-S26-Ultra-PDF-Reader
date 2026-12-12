"""usage: mkchunks.py <work dir> <lang> <n chunks> [--ref en] [--only-missing]
Writes <work>/tr/<lang>/src_NN.tsv with lines: id<TAB>context<TAB>german[<TAB>english reference]"""
import sys, os, json
OUT, LANG, N = sys.argv[1], sys.argv[2], int(sys.argv[3])
ref = None
if '--ref' in sys.argv:
    r = sys.argv[sys.argv.index('--ref') + 1]
    ref = json.load(open(os.path.join(OUT, 'tr', r, 'all.json'), encoding='utf-8'))
src = [e for e in json.load(open(os.path.join(OUT, 'source.json'), encoding='utf-8')) if not e['dead']]
keys = {e['id']: e for e in json.load(open(os.path.join(OUT, 'keys.json'), encoding='utf-8'))}
d = os.path.join(OUT, 'tr', LANG)
os.makedirs(d, exist_ok=True)
done = {}
p = os.path.join(d, 'all.json')
if os.path.exists(p):
    done = json.load(open(p, encoding='utf-8'))
if '--only-missing' in sys.argv:
    src = [e for e in src if str(e['id']) not in done or done[str(e['id'])].get('de') != e['de']]
def esc(s): return s.replace('\\', '\\\\').replace('\n', '\\n').replace('\t', '\\t')
def ctx(e):
    k = keys[e['id']]
    c = ','.join(sorted(set(s.split('/')[-1].replace('.kt', '').replace('.xml', '') for s in k['src'])))[:40]
    return c + (' [PDF]' if e['pdf'] else '')
size = (len(src) + N - 1) // N if src else 0
start = int(sys.argv[sys.argv.index('--start') + 1]) if '--start' in sys.argv else 1
for i in range(N):
    part = src[i * size:(i + 1) * size]
    if not part: continue
    with open(os.path.join(d, 'src_%02d.tsv' % (start + i)), 'w', encoding='utf-8') as f:
        for e in part:
            row = [str(e['id']), ctx(e), esc(e['de'])]
            if ref is not None:
                row.append(esc(ref.get(str(e['id']), {}).get('t', '')))
            f.write('\t'.join(row) + '\n')
print(LANG, 'strings', len(src), 'chunks', N, 'size', size)
