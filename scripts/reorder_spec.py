#!/usr/bin/env python3
"""Reorder one SPEC_*.md file top-down by requirement ID, losing nothing.

Usage: python scripts/reorder_spec.py SPEC_ENG.md
       python scripts/reorder_spec.py SPEC_MAIN.md   (Master Requirement Registry)

SPEC_MAIN.md is not reordered as a spec. Its Master Requirement Registry is
rebuilt: one row per top-level requirement anchored in docs/spec, each ID a
link to its exact anchor, rows grouped by the file that holds the anchor and
in numeric order inside a group. Existing row text is kept word for word.
A missing top-level ID gets a row from its TRACE summary; an anchored ID with
no TRACE row is listed as legacy, pending retirement. realign_spec_ids.py's
check_links_and_junction() enforces the registry from then on.

Target shape of the file:
  # title, then the preamble (prose before the first section)
  ## DOM-01 Title          one `##` per top-level ID, numeric order
  ###### req-dom-01        the anchor
  [status badge]           the only badge for that ID, from TRACE
  body                     every line the ID owned, in original order
  ### DOM-01.1 Title       children nested under the parent, depth = ID depth
  ...
  ## <cross-domain ID>     IDs of other domains anchored here (approved
                           exceptions), after the domain IDs
  ## Cross-Domain References   pointer notes about other files' requirements

Ownership: lines after a `###### req-` anchor belong to that ID until the next
anchor or heading. A prose heading (no anchored ID) and everything under it
belongs to the ID before it, unless CONFIG names another owner, a target file
(MOVE), or the references section (REFS). Stacked anchors give their shared
lines to the last ID of the stack unless CONFIG says otherwise. A list item
whose label defines a TRACE ID that has no anchor yet, or whose anchor CONFIG
adopts from another file, becomes that ID's anchor here.

Every mention of an ID in the file becomes a link to the ID's anchor and every
old status badge is dropped; the anchor's badge is the only one. Links to the
old heading slugs, and links to adopted anchors, are rewritten across the
tracked markdown of bindx-platform, bindx-plan and bindx-open (one write per
physical file, in place, so hard links survive).

Verification before anything is written (any failure writes nothing):
  1. multiset of content lines (not heading, anchor, badge-only, blank or
     `---`; badges removed and ID links read as plain IDs) is unchanged across
     the touched spec files
  2. every `###### req-` anchor in docs/spec exists exactly once, same set
  3. every old heading title survives as a heading (or is a listed RETIRED
     section title that named several IDs)
  4. every fenced block and every table is byte-identical (as a multiset)
  5. the reordered file reordered again is unchanged (stable)
  6. IDs in numeric order, each child under its parent, one badge per anchor
After writing: no new unresolved links, bundle_docs unresolved <= baseline,
sync_trace_badges.py is a no-op, hard links and the sprints junction intact.
On a post-write failure the touched files are restored.
"""
import collections
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import realign_spec_ids as R  # noqa: E402
import sync_trace_badges as S  # noqa: E402
import sync_trace_from_spec as G  # noqa: E402

MOVE, REFS, POST = 'MOVE', 'REFS', 'POST'
REGISTRY = 'REGISTRY'

DEFAULTS = {'prose_owner': {}, 'stack_owner': {}, 'adopt': {}, 'new_anchors': [],
            'titles': {}, 'retired': []}

CONFIG = {
    'SPEC_MAIN.md': REGISTRY,
    'SPEC_ENG.md': {
        # prose heading title (cleaned) -> owner ID, or (MOVE, file, after ID), or REFS
        'prose_owner': {
            'Hardware Cascade Logic': 'ENG-02',
            'Snapdragon 8 Elite (SM8750 Baseline) Benchmark Matrix': 'ENG-02',
            'Scheduling & Preemption Rules': 'RT-01',
            'Mid-Generation Streaming TTS Memory Budget Policy': 'ENG-07',
            'Audio Pipeline Runtime: On-Device Streaming STT': (MOVE, 'SPEC_STT.md', 'STT-02'),
            'Neural Speech Synthesis (TTS)': (MOVE, 'SPEC_TTS.md', 'TTS-03'),
            'On-Device Image Diffusion': REFS,
            'Multimodal Vision Projectors & Omnimodal Execution': REFS,
        },
        # stacked anchor -> ID that gets the lines under the stack
        'stack_owner': {'TTS-03.2': 'ENG-07.2'},
        # titles from the spec text where no heading or label of the ID's own exists
        'titles': {
            'ENG-01': 'Inference Runtimes',
            'ENG-02': 'Hardware Acceleration Backends',
            'ENG-07.2': 'Dynamic Headroom Governor & Pre-Flight Queries',
            'TTS-03.2': 'Additive Multi-Turn Residency',
        },
        # headings replaced on the canonical re-run (their words survive in the titles above)
        'retired': ['Zero-Copy GGUF Native `mmap` & llama.cpp',
                    'Engine Decoupling & Hardware Acceleration Backends',
                    'Restore RAM-Aware Modality Co-Residency'],
    },
}

ID = r'[A-Z]+-\d+(?:\.\d+)*'
HEAD_RE = re.compile(r'^(#{1,6})\s+(.*?)\s*$')
ANCHOR_LINE_RE = re.compile(r'^###### (req-[a-z0-9-]+)\s*$')
BADGE_RE = re.compile(r' ?' + S.BADGE_RE.pattern)
LINKED_RE = re.compile(r'\[`(' + ID + r')`\]\(([^)\s]*)\)')
BACKTICK_RE = re.compile(r'(?<!\[)`(' + ID + r')`(?!\]\()')
GEN_HEAD_RE = re.compile(r'^(' + ID + r') (.+)$')
REF_GROUP_RE = re.compile(
    r'\s*\(\s*(?:(?:\[`' + ID + r'`\]\([^)]*\)|`' + ID + r'`)\s*(?:,|\.\.)?\s*)+\)')
