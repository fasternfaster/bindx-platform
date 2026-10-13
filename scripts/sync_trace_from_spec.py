#!/usr/bin/env python3
"""Generate docs/TRACE.md requirement rows from the specs. SPEC is the source of truth.

  python scripts/sync_trace_from_spec.py           # regenerate the TRACE table in place
  python scripts/sync_trace_from_spec.py --check   # exit 1 if TRACE differs from the generated table

Every `###### req-<id>` anchor in docs/spec (SPEC_GAP excluded) owns one TRACE row,
in SPEC order: spec files in SPEC_MAIN document-index order, SPEC_MAIN last;
anchors in file order. Per ID the spec carries, right after the anchor:

    ## ID Title                                   <- Summary column (title)
    ###### req-id
    [![](<state badge>)](../TRACE.md#req-id) ![](<verification badge>)
    **Tests:** <Test Case Reference>
    **Notes:** <Notes / Target Milestone>          (optional)
    **Cites:** [cite: ...]                        (optional; appended to Summary)
    <one-sentence description>                    (required for top-level IDs)

In the SPEC_MAIN registry the anchor is followed by the registry row
(`*   [`ID`](#req-id) <badges>: Title (detail).`) and the field lines are
indented under it. Links in field lines are spec-relative; the generator
rewrites them to TRACE-relative, so the notes round-trip exactly.

Everything else in TRACE.md (key, citations) is left untouched. Run
scripts/sync_trace_badges.py afterwards (it calls this generator first).
"""
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PLATFORM = os.path.dirname(HERE)
DOCS = os.path.join(PLATFORM, 'docs')
SPEC_DIR = os.path.join(DOCS, 'spec')
TRACE = os.path.join(DOCS, 'TRACE.md')

ID = r'[A-Z]+-\d+(?:\.\d+)*'
ANCHOR_RE = re.compile(r'^#{1,6}\s+req-([a-z0-9-]+)\s*$')
HEAD_RE = re.compile(r'^#{1,6}\s+(' + ID + r')\s+(.*?)\s*$')
REG_RE = re.compile(r'^\*\s+\[`(' + ID + r')`\]\([^)]*\)(.*)$')
ROW_RE = re.compile(r'^\|<a id="req-[a-z0-9-]+" name="[^"]*"></a>(?:&nbsp;)*(?:-> )?\*\*`(' + ID + r')`\*\*\|')
INDEX_RE = re.compile(r'^\|[^|]*\|\s*\[`(SPEC_[A-Z]+\.md)`\]')
STATE_RE = re.compile(r'\[(!\[\]\(https://img\.shields\.io/badge/[^)]*\))\]\((?:\.\./)*TRACE\.md#(req-[a-z0-9-]+)\)')
VERIF_RE = re.compile(r'(?<!\[)(!\[\]\(https://img\.shields\.io/badge/-(?:CI%20Suite|Manual%20Test|Unverified)-[0-9a-f]+\))')
FIELD_RE = re.compile(r'^\s*\*\*(Tests|Notes|Cites):\*\* ?(.*)$')
BADGE_RE = re.compile(r'\s*\[?!\[\]\([^)]*\)\]?(?:\([^)]*\))?')
CITE_RE = re.compile(r'\[cite:(?:[^\[\]]|\[[^\]]*\]\([^)]*\))*\]')
LINK_RE = re.compile(r'(\]\()([^)\s]+)(\))')
FIELDS = ('Tests', 'Notes', 'Cites')


def anchor_of(rid):
    return 'req-' + rid.lower().replace('.', '-')


def is_field_line(line):
    return bool(FIELD_RE.match(line))


def read(path):
    raw = open(path, 'rb').read()
    bom = raw.startswith(b'\xef\xbb\xbf')
    text = raw.decode('utf-8-sig')
    nl = '\r\n' if '\r\n' in text else '\n'
    return text.replace('\r\n', '\n').split('\n'), nl, bom


