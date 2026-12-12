"""Collect all translation keys (German source strings) from Kotlin tr()/trp() calls and XML resources.

usage: keys.py <project root> <out dir>
Writes: <out>/keys.json (ordered list of dicts), <project>/app/src/main/assets/i18n/keys.txt
Keeps the order of an existing keys.json stable (new keys appended).
"""
import sys, os, re, json, collections
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ktlex

ROOT = sys.argv[1]
OUT = sys.argv[2]
JAVA = os.path.join(ROOT, 'app/src/main/java')
RES = os.path.join(ROOT, 'app/src/main/res')
EXTRA = os.path.join(ROOT, 'i18n/extra_keys.txt')

ESC = {'n': '\n', 't': '\t', '"': '"', '\\': '\\', '$': '$', "'": "'", 'r': '\r', 'b': '\b'}


def kt_unescape(s):
    out = []
    i = 0
    while i < len(s):
        c = s[i]
        if c == '\\' and i + 1 < len(s):
            d = s[i + 1]
            if d == 'u':
                out.append(chr(int(s[i + 2:i + 6], 16)))
                i += 6
                continue
            out.append(ESC.get(d, d))
            i += 2
            continue
        out.append(c)
        i += 1
    return ''.join(out)


def file_escape(s):
    return s.replace('\\', '\\\\').replace('\n', '\\n').replace('\t', '\\t')


NO_TRANSLATE = {'ChatGPT', 'Claude', 'Gemini', 'DeepL', 'Mistral', 'PDF', 'A4', 'A5', 'A3', 'PDF Reader'}
keys = collections.OrderedDict()  # key -> dict(src=set, pdf=bool)


def add(k, src, pdf=False):
    if not k or not re.search(r'[A-Za-zÀ-ÿ]', k) or k in NO_TRANSLATE:
        return
    e = keys.setdefault(k, dict(src=[], pdf=False))
    if src not in e['src'] and len(e['src']) < 4:
        e['src'].append(src)
    e['pdf'] = e['pdf'] or pdf


dynamic = []
for dp, dn, fn in os.walk(JAVA):
    dn.sort()
    for name in sorted(fn):
        if not name.endswith('.kt'):
            continue
        p = os.path.join(dp, name)
        rf = p.split('/java/')[-1].split('/')[-2] + '/' + name
        src = open(p, encoding='utf-8').read()
        if name == 'I18n.kt':
            continue

        def scan(code):
            for L in ktlex.literals(code):
                # nested expressions
                for k, v in L.parts:
                    if k == 'e':
                        scan(v)
                before = code[max(0, L.start - 5):L.start]
                mc = re.search(r'(?<![\w.])trc\("([^"]+)", $', code[max(0, L.start - 40):L.start])
                if mc and not L.has_template:
                    add(mc.group(1) + '\x1f' + kt_unescape(''.join(v for k, v in L.parts)), rf)
                    continue
                m = re.search(r'(?<![\w.])(trp?)\($', before)
                if m:
                    if L.has_template or L.raw:
                        print('WARN template in tr():', rf, L.line, L.text[:60])
                        continue
                    add(kt_unescape(''.join(v for k, v in L.parts)), rf, m.group(1) == 'trp')
        scan(src)
        for m in re.finditer(r'(?<![\w.])trp?\((?!")([^)]{0,60})', src):
            dynamic.append((rf, m.group(1)[:50]))

ATTRS = r'(?:app|android):(?:title|summary|dialogTitle|dialogMessage|summaryOn|summaryOff|text|hint|contentDescription|tooltipText|subtitle|titleCondensed|positiveButtonText|negativeButtonText)'
for sub in ('xml', 'layout', 'menu'):
    d = os.path.join(RES, sub)
    for name in sorted(os.listdir(d)):
        s = open(os.path.join(d, name), encoding='utf-8').read()
        for m in re.finditer(ATTRS + r'="([^"]*)"', s):
            v = m.group(1)
            if v.startswith('@') or v.startswith('?'):
                continue
            v = v.replace('&amp;', '&').replace('&lt;', '<').replace('&gt;', '>').replace('&quot;', '"').replace('&apos;', "'")
            v = v.replace('\\n', '\n').replace("\\'", "'").replace('\\"', '"')
            add(v, 'res/%s/%s' % (sub, name))
s = open(os.path.join(RES, 'values/arrays.xml'), encoding='utf-8').read()
for m in re.finditer(r'<string-array name="([^"]+)">(.*?)</string-array>', s, re.S):
    if m.group(1).endswith('_values') or m.group(1) == 'measure_units':
        continue
    for it in re.findall(r'<item>(.*?)</item>', m.group(2), re.S):
        v = it.replace('&amp;', '&').replace('&lt;', '<').replace('&gt;', '>').replace('\\n', '\n').replace("\\'", "'").replace('\\"', '"')
        add(v, 'res/values/arrays.xml:' + m.group(1))
if os.path.exists(EXTRA):
    for ln in open(EXTRA, encoding='utf-8').read().split('\n'):
        if ln and not ln.startswith('#'):
            add(kt_unescape(ln), 'extra')

# stable ids: a key keeps its id for good; new keys get the next free id; keys no longer used are dropped
os.makedirs(OUT, exist_ok=True)
old_path = os.path.join(OUT, 'keys.json')
old = json.load(open(old_path, encoding='utf-8')) if os.path.exists(old_path) else []
ids = {e['key']: e['id'] for e in old}
next_id = max(ids.values(), default=0) + 1
data = []
for k in [e['key'] for e in old if e['key'] in keys] + [k for k in keys if k not in ids]:
    e = keys[k]
    if k not in ids:
        ids[k] = next_id; next_id += 1
    data.append(dict(id=ids[k], key=k, src=e['src'], pdf=e['pdf'], dead=False))
json.dump(data, open(old_path, 'w', encoding='utf-8'), ensure_ascii=False, indent=0)
ad = os.path.join(ROOT, 'app/src/main/assets/i18n')
os.makedirs(ad, exist_ok=True)
with open(os.path.join(ad, 'keys.txt'), 'w', encoding='utf-8') as f:
    for e in data:
        f.write(file_escape(e['key']) + '\n')
live = [e for e in data if not e['dead']]
print('keys total', len(data), 'live', len(live), 'chars', sum(len(e['key']) for e in live), 'dead', len(data) - len(live))
print('dynamic tr() calls:', len(dynamic))
if '--dyn' in sys.argv:
    for d in dynamic:
        print('  ', d)