CITE_RE = re.compile(r'\[cite:(?:[^\[\]]|\[[^\]]*\]\([^)]*\)|\[[^\]]*\])*\]')
LABEL_RE = re.compile(r'^\s*(?:[*+-]|\d+\.)\s+\*\*(.+?)\*\*')
CROSS_TITLE = 'Cross-Domain References'
# old section numbers ("6.1 ", "2. "), not quantities ("2.5 GB")
NUMBER_RE = re.compile(r'^\d+(?:\.\d+)*\.?\s+(?!(?:[KMGT]B|ms|s|kHz|Hz|%)\b)')


class Fail(Exception):
    pass


def anchor_of(rid):
    return 'req-' + rid.lower().replace('.', '-')


def id_of(anchor):
    parts = anchor[4:].split('-')
    k = next(i for i, p in enumerate(parts) if p.isdigit())
    return '-'.join(parts[:k]).upper() + '-' + '.'.join(parts[k:])


def key(rid):
    pre, num = rid.rsplit('-', 1)
    return pre, tuple(int(x) for x in num.split('.'))


def depth(rid):
    return rid.rsplit('-', 1)[1].count('.') + 1


def parent(rid):
    pre, num = rid.rsplit('-', 1)
    n = num.split('.')
    return None if len(n) == 1 else pre + '-' + '.'.join(n[:-1])


def strip_badges(text):
    return BADGE_RE.sub('', text)


def clean_title(text):
    t = strip_badges(text)
    t = REF_GROUP_RE.sub('', t)
    # parenthetical ID ranges such as ([`A-01.2`](#..) - [`A-01.6`](#..))
    t = re.sub(r'\s*\((?:[^()]*?\[`?[A-Z]+-\d+(?:\.\d+)*`?\]\([^)]*\))+[^()]*\)', '', t)
    t = NUMBER_RE.sub('', t.strip())
    m = GEN_HEAD_RE.match(t)
    if m:
        t = m.group(2)
    return re.sub(r'\s+', ' ', t).strip().rstrip(':').strip()


def heading_ids(text):
    ids = [m.group(1) for m in LINKED_RE.finditer(text)]
    ids += [m.group(1) for m in BACKTICK_RE.finditer(text)]
    m = GEN_HEAD_RE.match(text)
    if m:
        ids.insert(0, m.group(1))
    return ids


def norm_line(line):
    t = strip_badges(line)
    t = LINKED_RE.sub(lambda m: f'`{m.group(1)}`', t)
    return re.sub(r'\s+', ' ', t).strip()


# ------------------------------------------------------------------ io

def load(path):
    raw = R.read(path)[0]
    bom = raw.startswith(b'\xef\xbb\xbf')
    text = raw.decode('utf-8-sig')
    nl = '\r\n' if '\r\n' in text else '\n'
    return text.replace('\r\n', '\n').split('\n'), nl, bom


def dump(lines, nl, bom):
    data = nl.join(lines).encode('utf-8')
    return (b'\xef\xbb\xbf' if bom else b'') + data


def spec_files():
    return sorted(os.path.join(R.SPEC_DIR, f) for f in os.listdir(R.SPEC_DIR)
                  if f.startswith('SPEC_') and f.endswith('.md'))


def anchor_homes(texts):
    homes = {}
    for path, lines in texts.items():
        for line in lines:
            m = ANCHOR_LINE_RE.match(line)
            if m:
                homes.setdefault(m.group(1), []).append(path)
    return homes


# ------------------------------------------------------------------ parse

class Unit:
    def __init__(self, owner, heading=None, level=None, title=None):
        self.owner = owner          # ID, 'PRE', REFS, (MOVE, file, id) or None (void)
        self.heading = heading      # prose heading text (without #) or None
        self.level = level          # new level of the prose heading
        self.title = title
        self.lines = []


