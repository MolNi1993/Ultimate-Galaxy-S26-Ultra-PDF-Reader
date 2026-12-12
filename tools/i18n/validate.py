"""usage: validate.py <src_NN.tsv> <out_NN.tsv>   -> prints problems; exit code 1 if any hard error."""
import sys, re
src = {}
for ln in open(sys.argv[1], encoding='utf-8').read().split('\n'):
    if not ln: continue
    p = ln.split('\t')
    src[p[0]] = p[2]
out = {}
errs = []; warns = []
try:
    lines = open(sys.argv[2], encoding='utf-8').read().split('\n')
except FileNotFoundError:
    print('ERROR: output file missing'); sys.exit(1)
for n, ln in enumerate(lines, 1):
    if not ln.strip(): continue
    p = ln.split('\t')
    if len(p) != 2:
        errs.append('line %d: expected exactly "id<TAB>translation" (found %d tab-separated fields)' % (n, len(p))); continue
    if p[0] in out: errs.append('id %s: duplicate' % p[0])
    out[p[0]] = p[1]
PH = re.compile(r'\{\d\}|\{[a-z][a-z0-9]*\}|%(?:\d+\$)?[-+0,#]*\d*(?:\.\d+)?[sdfx]')
def toks(s): return sorted(PH.findall(s))
for i, s in src.items():
    if i not in out:
        if '--partial' not in sys.argv: errs.append('id %s: missing' % i)
        continue
    t = out[i]
    if not t.strip() and s.strip(): errs.append('id %s: empty translation' % i); continue
    if toks(s) != toks(t): errs.append('id %s: placeholders differ: source %s, translation %s' % (i, toks(s), toks(t)))
    if s.count('\\n') != t.count('\\n'): errs.append('id %s: number of \\n line breaks differs (%d vs %d)' % (i, s.count('\\n'), t.count('\\n')))
    ls, lt = len(s) - len(s.lstrip(' ')), len(t) - len(t.lstrip(' '))
    rs, rt = len(s) - len(s.rstrip(' ')), len(t) - len(t.rstrip(' '))
    if ls != lt or rs != rt: errs.append('id %s: leading/trailing spaces differ (source has %d leading, %d trailing)' % (i, ls, rs))
    if re.search(r'(?<!\\)\\(?![nt\\])', t): errs.append('id %s: stray backslash' % i)
    for sym in ('…', '›', '→', '⋮', '✓', '✕', '●', '▶', '■', '≡', '⠿', '▾'):
        if s.count(sym) != t.count(sym): warns.append('id %s: symbol %s count differs' % (i, sym))
    if len(s) > 12 and len(t) > 3.2 * len(s): warns.append('id %s: translation much longer than source' % i)
for i in out:
    if i not in src: errs.append('id %s: not in source chunk' % i)
for w in warns[:40]: print('WARN', w)
for e in errs[:80]: print('ERROR', e)
print('checked %d source strings, %d translations: %d errors, %d warnings' % (len(src), len(out), len(errs), len(warns)))
sys.exit(1 if errs else 0)
