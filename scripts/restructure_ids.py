#!/usr/bin/env python3
"""Restructure the SPEC tree from one scripted ID map (docs/spec/restructure_map.csv).

  python scripts/restructure_ids.py <step> [--dry-run]

Map rows: step, kind (rename | merge), old_id, new_id, note. All rows of one
step are applied together:

  merge   OLD's anchor, heading and status lines go; its body is appended to
          NEW's own body (lines byte-identical to a line already in NEW's
          section are dropped and logged); Notes are joined verbatim with
          " / ", Tests and Cites are unioned; the status is the lower of the
          two (flagged when they differ). OLD's children must be mapped too.
  rename  OLD becomes NEW (heading and anchor follow).

Then every reference is renamed in all tracked text files of bindx-platform,
bindx-plan and bindx-open (ID token, req- anchor, underscore log tag such as
TEST_VIS_06_3 -> TEST_VIS_01_4; code, diagrams, closed sprints included),
through temporary tokens so swaps cannot collide. A "Retired Requirement IDs"
table in SPEC_MAIN records every merged ID. Afterwards run reorder_spec.py on
the touched specs, sync_trace_from_spec.py and sync_trace_badges.py.

The map is refused when an ID of the touched subtrees is unmapped, a NEW
collides with an existing ID that is not itself moved away, two rows target
one NEW without being merges, or a merge target does not exist.
"""
import csv
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import realign_spec_ids as R  # noqa: E402
import sync_trace_from_spec as G  # noqa: E402

MAP = os.path.join(R.PLATFORM, 'docs', 'spec', 'restructure_map.csv')
SKIP = {'restructure_map.csv', 'restructure_ids.py'}
STATES = ['Broken%2FRegressed', 'Future', 'In%20Progress', 'Shipped']
VERIFS = ['Unverified', 'Manual%20Test', 'CI%20Suite']
RETIRED_HEAD = '## Retired Requirement IDs'


class Fail(Exception):
    pass


def load_rows(step):
    with open(MAP, encoding='utf-8', newline='') as f:
        rows = [r for r in csv.DictReader(f) if r['step'] == step]
    if not rows:
        raise Fail(f'no rows for step {step}')
    return rows


def validate(rows, entries):
    ids = {e['id']: e for e in entries}
    olds = {r['old_id'] for r in rows}
    seen = {}
    for r in rows:
        if r['kind'] not in ('rename', 'merge'):
            raise Fail(f'bad kind {r["kind"]}')
        if r['old_id'] not in ids:
            raise Fail(f'{r["old_id"]} is not a SPEC ID')
        new = r['new_id']
        if r['kind'] == 'merge':
            if new not in ids or new in olds:
                raise Fail(f'merge target {new} must exist and stay')
        else:
            if new in ids and new not in olds:
                raise Fail(f'{r["old_id"]} -> {new} collides with an existing ID')
            if new in seen:
                raise Fail(f'{new} is the target of {seen[new]} and {r["old_id"]}')
            seen[new] = r['old_id']
    for o in olds:  # every descendant of a moved ID is mapped
        for i in ids:
            if i.startswith(o + '.') and i not in olds:
                raise Fail(f'{i} (child of {o}) is unmapped')


def block(lines, rid):
    """(start, status, fields_end, body_end) of rid's section in lines."""
    a = lines.index('###### ' + G.anchor_of(rid))
    start, status = a - 1, a + 1
    j = status + 1
    while j < len(lines) and G.is_field_line(lines[j]):
        j += 1
    k = j
    while k < len(lines):
        if G.ANCHOR_RE.match(lines[k]) or (k + 1 < len(lines) and G.ANCHOR_RE.match(lines[k + 1]) and G.HEAD_RE.match(lines[k])):
            break
        if lines[k].startswith('## ') and not G.HEAD_RE.match(lines[k]):
            break
        k += 1
    while k > j and (not lines[k - 1].strip() or lines[k - 1].strip() == '---'):
        k -= 1
    return start, status, j, k


def fields(lines, s, f):
    out = {}
    for l in lines[s + 1:f]:
        m = G.FIELD_RE.match(l)
        out[m.group(1)] = m.group(2)
    return out


def lower(a, b, order):
    return a if order.index(a) <= order.index(b) else b