def write_in_place(path, lines, nl, bom):
    data = nl.join(lines).encode('utf-8')
    if bom:
        data = b'\xef\xbb\xbf' + data
    with open(path, 'r+b') as f:  # keep hard links intact
        f.seek(0)
        f.write(data)
        f.truncate()


def trace_to_spec(text):
    """A TRACE cell -> spec-relative text. `#x` means TRACE.md#x."""
    def repl(m):
        t = m.group(2)
        if t.startswith('#'):
            return m.group(1) + '../TRACE.md' + t + m.group(3)
        if re.match(r'^[a-z]+:', t):
            return m.group(0)
        path, sep, frag = t.partition('#')
        new = os.path.relpath(os.path.normpath(os.path.join(DOCS, path)), SPEC_DIR).replace('\\', '/')
        return m.group(1) + new + sep + frag + m.group(3)
    return LINK_RE.sub(repl, text)


def spec_to_trace(text):
    def repl(m):
        t = m.group(2)
        if re.match(r'^[a-z]+:', t) or t.startswith('#'):
            return m.group(0)
        path, sep, frag = t.partition('#')
        full = os.path.normpath(os.path.join(SPEC_DIR, path))
        if os.path.normcase(full) == os.path.normcase(os.path.normpath(TRACE)) and sep:
            return m.group(1) + '#' + frag + m.group(3)
        return m.group(1) + os.path.relpath(full, DOCS).replace('\\', '/') + sep + frag + m.group(3)
    return LINK_RE.sub(repl, text)


def spec_order_files():
    order = []
    for l in read(os.path.join(SPEC_DIR, 'SPEC_MAIN.md'))[0]:
        m = INDEX_RE.match(l)
        if m and m.group(1) not in order + ['SPEC_MAIN.md']:
            order.append(m.group(1))
    rest = sorted(f for f in os.listdir(SPEC_DIR) if f.startswith('SPEC_') and f.endswith('.md')
                  and f not in order + ['SPEC_MAIN.md', 'SPEC_GAP.md'])
    return [os.path.join(SPEC_DIR, f) for f in order + rest + ['SPEC_MAIN.md']]


def clean(title):
    t = CITE_RE.sub('', BADGE_RE.sub('', title))
    return re.sub(r'\s+', ' ', t).strip().rstrip(':').strip()


def spec_entries():
    """[{id, title, file, line, state, verif, Tests, Notes, Cites, problems}] in SPEC order."""
    out, seen = [], {}
    for path in spec_order_files():
        base = os.path.basename(path)
        lines = read(path)[0]
        for i, l in enumerate(lines):
            m = ANCHOR_RE.match(l)
            if not m:
                continue
            anchor = 'req-' + m.group(1)
            e = {'file': base, 'line': i + 1, 'problems': []}
            h = HEAD_RE.match(lines[i - 1]) if i else None
            r = REG_RE.match(lines[i + 1]) if i + 1 < len(lines) else None
            if h and anchor_of(h.group(1)) == anchor:
                e['id'], e['title'] = h.group(1), clean(h.group(2))
                status_line, j = (lines[i + 1] if i + 1 < len(lines) else ''), i + 2
            elif r and anchor_of(r.group(1)) == anchor:
                e['id'] = r.group(1)
                text = re.sub(r'^\s*:\s*', '', BADGE_RE.sub('', r.group(2)).strip())
                text = re.sub(r'\s*\(`[^`()]*`\)', '', text)
                e['title'] = clean(re.split(r' \(|\[cite:|\.$', text)[0])
                status_line, j = lines[i + 1], i + 2
            else:
                raise SystemExit(f'{base}:{i + 1}: {anchor} has no `ID Title` heading or registry row')
            rid = e['id']
            if rid in seen:
                raise SystemExit(f'{rid} anchored twice ({seen[rid]}, {base})')
            seen[rid] = base
            s = [x for x in STATE_RE.finditer(status_line) if x.group(2) == anchor]
            v = VERIF_RE.findall(status_line)
            e['state'] = s[0].group(1) if len(s) == 1 else None
            e['verif'] = v[0] if len(v) == 1 else None
            if e['state'] is None:
                e['problems'].append(f'{rid}: no single status badge on the line after its anchor ({base}:{i + 2})')
            if e['verif'] is None:
                e['problems'].append(f'{rid}: no single verification badge on the line after its anchor ({base}:{i + 2})')
            while j < len(lines):
                f = FIELD_RE.match(lines[j])
                if not f:
                    break
                if f.group(1) in e:
                    e['problems'].append(f'{rid}: duplicate **{f.group(1)}:** line')
                e[f.group(1)] = f.group(2)
                j += 1
            if h and '.' not in rid and not has_description(lines, j):
                e['problems'].append(f'{rid}: top-level ID without a description sentence under its status lines ({base})')
            if 'Tests' not in e:
                e['problems'].append(f'{rid}: no **Tests:** line after its status line ({base})')
            out.append(e)
    return out