def parse(lines, cfg, here_ids, trace):
    """Split the file into ownership units."""
    units = [Unit('PRE')]
    title_line = None
    dedicated, retired = {}, []
    stack = []          # (old level, new level, owner of prose heading or None)
    fence = False
    cur_id = None
    stacked = []
    i = 0
    while i < len(lines):
        line = lines[i]
        if line.lstrip().startswith('```'):
            fence = not fence
            units[-1].lines.append(line)
            i += 1
            continue
        if fence:
            units[-1].lines.append(line)
            i += 1
            continue
        am = ANCHOR_LINE_RE.match(line)
        if am:
            rid = id_of(am.group(1))
            prev_is_anchor = i > 0 and ANCHOR_LINE_RE.match(lines[i - 1] or '')
            if prev_is_anchor and not units[-1].lines:
                stacked.append(units[-1].owner)
            units.append(Unit(rid))
            cur_id = rid
            i += 1
            continue
        hm = HEAD_RE.match(line)
        if hm and len(hm.group(1)) == 1 and title_line is None:
            title_line = line
            i += 1
            continue
        if hm:
            old = len(hm.group(1))
            text = hm.group(2)
            ids = [r for r in heading_ids(text) if r in here_ids]
            while stack and stack[-1][0] >= old:
                stack.pop()
            forced = None
            if ids:
                follow, j = [], i + 1
                while j < len(lines):
                    s2 = lines[j].strip()
                    a = ANCHOR_LINE_RE.match(s2)
                    if a:
                        follow.append(id_of(a.group(1)))
                    elif s2 and strip_badges(s2).strip():
                        break
                    j += 1
                if not [r for r in ids if r in follow]:
                    # names anchored IDs but no anchor follows: a prose heading of the first
                    forced = ids[0]
                    ids = []
            if ids:
                # requirement heading: replaced by generated per-ID headings
                follow, j = [], i + 1
                while j < len(lines):
                    s = lines[j].strip()
                    a = ANCHOR_LINE_RE.match(s)
                    if a:
                        follow.append(id_of(a.group(1)))
                    elif s and strip_badges(s).strip():
                        break
                    j += 1
                own = [r for r in dict.fromkeys(ids) if r in follow]
                title = clean_title(text)
                # a section title naming several IDs titles the first of them
                # unless that ID already has its own heading (then it retires)
                if title in cfg['retired'] or own[0] in dedicated or own[0] in cfg['titles']:
                    if title not in cfg['titles'].values():
                        retired.append(title)
                else:
                    dedicated[own[0]] = title
                newlvl = depth(own[0]) + 1 if own else 2
                gen = GEN_HEAD_RE.match(text)
                # prose under a canonical `## ID Title` heading belongs to that ID
                stack.append((old, newlvl, gen.group(1) if gen and gen.group(1) in here_ids else None))
                units.append(Unit(None))     # void until the next anchor
                i += 1
                continue
            # prose heading
            title = clean_title(text)
            if title == CROSS_TITLE:
                stack.append((old, 2, REFS))
                units.append(Unit(None))
                i += 1
                continue
            owner = cfg['prose_owner'].get(title, forced)
            enclosing = stack[-1] if stack else None
            if owner is None and old == 2:
                if heading_ids(text):
                    owner = REFS          # names only other files' requirements
                elif cur_id is not None:
                    owner = POST          # closing prose (citations, notes) after the requirements
                else:
                    owner = 'PRE'
            if owner is None:
                owner = enclosing[2] if enclosing and enclosing[2] is not None else (cur_id or 'PRE')
            if owner in ('PRE', POST):
                newlvl = enclosing[1] + (old - enclosing[0]) if enclosing and enclosing[2] == owner else old
            elif isinstance(owner, tuple) or owner == REFS:
                base = enclosing[1] if enclosing and enclosing[2] == owner else 2
                newlvl = base + (old - enclosing[0] if enclosing and enclosing[2] == owner else 1)
            else:
                if enclosing:
                    newlvl = enclosing[1] + (old - enclosing[0])
                else:
                    newlvl = depth(owner) + 2
                newlvl = max(newlvl, depth(owner) + 2)   # always below its owner's heading
            newlvl = min(newlvl, 6)
            stack.append((old, newlvl, owner))
            units.append(Unit(owner, heading=text, level=newlvl, title=title))
            i += 1
            continue
        # content line
        lm = LABEL_RE.match(line)
        if lm:
            for rid in heading_ids(lm.group(1).split(':')[0]):
                if rid in cfg['adopt'] and rid not in [u.owner for u in units]:
                    units.append(Unit(rid))
                    cur_id = rid
                    break
        if line.strip() == '---' or not strip_badges(line).strip():
            if line.strip():   # badge-only line or rule: structural, dropped
                i += 1
                continue
        units[-1].lines.append(line)
        i += 1
    # stacks: lines under a stack go to the last ID unless configured
    for k, u in enumerate(units):
        if u.owner in cfg['stack_owner'] and k > 0 and units[k - 1].owner in stacked + [cfg['stack_owner'][u.owner]]:
            u.owner = cfg['stack_owner'][u.owner]
    return title_line, units, dedicated, retired


# ------------------------------------------------------------------ render

def link_line(line, path, homes, trace):
    if line.lstrip().startswith('|'):
        return line

    def target(rid):
        a = anchor_of(rid)
        if a in homes:
            dest = homes[a]
            if os.path.normcase(dest) == os.path.normcase(path):
                return '#' + a
            return os.path.relpath(dest, os.path.dirname(path)).replace('\\', '/') + '#' + a
        if rid in trace:
            return os.path.relpath(R.TRACE, os.path.dirname(path)).replace('\\', '/') + '#' + a
        return None

    def wrap(m):
        t = target(m.group(1))
        return f'[`{m.group(1)}`]({t})' if t else m.group(0)

    def retarget(m):
        rid, url = m.group(1), m.group(2)
        if '#req-' not in url:
            return m.group(0)
        t = target(rid)
        return f'[`{rid}`]({t})' if t else m.group(0)

    line = strip_badges(line)
    line = LINKED_RE.sub(retarget, line)
    return BACKTICK_RE.sub(wrap, line)


def prose_heading(text, path, homes, trace):
    return link_line(NUMBER_RE.sub('', strip_badges(text).strip()), path, homes, trace).strip()


def tidy(block):
    while block and not block[0].strip():
        block.pop(0)
    while block and not block[-1].strip():
        block.pop()
    return block