def merge(files, old, new, log):
    fo = files[old['file']]
    so, sto, fo_end, bo = block(fo['lines'], old['id'])
    body = fo['lines'][fo_end:bo]
    of = fields(fo['lines'], sto, fo_end)
    ost = fo['lines'][sto]
    del fo['lines'][so:bo]
    fn = files[new['file']]
    sn, stn, fn_end, bn = block(fn['lines'], new['id'])
    nf = fields(fn['lines'], stn, fn_end)
    nst = fn['lines'][stn]
    # status: lower of the two
    def parts(line):
        s = re.search(r'badge/-([^-)]+(?:%20[^-)]+)*)-[0-9a-f]+\)\]\(', line).group(1)
        v = G.VERIF_RE.search(line).group(1)
        v = re.search(r'badge/-([^-)]+)-', v).group(1)
        return s, v
    (s1, v1), (s2, v2) = parts(nst), parts(ost)
    s, v = lower(s1, s2, STATES), lower(v1, v2, VERIFS)
    if (s1, v1) != (s2, v2):
        log['conflicts'].append((old['id'], f'{s2}/{v2}', new['id'], f'{s1}/{v1}', f'{s}/{v}'))
    colors = {'Shipped': '2ea44f', 'In%20Progress': 'dbab09', 'Future': '6e7681', 'Broken%2FRegressed': 'cf222e',
              'CI%20Suite': '2ea44f', 'Manual%20Test': 'e3b341', 'Unverified': 'cf222e'}
    a = G.anchor_of(new['id'])
    status = (f'[![](https://img.shields.io/badge/-{s}-{colors[s]})](../TRACE.md#{a}) '
              f'![](https://img.shields.io/badge/-{v}-{colors[v]})')
    out = {}
    for k in G.FIELDS:
        x, y = nf.get(k), of.get(k)
        if x is None and y is None:
            continue
        if k == 'Notes':
            out[k] = ' / '.join(t for t in (x, y) if t)
        elif k == 'Tests':
            seen = []
            for t in (x or '').split(', ') + (y or '').split(', '):
                if t and t not in seen:
                    seen.append(t)
            out[k] = ', '.join(seen)
        else:
            out[k] = (x or '') + ('' if y and x and y in x else (y or ''))
    section = set(fn['lines'][sn:bn])
    kept = []
    for l in body:
        if l.strip() and l in section and not l.startswith('#'):
            log['deduped'].append((old['id'], new['id'], l))
            continue
        kept.append(l)
    while kept and not kept[0].strip():
        kept.pop(0)
    new_status = [status] + [f'**{k}:** {out[k]}' for k in G.FIELDS if k in out]
    fn['lines'][stn:fn_end] = new_status
    bn += len(new_status) - (fn_end - stn)
    fn['lines'][bn:bn] = ([''] if kept else []) + kept
    log['merged'].append((old['id'], new['id'], len(kept)))


def retired_table(rows, entries):
    titles = {e['id']: e['title'] for e in entries}
    out = [RETIRED_HEAD, '',
           'IDs merged into a surviving ID by `scripts/restructure_ids.py` (map: `docs/spec/restructure_map.csv`). '
           'Every reference was renamed to the survivor; the content lives under it.', '',
           '| Retired ID | Merged into | Former title | Step |', '| :--- | :--- | :--- | :--- |']
    out += [f'| {r["old_id"]} | {r["new_id"]} | {titles[r["old_id"]]} | {r["step"]} |' for r in rows if r['kind'] == 'merge']
    return out


def add_retired(main_lines, rows, entries):
    new_rows = retired_table(rows, entries)
    if RETIRED_HEAD in main_lines:
        i = main_lines.index(RETIRED_HEAD)
        j = i + 1
        while j < len(main_lines) and not main_lines[j].startswith('## '):
            j += 1
        k = max(x for x in range(i, j) if main_lines[x].startswith('|'))
        main_lines[k + 1:k + 1] = new_rows[6:]
        return
    # after the Master Requirement Registry section
    s = next(i for i, l in enumerate(main_lines) if l.startswith('## ') and 'Master Requirement Registry' in l)
    e = next(i for i in range(s + 1, len(main_lines)) if main_lines[i].startswith('## '))
    main_lines[e:e] = new_rows + ['', '---', '']


