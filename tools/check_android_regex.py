"""Flags Kotlin Regex literals that Android's ICU engine rejects: an unescaped '}' (outside a {n,m}
quantifier) or ']' (outside a [...] class). Java on the desktop accepts both; ICU throws."""
import glob, re, sys

BS = chr(92)
pat = re.compile(r'Regex\(\s*("""(.*?)"""|"((?:[^"' + BS + BS + r']|' + BS + BS + r'.)*)")', re.S)

def regex_text(m):
    if m.group(2) is not None:
        return m.group(2)  # raw string: as written
    out, s, i = [], m.group(3), 0
    while i < len(s):  # unescape Kotlin string escapes: \\ -> \, \" -> "
        if s[i] == BS and i + 1 < len(s):
            out.append(BS if s[i + 1] == BS else s[i + 1] if s[i + 1] == '"' else BS + s[i + 1])
            i += 2
        else:
            out.append(s[i]); i += 1
    return ''.join(out)

# Java-only syntax that ICU does not know (Android throws "Syntax error in regexp pattern").
JAVA_ONLY = [
    (re.compile(r'\(\?[a-zA-Z]*U'), 'Java-only (?U) flag'),
    (re.compile(BS + BS + r'p\{java'), r'Java-only \p{javaXxx} class'),
    (re.compile(BS + BS + r'p\{Is(Alphabetic|Ideographic|Letter|Digit|White_?Space|Punctuation|Uppercase|Lowercase)\}'), r'Java-only \p{IsXxx} binary property'),
]

def problems(r):
    bad, i, in_class = set(), 0, False
    for rx, why in JAVA_ONLY:
        if rx.search(r):
            bad.add(why)
    while i < len(r):
        c = r[i]
        if c == BS:
            # \p{L}, \P{Lu}, \x{1F600}, \N{...}: the braces belong to the escape (ICU accepts them).
            if r[i + 1:i + 2] in ('p', 'P', 'x', 'N') and r[i + 2:i + 3] == '{':
                j = r.find('}', i)
                i = (j + 1) if j > 0 else i + 2
                continue
            i += 2; continue
        if c == '$' and r[i + 1:i + 2] == '{':
            # Kotlin string interpolation ${...}: not part of the regex.
            depth, j = 0, i + 1
            while j < len(r):
                depth += {'{': 1, '}': -1}.get(r[j], 0)
                if depth == 0: break
                j += 1
            i = j + 1; continue
        if in_class:
            if c == ']': in_class = False
        elif c == '[':
            in_class = True
            if r[i + 1:i + 2] == ']': i += 1  # []...] literal first ]
        elif c == '{':
            j = r.find('}', i)
            if j < 0 or not re.fullmatch(r'\d+(,\d*)?', r[i + 1:j]):
                if '$' not in r[i - 1:i]:  # ${...} is Kotlin interpolation, not regex
                    bad.add('unescaped {')
            else:
                i = j
        elif c == '}':
            bad.add('unescaped }')
        elif c == ']':
            bad.add('unescaped ]')
        i += 1
    return bad

root = sys.argv[1]
for f in glob.glob(root + '/**/src/main/**/*.kt', recursive=True):
    s = open(f, encoding='utf-8').read()
    for m in pat.finditer(s):
        r = regex_text(m)
        b = problems(r)
        if b:
            print(f"{f[len(root) + 1:]}:{s[:m.start()].count(chr(10)) + 1}: {sorted(b)}  {r[:90]!r}")