def render(path, lines, cfg, homes, trace, req_data):
    """Return (new lines, moved {file: {after_id: [lines]}}, report)."""
    here = {id_of(a) for a, p in homes.items() if os.path.normcase(p) == os.path.normcase(path)}
    here |= set(cfg['adopt']) | set(cfg['new_anchors'])
    # each ID's status block (status line + Tests/Notes/Cites lines) is SPEC-owned and
    # travels verbatim with its anchor
    status, kept, k = {}, [], 0
    while k < len(lines):
        kept.append(lines[k])
        m = ANCHOR_LINE_RE.match(lines[k])
        if m and k + 1 < len(lines):
            sm = G.STATE_RE.search(lines[k + 1])
            if sm and sm.group(2) == anchor_of(id_of(m.group(1))) and not G.VERIF_RE.sub('', strip_badges(lines[k + 1])).strip():
                j = k + 2
                while j < len(lines) and G.is_field_line(lines[j]):
                    j += 1
                status[id_of(m.group(1))] = lines[k + 1:j]
                k = j
                continue
        k += 1
    title_line, units, dedicated, retired = parse(kept, cfg, here, trace)
    for u in units:
        if u.owner is None and any(l.strip() for l in u.lines):
            raise Fail(f'content with no owner: {u.lines[:2]}')
    by_owner = collections.defaultdict(list)
    for u in units:
        by_owner[u.owner if not isinstance(u.owner, tuple) else ('MOVE',) + u.owner[1:]].append(u)

    def body(owner, part=None):
        out = []
        for u in by_owner.get(owner, []):
            if part is not None:
                # plain body lines lead; prose sections keep their side of the children
                early = u.heading is None or units.index(u) < part[0]
                if early != part[1]:
                    continue
            blk = []
            if u.heading is not None:
                blk.append('#' * u.level + ' ' + prose_heading(u.heading, path, homes, trace))
                blk.append('')
            blk += tidy(list(u.lines))
            blk = tidy(blk)
            if blk:
                out += blk + ['']
        return out

    # link mentions outside fences
    for u in units:
        fence = False
        for k, l in enumerate(u.lines):
            if l.lstrip().startswith('```'):
                fence = not fence
                continue
            if not fence:
                u.lines[k] = link_line(l, path, homes, trace)

    ids = sorted(here, key=key)
    domain = [r for r in ids if r.startswith(cfg['domain'] + '-')]
    cross = [r for r in ids if r not in domain]
    for r in ids:
        p = parent(r)
        if p and p not in here:
            raise Fail(f'{r}: parent {p} has no anchor in {os.path.basename(path)}')

    def title_for(r):
        if r in cfg['titles']:
            return cfg['titles'][r]
        if r in dedicated:
            return dedicated[r]
        for u in by_owner.get(r, []):
            for l in u.lines:
                if l.strip():
                    m = LABEL_RE.match(l)
                    if m:
                        t = clean_title(m.group(1))
                        if t:
                            return t
                    break
            break
        # a list label or a heading elsewhere in this file that names the ID
        for l in lines:
            m = LABEL_RE.match(l) or HEAD_RE.match(l)
            if not m or ANCHOR_LINE_RE.match(l):
                continue
            text = strip_badges(m.group(1) if LABEL_RE.match(l) else m.group(2))
            label = text.split(':')[0] if LABEL_RE.match(l) else text
            if heading_ids(label) == [r]:
                t = clean_title(re.sub(r'\(\s*\[?`?[A-Z]+-\d[^)]*\)', '', label))
                if t and not GEN_HEAD_RE.match(t):
                    return t
        # the ID's SPEC_MAIN registry row: `*   [`ID`](...) badge: Title (detail).`
        for l in load(os.path.join(R.SPEC_DIR, 'SPEC_MAIN.md'))[0]:
            m = REG_ROW_RE.match(l)
            if m and (m.group(1) or m.group(2)) == r:
                text = re.sub(r'^:\s*(\*\*[^*]*\*\*\s*)?', '', strip_badges(m.group(3)).strip())
                text = re.sub(r'\s*\(`[^`()]*`\)', '', text)
                t = clean_title(re.split(r' \(|\[cite:|\.$', text)[0])
                if t:
                    return t
        raise Fail(f'{r}: no title in the spec text (add one to CONFIG titles, taken from the spec)')

    out = [title_line, '']
    out += tidy(body('PRE'))
    if out[-1] != '':
        out.append('')
    first = True

    def first_unit(r):
        idx = [k for k, u in enumerate(units) if isinstance(u.owner, str) and
               (u.owner == r or u.owner.startswith(r + '.'))]
        return min(idx) if idx else len(units)

    def emit(r):
        nonlocal first
        if depth(r) == 1:
            if not first:
                out.extend(['---', ''])
            first = False
        out.append('#' * (depth(r) + 1) + f' {r} {title_for(r)}')
        out.append(f'###### {anchor_of(r)}')
        info = req_data.get(r)
        if r in status:
            out.extend(status[r])
        elif info and info.get('state') in S.STATE_BADGES:
            out.append(S.make_badge(r, info, '../TRACE.md'))
        kids = [c for c in ids if parent(c) == r]
        split = min([first_unit(c) for c in kids], default=len(units))
        pre = body(r, (split, True))
        if pre and pre[0].startswith('#'):
            out.append('')
        out.extend(pre if pre else [''])
        for c in kids:
            emit(c)
        post = body(r, (split, False))
        out.extend(post)

    for r in domain + cross:
        if parent(r) is None or parent(r) not in here:
            emit(r)
    if by_owner.get(REFS):
        out += ['---', '', f'## {CROSS_TITLE}', '']
        out += body(REFS)
    if by_owner.get(POST):
        out += ['---', '']
        out += body(POST)
    out = tidy(out) + ['']
    moved = {}
    for owner, us in by_owner.items():
        if isinstance(owner, tuple):
            moved.setdefault(owner[1], {}).setdefault(owner[2], []).extend(us)
    return out, moved, dedicated, retired, by_owner


def insert_moved(path, lines, after_id, units, homes, trace):
    """Append moved units at the end of after_id's section (before its next `##`)."""
    anchor = anchor_of(after_id)
    k = next((i for i, l in enumerate(lines) if l.strip() == f'###### {anchor}'), None)
    if k is None:
        raise Fail(f'{os.path.basename(path)}: no anchor {anchor} to receive moved text')
    j = k + 1
    fence = False
    while j < len(lines):
        if lines[j].lstrip().startswith('```'):
            fence = not fence
        if not fence and re.match(r'^#{1,2} ', lines[j]):
            break
        j += 1
    while j > k + 1 and (not lines[j - 1].strip() or lines[j - 1].strip() == '---'):
        j -= 1
    block = ['']
    for u in units:
        if u.heading is not None:
            block += ['#' * u.level + ' ' + prose_heading(u.heading, path, homes, trace), '']
        fence = False
        body = []
        for l in u.lines:
            if l.lstrip().startswith('```'):
                fence = not fence
            body.append(l if fence or l.lstrip().startswith('```') else link_line(l, path, homes, trace))
        block += tidy(body) + ['']
    return lines[:j] + block[:-1] + lines[j:]


# ------------------------------------------------------------------ checks

def content_multiset(all_lines):
    c = collections.Counter()
    for lines in all_lines:
        fence = False
        for l in lines:
            if l.lstrip().startswith('```'):
                fence = not fence
                c['```' + l.strip()] += 1
                continue
            if not fence and (HEAD_RE.match(l) or l.strip() == '---'):
                continue
            n = norm_line(l) if not fence else l.rstrip()
            if n:
                c[n] += 1
    return c


