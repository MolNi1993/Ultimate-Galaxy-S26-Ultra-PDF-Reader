"""Minimal Kotlin lexer for string literals with template parts and call context.

Yields Literal objects: start/end offsets (including quotes), raw flag, parts
(list of ('t', text) | ('e', expr_source)), and the stack of enclosing call names.
"""
import re
from dataclasses import dataclass, field

IDENT = re.compile(r'[A-Za-z_][A-Za-z0-9_]*')


@dataclass
class Literal:
    start: int
    end: int
    raw: bool
    parts: list
    calls: tuple
    line: int
    prefix: str = ''   # text between line start and literal

    @property
    def has_template(self):
        return any(p[0] != 't' for p in self.parts)

    @property
    def text(self):
        """Source text with template expressions replaced by placeholders {n}."""
        out = []
        n = 0
        for k, v in self.parts:
            if k == 't':
                out.append(v)
            else:
                n += 1
                out.append('\x00%d\x00' % n)
        return ''.join(out)


def _skip_string(src, i):
    """i at opening quote of a normal or raw string; returns (end_index_after, parts, raw)."""
    n = len(src)
    if src.startswith('"""', i):
        j = i + 3
        parts = []
        buf = []
        while j < n:
            if src.startswith('"""', j):
                # greedy: extra quotes belong to content
                k = j + 3
                while k < n and src[k] == '"':
                    buf.append('"')
                    k += 1
                if buf:
                    parts.append(('t', ''.join(buf)))
                return k, parts, True
            c = src[j]
            if c == '$' and j + 1 < n and src[j + 1] == '{':
                if buf:
                    parts.append(('t', ''.join(buf))); buf = []
                k = _skip_braces(src, j + 1)
                parts.append(('e', src[j + 2:k - 1]))
                j = k
                continue
            if c == '$' and j + 1 < n and (src[j + 1].isalpha() or src[j + 1] == '_'):
                m = IDENT.match(src, j + 1)
                if buf:
                    parts.append(('t', ''.join(buf))); buf = []
                parts.append(('v', m.group(0)))
                j = m.end()
                continue
            buf.append(c)
            j += 1
        raise ValueError('unterminated raw string at %d' % i)
    j = i + 1
    parts = []
    buf = []
    while j < n:
        c = src[j]
        if c == '\\':
            buf.append(src[j:j + 2])
            j += 2
            continue
        if c == '"':
            if buf:
                parts.append(('t', ''.join(buf)))
            return j + 1, parts, False
        if c == '$' and j + 1 < n and src[j + 1] == '{':
            if buf:
                parts.append(('t', ''.join(buf))); buf = []
            k = _skip_braces(src, j + 1)
            parts.append(('e', src[j + 2:k - 1]))
            j = k
            continue
        if c == '$' and j + 1 < n and (src[j + 1].isalpha() or src[j + 1] == '_'):
            m = IDENT.match(src, j + 1)
            if buf:
                parts.append(('t', ''.join(buf))); buf = []
            parts.append(('v', m.group(0)))
            j = m.end()
            continue
        if c == '\n':
            raise ValueError('newline in string at %d' % i)
        buf.append(c)
        j += 1
    raise ValueError('unterminated string at %d' % i)


def _skip_braces(src, i):
    """i at '{'; returns index after matching '}' (handles nested strings/chars/comments)."""
    n = len(src)
    depth = 0
    j = i
    while j < n:
        c = src[j]
        if c == '"':
            j, _, _ = _skip_string(src, j)
            continue
        if c == "'":
            j = _skip_char(src, j)
            continue
        if c == '{':
            depth += 1
        elif c == '}':
            depth -= 1
            if depth == 0:
                return j + 1
        j += 1
    raise ValueError('unbalanced braces at %d' % i)


def _skip_char(src, i):
    n = len(src)
    j = i + 1
    if j < n and src[j] == '\\':
        j += 2
        # unicode escape \uXXXX
        if src[j - 1] == 'u':
            j += 4
    else:
        j += 1
    if j < n and src[j] == "'":
        return j + 1
    return i + 1


def literals(src):
    n = len(src)
    i = 0
    out = []
    stack = []  # entries: (kind, name) for '(' ; '{' '[' pushes placeholders
    line = 1
    line_start = 0
    while i < n:
        c = src[i]
        if c == '\n':
            line += 1
            line_start = i + 1
            i += 1
            continue
        if src.startswith('//', i):
            j = src.find('\n', i)
            i = n if j < 0 else j
            continue
        if src.startswith('/*', i):
            depth = 1
            j = i + 2
            while j < n and depth:
                if src.startswith('/*', j):
                    depth += 1; j += 2
                elif src.startswith('*/', j):
                    depth -= 1; j += 2
                else:
                    if src[j] == '\n':
                        line += 1; line_start = j + 1
                    j += 1
            i = j
            continue
        if c == '"':
            j, parts, raw = _skip_string(src, i)
            calls = tuple(nm for kind, nm in stack if kind == '(' and nm)
            out.append(Literal(i, j, raw, parts, calls, line, src[line_start:i]))
            nl = src.count('\n', i, j)
            if nl:
                line += nl
                line_start = src.rfind('\n', i, j) + 1
            i = j
            continue
        if c == "'":
            i = _skip_char(src, i)
            continue
        if c == '(':
            # find callee name: identifier chain before '('
            k = i - 1
            while k >= 0 and src[k] in ' \t':
                k -= 1
            e = k + 1
            while k >= 0 and (src[k].isalnum() or src[k] in '_.?!'):
                k -= 1
            name = src[k + 1:e].replace('?', '').replace('!', '')
            if k >= 0 and src[k] == '@':
                name = '@' + name
            stack.append(('(', name))
        elif c == ')':
            while stack and stack[-1][0] != '(':
                stack.pop()
            if stack:
                stack.pop()
        elif c == '{':
            stack.append(('{', ''))
        elif c == '}':
            while stack and stack[-1][0] != '{':
                stack.pop()
            if stack:
                stack.pop()
        i += 1
    return out