def has_description(lines, j):
    """A prose line (not a heading, field, **Summary:** or rule) right under the status block."""
    while j < len(lines) and not lines[j].startswith('#'):
        t = lines[j].strip()
        if t and t != '---' and not t.startswith('**Summary:**') and not t.startswith('|'):
            return True
        j += 1
    return False


def make_row(e):
    rid = e['id']
    depth = rid.count('.')
    ind = '' if depth == 0 else '&nbsp;' * (2 * (depth - 1)) + '-> '
    a = anchor_of(rid)
    summary = e['title'] + (spec_to_trace(e['Cites']) if 'Cites' in e else '')
    cells = [f'<a id="{a}" name="{a}"></a>{ind}**`{rid}`**', rid.split('-')[0], summary,
             e['state'] or '', e['verif'] or '', spec_to_trace(e.get('Tests', ''))]
    if 'Notes' in e:
        cells.append(spec_to_trace(e['Notes']))
    return '|' + '|'.join(cells) + '|'


def table_span(lines):
    start = next(i for i, l in enumerate(lines) if l.startswith('| Req ID |'))
    end = start + 2
    while end < len(lines) and lines[end].startswith('|'):
        end += 1
    return start + 2, end


def generate():
    lines, nl, bom = read(TRACE)
    start, end = table_span(lines)
    entries = spec_entries()
    problems = [p for e in entries for p in e['problems']]
    new_lines = lines[:start] + [make_row(e) for e in entries] + lines[end:]
    return lines, new_lines, nl, bom, entries, problems


def trace_spec_problems():
    """SPEC IDs without (correct) TRACE rows, TRACE rows without SPEC IDs, missing status."""
    lines, new_lines, _, _, entries, problems = generate()
    start, end = table_span(lines)
    have = [m.group(1) for l in lines[start:end] for m in [ROW_RE.match(l)] if m]
    want = [e['id'] for e in entries]
    problems += [f'SPEC ID without a TRACE row: {r}' for r in want if r not in have]
    problems += [f'TRACE row without a SPEC ID: {r}' for r in have if r not in want]
    if lines != new_lines and not problems:
        problems.append('TRACE.md differs from the table generated from SPEC (run scripts/sync_trace_from_spec.py)')
    return problems


def main():
    if '--check' in sys.argv[1:]:
        problems = trace_spec_problems()
        for p in problems:
            print('FAIL', p)
        print('TRACE matches SPEC' if not problems else f'{len(problems)} problems')
        return 1 if problems else 0
    return main_generate()


def main_generate():
    lines, new_lines, nl, bom, entries, problems = generate()
    if problems:
        for p in problems:
            print('FAIL', p)
        print('TRACE.md not written')
        return 1
    if new_lines != lines:
        write_in_place(TRACE, new_lines, nl, bom)
        print(f'TRACE.md regenerated: {len(entries)} rows from SPEC')
    else:
        print(f'TRACE.md already matches SPEC ({len(entries)} rows)')
    return 0


if __name__ == '__main__':
    sys.exit(main())