def blocks(all_lines):
    c = collections.Counter()
    for lines in all_lines:
        fence, cur, table = False, [], []
        for l in lines + ['']:
            if l.lstrip().startswith('```'):
                cur.append(l)
                if fence:
                    c['F\n' + '\n'.join(cur)] += 1
                    cur = []
                fence = not fence
                continue
            if fence:
                cur.append(l)
                continue
            if l.lstrip().startswith('|'):
                table.append(l)
            elif table:
                c['T\n' + '\n'.join(table)] += 1
                table = []
    return c


def heading_titles(lines):
    out, fence = [], False
    for l in lines:
        if l.lstrip().startswith('```'):
            fence = not fence
            continue
        m = None if fence else HEAD_RE.match(l)
        if m and not ANCHOR_LINE_RE.match(l):
            out.append(clean_title(m.group(2)))
    return out


def structure_flags(lines, req_data):
    flags, ids, sect = [], [], None
    secs = {}
    fence = False
    badges = collections.Counter()
    for k, l in enumerate(lines):
        if l.lstrip().startswith('```'):
            fence = not fence
        if fence:
            continue
        for a in ([] if l.lstrip().startswith('|') else S.BADGE_RE.findall(l)):
            badges[a] += 1
        if l.startswith('## '):
            sect = l
        m = ANCHOR_LINE_RE.match(l)
        if m:
            r = id_of(m.group(1))
            ids.append(r)
            secs[r] = sect
            want = '#' * (depth(r) + 1) + f' {r} '
            if not lines[k - 1].startswith(want):
                flags.append(f'{r}: heading above anchor is not "{want.strip()}"')
            nxt = lines[k + 1] if k + 1 < len(lines) else ''
            if r in req_data and S.BADGE_RE.findall(nxt) != [m.group(1)]:
                flags.append(f'{r}: badge line missing after anchor')
    for a, b in zip(ids, ids[1:]):
        if a.split('-')[0] == b.split('-')[0] and key(b) < key(a):
            flags.append(f'out of order: {b} after {a}')
    for r in ids:
        p = parent(r)
        if p and p not in secs:
            flags.append(f'{r}: missing parent {p}')
        top = r.split('.')[0]
        if top in secs and secs[r] != secs[top]:
            flags.append(f'{r}: not under its top-level section')
    for a, n in badges.items():
        if n > 1:
            flags.append(f'badge for {a} appears {n}x')
        if a not in {anchor_of(r) for r in ids}:
            flags.append(f'badge for foreign/unanchored {a}')
    return flags


# ------------------------------------------------------------------ slugs

def old_slug_map(path, old_lines, new_lines, dedicated_old, moved_targets):
    """Old heading slug -> (file, new fragment) for slugs that disappear."""
    old_text, new_text = '\n'.join(old_lines), '\n'.join(new_lines)
    new_slugs = set(R.heading_slugs(new_text))
    mapping = {}
    slugs = R.heading_slugs(old_text)
    heads = []
    fence = False
    for l in old_lines:
        if l.lstrip().startswith('```'):
            fence = not fence
            continue
        m = None if fence else R.HEADING_RE.match(l)
        if m:
            heads.append(m.group(2))
    assert len(heads) == len(slugs)
    new_by_title = {}
    for ns, nt in zip(R.heading_slugs(new_text), heading_titles_raw(new_lines)):
        new_by_title.setdefault(clean_title(nt), ns)
    for slug, text in zip(slugs, heads):
        if slug in new_slugs or slug.startswith('req-'):
            continue
        title = clean_title(text)
        if title in moved_targets:
            mapping[slug] = moved_targets[title]
            continue
        rid = dedicated_old.get(slug)
        if rid:
            mapping[slug] = (path, anchor_of(rid))
            continue
        # prose heading whose slug changed (new level/link form): same title
        cand = new_by_title.get(clean_title(text))
        if cand:
            mapping[slug] = (path, cand)
        else:
            raise Fail(f'no new target for old heading slug #{slug}')
    return mapping


def first_ids_by_slug(lines, here):
    """Old heading slug -> first anchored ID that follows that heading."""
    out = {}
    slugs = R.heading_slugs('\n'.join(lines))
    k = 0
    fence = False
    for i, l in enumerate(lines):
        if l.lstrip().startswith('```'):
            fence = not fence
            continue
        if fence or not R.HEADING_RE.match(l):
            continue
        slug = slugs[k]
        k += 1
        for l2 in lines[i + 1:]:
            m = ANCHOR_LINE_RE.match(l2)
            if m:
                out[slug] = id_of(m.group(1))
                break
    return out


def rewrite_links(files, slug_maps, moved_anchor_to):
    """slug_maps: {abs spec path: {old slug: (dest path, frag)}}; moved: {anchor: dest path}."""
    changes = {}
    for path in R.md_files(files):
        raw, text = R.read(path)
        if text is None:
            continue

        def repl(m):
            target, frag = m.group(1), m.group(2)
            if target.startswith(('http:', 'https:', 'mailto:')):
                return m.group(0)
            dest = path if target == '' else R.link_dest(path, target)
            nd = None
            for spec, mp in slug_maps.items():
                if os.path.normcase(dest) == os.path.normcase(spec) and frag in mp:
                    nd = mp[frag]
            if frag in moved_anchor_to and os.path.normcase(dest) != os.path.normcase(moved_anchor_to[frag]):
                if dest.endswith('.md') and os.path.basename(dest).startswith('SPEC_'):
                    nd = (moved_anchor_to[frag], frag)
            if nd is None:
                return m.group(0)
            new_dest, new_frag = nd
            if os.path.normcase(new_dest) == os.path.normcase(path):
                new_target = ''
            else:
                base = os.path.dirname(path)
                new_target = os.path.relpath(new_dest, base).replace('\\', '/')
                # bindx-plan files are viewed through bindx-platform
                if path.startswith(R.PLAN + os.sep) and not os.path.exists(os.path.normpath(os.path.join(base, new_target))):
                    pbase = os.path.join(R.PLATFORM, os.path.relpath(base, R.PLAN))
                    new_target = os.path.relpath(new_dest, pbase).replace('\\', '/')
            return f']({new_target}#{new_frag})'

        new = R.LINK_RE.sub(repl, text)
        if new != text:
            changes[path] = new
    return changes