def main():
    step = sys.argv[1]
    dry = '--dry-run' in sys.argv
    rows = load_rows(step)
    entries = G.spec_entries()
    validate(rows, entries)
    ids = {e['id']: e for e in entries}
    log = {'conflicts': [], 'deduped': [], 'merged': [], 'collapsed': [], 'registry_rows_dropped': [], 'links_retargeted': []}
    files = {}
    for e in entries:
        if e['file'] not in files:
            p = os.path.join(G.SPEC_DIR, e['file'])
            L, nl, bom = G.read(p)
            files[e['file']] = {'path': p, 'lines': L, 'nl': nl, 'bom': bom}
    m = os.path.join(G.SPEC_DIR, 'SPEC_MAIN.md')
    if 'SPEC_MAIN.md' not in files:
        L, nl, bom = G.read(m)
        files['SPEC_MAIN.md'] = {'path': m, 'lines': L, 'nl': nl, 'bom': bom}
    # merges, deepest first so a parent's body is taken after its merged children left
    for r in sorted([r for r in rows if r['kind'] == 'merge'], key=lambda r: -r['old_id'].count('.')):
        merge(files, ids[r['old_id']], ids[r['new_id']], log)
    # registry rows of merged IDs would duplicate their survivor's row: drop them (logged)
    ml = files['SPEC_MAIN.md']['lines']
    merged_ids = {r['old_id'] for r in rows if r['kind'] == 'merge'}
    for i in range(len(ml) - 1, -1, -1):
        mm = re.match(r'^\*\s+\[`(' + G.ID + r')`\]', ml[i])
        if mm and mm.group(1) in merged_ids:
            log['registry_rows_dropped'].append(ml[i])
            del ml[i]
    for f in files.values():
        if not dry:
            G.write_in_place(f['path'], f['lines'], f['nl'], f['bom'])
    # renames everywhere (merged IDs rename to their survivor); two phases via temp tokens
    pairs = [(r['old_id'], r['new_id']) for r in rows]
    counts = {}
    for path in R.scope_files():
        if os.path.basename(path) in SKIP:
            continue
        raw, text = R.read(path)
        if text is None:
            continue
        upd = text
        for n, (o, _) in enumerate(pairs, 1):
            upd = R.anchor_re(o).sub(f'rid-tmp-{n}', upd)
            upd = R.token_re(o).sub(f'\u27e6RID:{n}\u27e7', upd)
            upd = R.under_re(o).sub(f'RIDTMP_{n}', upd)
        for n, (_, new) in enumerate(pairs, 1):
            upd = re.sub(rf'rid-tmp-{n}(?![0-9])', R.anchor_of(new), upd)
            upd = upd.replace(f'\u27e6RID:{n}\u27e7', new)
            upd = re.sub(rf'RIDTMP_{n}(?![0-9])', R.under_of(new), upd)
        if upd != text:
            # a merge can leave "A / A" or "A, A" where two IDs became one: keep one
            for new in {n for _, n in pairs}:
                e = re.escape(new)
                tok = r'(\[`' + e + r'`\]\([^)]*\)|`' + e + r'`|(?<![\w.-])' + e + r'(?![\w.]))'
                pat = re.compile(tok + r'(\s*(?:/|,)\s*)' + tok)
                upd, k = pat.subn(lambda m: m.group(1), upd)
                if k:
                    log['collapsed'].append((os.path.basename(path), new, k))
            counts[os.path.relpath(path, R.REPOS_ROOT)] = sum(
                1 for x, y in zip(text.splitlines(), upd.splitlines()) if x != y)
            if not dry:
                R.write_in_place(path, upd.encode('utf-8'))
    # links whose anchor now lives in another spec file follow it (VIS-02 -> IPC-03)
    if not dry:
        homes = {}
        for f in os.listdir(G.SPEC_DIR):
            if f.startswith('SPEC_') and f.endswith('.md'):
                for l in G.read(os.path.join(G.SPEC_DIR, f))[0]:
                    am = G.ANCHOR_RE.match(l)
                    if am:
                        homes['req-' + am.group(1)] = os.path.join(G.SPEC_DIR, f)
        wanted = {G.anchor_of(r['new_id']) for r in rows}
        for path in R.md_files(R.scope_files()):
            raw, text = R.read(path)
            if text is None:
                continue
            view = path
            if path.startswith(R.PLAN + os.sep):
                view = os.path.join(R.PLATFORM, os.path.relpath(path, R.PLAN))

            def fix(mm):
                target, frag = mm.group(1), mm.group(2)
                if frag not in wanted or frag not in homes:
                    return mm.group(0)
                dest = path if target == '' else R.link_dest(path, target)
                if target and os.path.normcase(os.path.dirname(os.path.abspath(dest))) != os.path.normcase(G.SPEC_DIR):
                    return mm.group(0)  # TRACE / planning links keep their target
                home = homes[frag]
                if os.path.normcase(os.path.abspath(dest)) == os.path.normcase(home):
                    return mm.group(0)
                if os.path.normcase(os.path.abspath(view)) == os.path.normcase(home):
                    new_t = ''
                else:
                    new_t = os.path.relpath(home, os.path.dirname(view)).replace('\\', '/')
                log['links_retargeted'].append((os.path.basename(path), f'{target}#{frag}', f'{new_t}#{frag}'))
                return f']({new_t}#{frag})'
            upd = R.LINK_RE.sub(fix, text)
            if upd != text:
                R.write_in_place(path, upd.encode('utf-8'))
    # retired-ID table (after the renames, so the retired IDs stay as written)
    if not dry:
        L, nl, bom = G.read(m)
        add_retired(L, rows, entries)
        G.write_in_place(m, L, nl, bom)
    for k, v in log.items():
        print(k, len(v))
        for x in v:
            print('  ', x)
    print('renamed lines per file:')
    for p, c in sorted(counts.items()):
        print(f'   {c:4d}  {p}')
    return 0


if __name__ == '__main__':
    try:
        sys.exit(main())
    except Fail as e:
        print('FAIL', e)
        sys.exit(1)