# ------------------------------------------------------------------ main

def main():
    if len(sys.argv) != 2 or not os.path.isfile(os.path.join(R.SPEC_DIR, sys.argv[1])):
        print('usage: reorder_spec.py SPEC_<NAME>.md')
        return 2
    name = sys.argv[1]
    cfg = CONFIG.get(name, {})
    if cfg != REGISTRY:
        cfg = {**DEFAULTS, 'domain': R.PREFIX_FOR_FILE[name], **cfg}
    if cfg == REGISTRY:
        return rebuild_registry()
    target = os.path.join(R.SPEC_DIR, name)
    req_data = S.parse_trace()
    trace = set(req_data)
    files = R.scope_files()

    specs = spec_files()
    loaded = {p: load(p) for p in specs}
    texts = {p: v[0] for p, v in loaded.items()}
    homes_list = anchor_homes(texts)
    dup = {a: p for a, p in homes_list.items() if len(p) > 1}
    if dup:
        raise Fail(f'duplicate anchors before: {dup}')
    homes = {a: p[0] for a, p in homes_list.items()}
    # adopted anchors move here
    for rid in list(cfg['adopt']) + cfg['new_anchors']:
        homes[anchor_of(rid)] = target

    baseline_broken = R.broken_links(files)
    baseline_bundle = R.bundle_unresolved()
    print(f'baseline: {len(baseline_broken)} unresolved links, bundle {baseline_bundle}')

    new = dict(texts)
    # remove adopted anchors (and their status badges) from their old files
    for rid, src in cfg['adopt'].items():
        sp = os.path.join(R.SPEC_DIR, src)
        a = anchor_of(rid)
        out = []
        rel = os.path.relpath(target, os.path.dirname(sp)).replace('\\', '/')
        for l in new[sp]:
            if l.strip() == f'###### {a}':
                continue
            l = re.sub(r' ?\[!\[\]\([^)]*\)\]\((?:\.\./)*TRACE\.md#' + re.escape(a) + r'\)', '', l)
            l = l.replace(f'[`{rid}`](#{a})', f'[`{rid}`]({rel}#{a})')
            out.append(l)
        new[sp] = out

    old_target = texts[target]
    here_old = {id_of(a) for a, p in homes_list.items() if p[0] == target}
    follow = first_ids_by_slug(old_target, here_old)
    out, moved, dedicated, retired, by_owner = render(target, old_target, cfg, homes, trace, req_data)
    new[target] = out
    moved_targets = {}
    for fname, per in moved.items():
        dp = os.path.join(R.SPEC_DIR, fname)
        for after_id, units in per.items():
            new[dp] = insert_moved(dp, new[dp], after_id, units, homes, trace)
            for u in units:
                if u.heading is not None:
                    moved_targets[u.title] = (dp, None)
    for t, (dp, _) in list(moved_targets.items()):
        hs = R.heading_slugs('\n'.join(new[dp]))
        heads = [clean_title(h) for h in heading_titles_raw(new[dp])]
        moved_targets[t] = (dp, hs[heads.index(t)])

    # ---------------- verification (nothing written yet)
    touched = [p for p in specs if new[p] != texts[p]]
    problems = []
    before_c = content_multiset([texts[p] for p in touched])
    after_c = content_multiset([new[p] for p in touched])
    if before_c != after_c:
        lost = before_c - after_c
        extra = after_c - before_c
        problems.append(f'content multiset differs: lost {list(lost.items())[:5]} extra {list(extra.items())[:5]}')
    a_before = collections.Counter(m.group(1) for p in specs for l in texts[p] for m in [ANCHOR_LINE_RE.match(l)] if m)
    a_after = collections.Counter(m.group(1) for p in specs for l in new[p] for m in [ANCHOR_LINE_RE.match(l)] if m)
    added = collections.Counter(anchor_of(r) for r in cfg['new_anchors'])
    if a_before + added != a_after or any(n != 1 for n in a_after.values()):
        problems.append(f'anchor set changed: -{a_before - a_after} +{a_after - a_before}')
    old_titles = collections.Counter(heading_titles(old_target)[1:])
    new_titles = collections.Counter(t for p in specs for t in heading_titles(new.get(p, texts[p])))
    missing = old_titles - new_titles - collections.Counter(cfg['retired'])
    if missing:
        problems.append(f'heading titles lost: {dict(missing)}')
    # configured titles not present any more (canonical re-run) are fine
    if sorted(retired) != sorted(t for t in cfg['retired'] if t in old_titles):
        problems.append(f'retired section titles {retired} != configured {cfg["retired"]}')
    if blocks([texts[p] for p in touched]) != blocks([new[p] for p in touched]):
        problems.append('a fenced block or table changed')
    again, _m, _d, _r, _b = render(target, out, cfg, {**homes}, trace, req_data)
    if again != out:
        diff = [(i, a, b) for i, (a, b) in enumerate(zip(out, again)) if a != b][:3]
        problems.append(f'not stable on a second run: {diff} len {len(out)} vs {len(again)}')
    problems += [f'{name}: {f}' for f in structure_flags(out, req_data)]
    if os.environ.get('REORDER_DUMP'):
        for p in touched:
            with open(os.path.join(os.environ['REORDER_DUMP'], os.path.basename(p)), 'w', encoding='utf-8') as f:
                f.write('\n'.join(new[p]))
    if problems:
        for p in problems:
            print('FAIL', p)
        return 1
    print(f'pre-write checks OK: {sum(before_c.values())} content lines kept, '
          f'{len(a_after)} anchors, retired titles {retired}')

    # ---------------- write
    slug_maps = {}
    slug_maps[target] = old_slug_map(target, old_target, out, follow, moved_targets)
    for p in touched:
        if p == target:
            continue
        old_s, new_s = set(R.heading_slugs('\n'.join(texts[p]))), set(R.heading_slugs('\n'.join(new[p])))
        old_s = {s for s in old_s if not s.startswith('req-')}
        if old_s - new_s:
            problems.append(f'{os.path.basename(p)}: slugs vanished {old_s - new_s}')
    moved_anchor_to = {anchor_of(r): target for r in cfg['adopt']}
    originals = {}
    for p in touched:
        originals[p] = R.read(p)[0]
        R.write_in_place(p, dump(new[p], loaded[p][1], loaded[p][2]))
    link_changes = rewrite_links(files, slug_maps, moved_anchor_to)
    for p in S.planning_markdown_files():
        if p not in originals and os.path.isfile(p):
            originals[p] = R.read(p)[0]
    for p, text in link_changes.items():
        if p not in originals:
            originals[p] = R.read(p)[0]
        R.write_in_place(p, text.encode('utf-8'))
    # requirement links in planning docs follow the anchors (sync's own rule)
    S.link_requirement_ids(req_data)
    R._CACHE.clear()
    print(f'wrote {len(touched)} spec files; rewrote heading/anchor links in {len(link_changes)} files')
    for p in sorted(link_changes):
        print('  links:', os.path.relpath(p, R.REPOS_ROOT))

    return post_write(files, baseline_broken, baseline_bundle, originals, problems)


def post_write(files, baseline_broken, baseline_bundle, originals, problems):
    # TRACE is generated from SPEC: regenerate it for the new SPEC order
    if G.TRACE not in originals:
        originals[G.TRACE] = R.read(G.TRACE)[0]
    if G.main_generate() != 0:
        problems.append('TRACE could not be generated from SPEC')
    R._CACHE.clear()
    broken = R.broken_links(files)
    new_broken = broken - baseline_broken
    if new_broken:
        problems.append(f'new unresolved links: {sorted(new_broken)[:10]}')
    bundle = R.bundle_unresolved()
    if bundle > baseline_bundle:
        problems.append(f'bundle unresolved {bundle} > {baseline_bundle}')
    problems += R.check_links_and_junction()
    sync = R.sync_is_noop()
    if sync:
        problems.append(f'sync_trace_badges.py not a no-op: {sync}')
    if problems:
        for p in problems:
            print('FAIL', p)
        for p, raw in originals.items():
            R.write_in_place(p, raw)
        print('restored all touched files')
        return 1
    print(f'post-write checks OK: unresolved links {len(broken)} (baseline {len(baseline_broken)}), '
          f'bundle {bundle} (baseline {baseline_bundle}), hard links + junction OK, sync no-op')
    return 0


def heading_titles_raw(lines):
    out, fence = [], False
    for l in lines:
        if l.lstrip().startswith('```'):
            fence = not fence
            continue
        m = None if fence else R.HEADING_RE.match(l)
        if m:
            out.append(m.group(2))
    return out


# ------------------------------------------------------------------ registry

REG_ROW_RE = re.compile(r'^\*\s+(?:\[`(' + ID + r')`\]\([^)]*\)|`(' + ID + r')`)(.*)$')
GROUP_RE = re.compile(r'^### Domain: .*\(`([A-Z]+)`\)\s*$')
# a group heading per spec file; SPEC_MAIN keeps one group per domain it anchors
NEW_GROUPS = {
    'SPEC_IMAGE.md': ('IMG', '### Domain: On-Device Image Generation (`IMG`)', 'TTS'),
    'SPEC_VISION.md': ('VIS', '### Domain: Vision Understanding (`VIS`)', 'IMG'),
    'SPEC_VOICE.md': ('VOICE', '### Domain: Full-Duplex Voice Session (`VOICE`)', 'VIS'),
    'SPEC_RUNTIME.md': ('RT', '### Domain: Runtime Process & Scheduling (`RT`)', 'ENG'),
}
# rows written by the old registry rebuild; converted to normal rows
LEGACY_NOTE = '**Legacy ID (no TRACE row), pending retirement.**'


def registry_span(lines):
    start = next(i for i, l in enumerate(lines) if l.startswith('## ') and 'Master Requirement Registry' in l)
    end = next(i for i in range(start + 1, len(lines)) if lines[i].startswith('## '))
    while end > start and (not lines[end - 1].strip() or lines[end - 1].strip() == '---'):
        end -= 1
    return start, end


def top_level_homes():
    """Top-level requirement ID -> spec file holding its anchor (SPEC_GAP excluded)."""
    homes = {}
    for path in spec_files():
        if os.path.basename(path) == 'SPEC_GAP.md':
            continue
        for l in load(path)[0]:
            m = ANCHOR_LINE_RE.match(l)
            if m:
                rid = id_of(m.group(1))
                if '.' not in rid.rsplit('-', 1)[1] or os.path.basename(path) == 'SPEC_MAIN.md':
                    homes[rid] = path
    return homes


def registry_problems():
    """Every registry row links its ID to the exact anchor in the right file;
    every top-level anchored ID has exactly one row."""
    main = os.path.join(R.SPEC_DIR, 'SPEC_MAIN.md')
    lines = load(main)[0]
    start, end = registry_span(lines)
    homes = top_level_homes()
    problems, seen = [], collections.Counter()
    for l in lines[start:end]:
        if not l.startswith('*'):
            continue
        m = REG_ROW_RE.match(l)
        if not m:
            problems.append(f'registry row without a requirement ID: {l[:60]}')
            continue
        rid = m.group(1) or m.group(2)
        seen[rid] += 1
        if m.group(2):
            problems.append(f'registry row {rid} is not a link')
            continue
        url = re.match(r'^\*\s+\[`[^`]+`\]\(([^)]*)\)', l).group(1)
        home = homes.get(rid)
        want = None if home is None else (
            '#' + anchor_of(rid) if os.path.normcase(home) == os.path.normcase(main)
            else os.path.basename(home) + '#' + anchor_of(rid))
        if url != want:
            problems.append(f'registry row {rid} links {url}, expected {want}')
    for rid in homes:
        if seen[rid] != 1:
            problems.append(f'registry has {seen[rid]} rows for {rid}')
    return problems


def rebuild_registry():
    files = R.scope_files()
    req_data = S.parse_trace()
    main = os.path.join(R.SPEC_DIR, 'SPEC_MAIN.md')
    lines, nl, bom = load(main)
    start, end = registry_span(lines)
    homes = top_level_homes()
    baseline_broken = R.broken_links(files)
    baseline_bundle = R.bundle_unresolved()
    before_problems = registry_problems()
    print(f'baseline: {len(baseline_broken)} unresolved links, bundle {baseline_bundle}, '
          f'{len(before_problems)} registry problems')

    head, groups, order, rows = [], {}, [], {}
    cur, pending, last = None, [], None
    for l in lines[start + 1:end]:
        g = GROUP_RE.match(l)
        if g:
            cur = g.group(1)
            groups[cur] = l
            order.append(cur)
            continue
        if cur is None:
            head.append(l)
            continue
        if ANCHOR_LINE_RE.match(l):
            pending.append(l)
            continue
        m = REG_ROW_RE.match(l)
        if m:
            rid = m.group(1) or m.group(2)
            if rid in rows:
                raise Fail(f'duplicate registry row {rid}')
            rows[rid] = (pending, m.group(3), [])
            last = rid
            pending = []
        elif l.startswith('    ') and l.strip() and rows:
            rows[last][2].append(l)  # indented TRACE field lines (Tests / Notes / Cites)
        elif l.strip():
            raise Fail(f'unexpected registry line: {l[:80]}')
    if pending:
        raise Fail('anchor line not followed by a registry row')
    for rid in rows:
        if rid not in homes:
            raise Fail(f'registry row {rid} has no anchor in docs/spec')

    file_domain = {}
    for path in spec_files():
        base = os.path.basename(path)
        if base in NEW_GROUPS:
            file_domain[base] = NEW_GROUPS[base][0]
        elif base not in ('SPEC_MAIN.md', 'SPEC_GAP.md'):
            file_domain[base] = R.PREFIX_FOR_FILE.get(base)
    for base, (dom, heading, after) in NEW_GROUPS.items():
        if dom not in groups:
            groups[dom] = heading
            order.insert(order.index(after) + 1, dom)

    def group_of(rid):
        base = os.path.basename(homes[rid])
        return rid.split('-')[0] if base == 'SPEC_MAIN.md' else file_domain[base]

    added, legacy = [], []
    for rid in homes:
        info = req_data.get(rid)
        if rid in rows and LEGACY_NOTE not in rows[rid][1]:
            continue
        if not info:
            raise Fail(f'{rid} has no TRACE row: give it a status in SPEC and run sync_trace_from_spec.py')
        text = clean_title(CITE_RE.sub('', info['summary']).strip())
        new = ' ' + S.make_badge(rid, info, '../TRACE.md') + ': ' + text + '.'
        if rid in rows:  # former legacy row becomes a normal row
            legacy.append((rid, rows[rid][1]))
            rows[rid] = (rows[rid][0], new, rows[rid][2])
        else:
            rows[rid] = ([], new, [])
            added.append(rid)

    by_group = collections.defaultdict(list)
    for rid in rows:
        g = group_of(rid)
        if g not in groups:
            raise Fail(f'no registry group for {rid} ({os.path.basename(homes[rid])})')
        by_group[g].append(rid)

    out = [lines[start]] + head
    while out and not out[-1].strip():
        out.pop()
    for g in order:
        ids = sorted(by_group.get(g, []), key=lambda r: (r.split('-')[0] != g, key(r)))
        if not ids:
            raise Fail(f'registry group {g} would be empty')
        out += ['', groups[g]]
        for rid in ids:
            anchors, rest, cont = rows[rid]
            home = homes[rid]
            url = ('#' + anchor_of(rid) if os.path.normcase(home) == os.path.normcase(main)
                   else os.path.basename(home) + '#' + anchor_of(rid))
            out += anchors + [f'*   [`{rid}`]({url}){rest}'] + cont
    new_lines = lines[:start] + out + lines[end:]

    # verification before writing
    problems = []
    def bodies(ls):
        c = collections.Counter()
        for l in ls:
            m = REG_ROW_RE.match(l)
            if m:
                c[(m.group(1) or m.group(2)) + m.group(3)] += 1
            elif l.strip() and not GROUP_RE.match(l):
                c[l] += 1
        return c
    old_b, new_b = bodies(lines), bodies(new_lines)
    gained = new_b - old_b
    expected = collections.Counter(rid + rows[rid][1] for rid in added + [r for r, _ in legacy])
    dropped = collections.Counter(rid + old for rid, old in legacy)
    if old_b - new_b != dropped or gained != expected:
        problems.append(f'registry content changed: lost {dict(old_b - new_b)} extra {dict(gained - expected)}')
    if lines[:start] != new_lines[:start] or lines[end:] != new_lines[len(new_lines) - (len(lines) - end):]:
        problems.append('lines outside the registry changed')
    if problems:
        for p in problems:
            print('FAIL', p)
        return 1
    originals = {main: R.read(main)[0]}
    R.write_in_place(main, dump(new_lines, nl, bom))
    after = registry_problems()
    if after:
        problems += [f'registry: {p}' for p in after]
    rows_total = len(rows)
    print(f'registry rebuilt: {rows_total} rows, all linked; added {len(added)} from TRACE {added}, '
          f'{len(legacy)} legacy rows made normal {[r for r, _ in legacy]}')
    return post_write(files, baseline_broken, baseline_bundle, originals, problems)


if __name__ == '__main__':
    try:
        sys.exit(main())
    except Fail as e:
        print('FAIL', e)
        sys.exit(1)
