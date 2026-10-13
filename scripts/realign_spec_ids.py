#!/usr/bin/env python3
"""Realign requirement IDs with their SPEC_* file (docs/spec/id_map.csv).

No parameters. Each run applies the FIRST batch in id_map.csv that still has
pending rename rows, one ID at a time, verifies after every ID, and stops on
the first failure (that ID's edits are restored in place). It never commits:
the pilot is committed alone on master; the rest runs on a feature branch that
is squashed. Rollback after a run is git (then run bindx-plan/relink.ps1).

Per ID (OLD -> NEW) it rewrites, across the tracked files of bindx-platform,
bindx-plan and bindx-open (each physical file once, so hard links and the
docs/sprints junction are not edited twice):
  * the ID token            ENG-07.4      (not ENG-07.4.1, not XENG-07.4)
  * the anchor              req-eng-07-4  (not req-eng-07-4-1)
  * the underscore log tag  ENG_07_4      (TEST_ENG_07_4_X; not ENG_07_4_1)
  * heading-slug links whose heading text contained the ID
  * the TRACE Domain cell of the row (set to the new prefix)
through two phases with temporary tokens, so A->B / B->C swaps and prefix
overlaps cannot collide. Files are written in place (same file handle, same
bytes otherwise) so hard links survive; BOM and line endings are untouched.

Verification after each ID:
  1. no OLD token / anchor / underscore tag / temp token left in scope
  2. exactly one `###### req-new` heading in docs/spec and one TRACE row
  3. no new unresolved markdown links (baseline taken before the run)
  4. sync_trace_badges.py on a temp copy changes nothing
  5. bundle_docs.py --no-sync into a temp file: unresolved links <= baseline
  6. every bindx-plan/manifest.txt pair still shares one file id; the
     docs/sprints junction still points into bindx-plan
  7. if code changed: gradle unit tests of the touched modules
"""
import csv
import os
import re
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
PLATFORM = os.path.normpath(os.path.join(HERE, '..'))
REPOS_ROOT = os.path.dirname(PLATFORM)
PLAN = os.path.join(REPOS_ROOT, 'bindx-plan')
OPEN = os.path.join(REPOS_ROOT, 'bindx-open')
REPOS = [PLATFORM, PLAN, OPEN]
MAP_PATH = os.path.join(PLATFORM, 'docs', 'spec', 'id_map.csv')
SPEC_DIR = os.path.join(PLATFORM, 'docs', 'spec')
TRACE = os.path.join(PLATFORM, 'docs', 'TRACE.md')

TEXT_EXT = ('.md', '.kt', '.kts', '.java', '.aidl', '.cpp', '.h', '.hpp', '.c',
            '.py', '.ps1', '.sh', '.txt', '.gradle', '.toml', '.xml', '.json')
SKIP_NAMES = {'BINDX_ALL_DOCS.md', 'id_map.csv', 'realign_spec_ids.py', 'test_realign_spec_ids.py'}
PREFIX_FOR_FILE = {
    'SPEC_ACT.md': 'ACT', 'SPEC_AST.md': 'AST', 'SPEC_ENG.md': 'ENG',
    'SPEC_IPC.md': 'IPC', 'SPEC_SEC.md': 'SEC', 'SPEC_SPOKE.md': 'SPOKE',
    'SPEC_STT.md': 'STT', 'SPEC_TTS.md': 'TTS', 'SPEC_VISION.md': 'VIS',
    'SPEC_VOICE.md': 'VOICE', 'SPEC_IMAGE.md': 'IMG', 'SPEC_INSPECTOR.md': 'INSP',
    'SPEC_RUNTIME.md': 'RT', 'SPEC_INFRA.md': 'INFRA',
    'IMAGE_ROADMAP.md': 'IRM',
}
TMP_RE = re.compile(r'\u27e6RID:\d+\u27e7|rid-tmp-\d+|RIDTMP_\d+')


class Failure(Exception):
    pass


# ---------------------------------------------------------------- patterns

def token_re(rid):
    return re.compile(r'(?<![A-Za-z0-9_.-])' + re.escape(rid) + r'(?![0-9]|\.[0-9])')


def anchor_of(rid):
    return 'req-' + rid.lower().replace('.', '-')


def anchor_re(rid):
    return re.compile(r'(?<![a-z0-9-])' + re.escape(anchor_of(rid)) + r'(?![0-9]|-[0-9])')


def under_of(rid):
    return rid.replace('-', '_').replace('.', '_')


def under_re(rid):
    return re.compile(r'(?<![A-Za-z0-9])' + re.escape(under_of(rid)) + r'(?![0-9]|_[0-9])')


def slugify_gh(title):
    t = re.sub(r'\[!\[.*?\]\(.*?\)\]\(.*?\)', '', title)
    t = re.sub(r'!\[.*?\]\(.*?\)', '', t)
    t = re.sub(r'\[(.*?)\]\(.*?\)', r'\1', t)
    s = t.lower().strip()
    s = re.sub(r'[^\w\s-]', '', s)
    return re.sub(r'\s', '-', s)


HEADING_RE = re.compile(r'^(#{1,6})\s+(.+?)\s*$', re.M)
LINK_RE = re.compile(r'(?<!\!)\]\(([^)\s#]*)#([^)\s]+)\)')


def heading_slugs(text):
    seen, out = {}, []
    in_fence = False
    for line in text.split('\n'):
        if line.lstrip().startswith('```'):
            in_fence = not in_fence
            continue
        m = None if in_fence else HEADING_RE.match(line.rstrip('\r'))
        if not m:
            continue
        base = slugify_gh(m.group(2))
        n = seen.get(base, 0)
        seen[base] = n + 1
        out.append(base if n == 0 else f'{base}-{n}')
    return out


def collapse_dashes(slug):
    return re.sub(r'-+', '-', slug)


def anchors_in(text):
    """Anchors the checker accepts: exact GitHub heading slugs and id=/name=
    attributes. The collapsed single-dash form of a slug is rejected."""
    found = set(heading_slugs(text))
    found |= set(re.findall(r'(?:id|name)=["\']([^"\']+)["\']', text))
    return found


# ---------------------------------------------------------------- files

def git(repo, *args):
    return subprocess.run(['git', '-C', repo, *args], capture_output=True, text=True, check=True).stdout


def scope_files():
    """Tracked text files of the three repos, one path per physical file."""
    seen, files = set(), []
    for repo in REPOS:
        if not os.path.isdir(repo):
            continue
        for rel in git(repo, 'ls-files', '-z').split('\0'):
            if not rel:
                continue
            path = os.path.normpath(os.path.join(repo, rel))
            name = os.path.basename(path)
            if name in SKIP_NAMES or not (name.endswith(TEXT_EXT) or name == 'CMakeLists.txt'):
                continue
            if not os.path.isfile(path):  # submodules (e.g. llama.cpp) are directories
                continue
            try:
                st = os.stat(path)
            except OSError:
                continue
            key = (st.st_dev, st.st_ino)
            if key in seen:
                continue
            seen.add(key)
            files.append(path)
    # bindx-platform/docs/sprints is a junction into bindx-plan; its files are
    # tracked (and listed) through bindx-plan, so nothing is missed here.
    return files


_CACHE = {}  # file id -> (raw, text); filled once per run, updated by every write.
# Keyed by file id so both names of a hard link share one entry.


def _decode(raw):
    try:
        return raw, raw.decode('utf-8')
    except UnicodeDecodeError:
        return raw, None


def read(path):
    key = file_id(path)
    if key not in _CACHE:
        with open(path, 'rb') as f:
            _CACHE[key] = _decode(f.read())
    return _CACHE[key]


def write_in_place(path, data):
    """Overwrite the existing file (same file id), never replace it."""
    with open(path, 'r+b') as f:
        f.seek(0)
        f.write(data)
        f.truncate()
    _CACHE[file_id(path)] = _decode(data)


def md_files(files):
    return [p for p in files if p.endswith('.md')]


def link_dest(path, target):
    """Resolve a relative link. bindx-plan files are viewed through their
    bindx-platform location (hard link / junction), where docs/spec exists."""
    dest = os.path.normpath(os.path.join(os.path.dirname(path), target))
    if not os.path.exists(dest) and path.startswith(PLAN + os.sep):
        alt = os.path.normpath(os.path.join(PLATFORM, os.path.relpath(os.path.dirname(path), PLAN), target))
        if os.path.exists(alt):
            return alt
    return dest


def broken_links(files):
    """Set of (file, target) for unresolved intra-repo markdown links."""
    cache, broken = {}, set()

    def anchors_for(path):
        if path not in cache:
            try:
                cache[path] = anchors_in(read(path)[1] or '')
            except OSError:
                cache[path] = None
        return cache[path]

    for path in md_files(files):
        text = read(path)[1] or ''
        for target, frag in LINK_RE.findall(text):
            if target.startswith(('http:', 'https:', 'mailto:')):
                continue
            dest = path if target == '' else link_dest(path, target)
            if not dest.endswith('.md'):
                continue
            got = anchors_for(dest)
            if got is None or frag not in got:
                broken.add((os.path.relpath(path, REPOS_ROOT), f'{target}#{frag}'))
    return broken


# ---------------------------------------------------------------- checks

def file_id(path):
    st = os.stat(path)
    return (st.st_dev, st.st_ino)


def check_links_and_junction():
    problems = []
    manifest = os.path.join(PLAN, 'manifest.txt')
    if os.path.isfile(manifest):
        for line in open(manifest, encoding='utf-8'):
            rel = line.strip()
            if not rel or rel.startswith('#'):
                continue
            a, b = os.path.join(PLAN, rel), os.path.join(PLATFORM, rel)
            if os.path.exists(a) and os.path.exists(b) and file_id(a) != file_id(b):
                problems.append(f'hard link broken: {rel}')
    # SPEC_MAIN Master Requirement Registry: every row a link to its exact anchor
    from reorder_spec import registry_problems
    problems += registry_problems()
    # TRACE is generated from SPEC: one row per SPEC ID, nothing else, identical to the generator output
    from sync_trace_from_spec import trace_spec_problems
    problems += trace_spec_problems()
    junction = os.path.join(PLATFORM, 'docs', 'sprints')
    if os.path.isdir(junction) and os.path.realpath(junction) != os.path.realpath(os.path.join(PLAN, 'docs', 'sprints')):
        problems.append('docs/sprints junction does not point into bindx-plan')
    return problems


def bundle_unresolved():
    out = os.path.join(tempfile.gettempdir(), 'realign_bundle_check.md')
    run = subprocess.run([sys.executable, os.path.join(HERE, 'bundle_docs.py'), out, '--no-sync'],
                         capture_output=True, text=True, encoding='utf-8', errors='replace', cwd=PLATFORM)
    try:
        os.remove(out)
    except OSError:
        pass
    m = re.search(r'FOUND (\d+) UNRESOLVED', run.stdout)
    return int(m.group(1)) if m else 0


def sync_is_noop():
    """Run sync_trace_badges.py on a temp copy of bindx-platform/docs; report changed files."""
    tmp = tempfile.mkdtemp(prefix='realign_sync_')
    try:
        shutil.copytree(os.path.join(PLATFORM, 'docs'), os.path.join(tmp, 'docs'))
        os.makedirs(os.path.join(tmp, 'scripts'))
        for name in ('sync_trace_badges.py', 'sync_trace_from_spec.py'):
            shutil.copy2(os.path.join(HERE, name), os.path.join(tmp, 'scripts'))
        for name in ('IN_PROGRESS.md',):
            src = os.path.join(PLATFORM, name)
            if os.path.isfile(src):
                shutil.copy2(src, tmp)
        before = {}
        for dp, _dn, fn in os.walk(tmp):
            for n in fn:
                if n.endswith('.md'):
                    p = os.path.join(dp, n)
                    before[p] = open(p, 'rb').read()
        run = subprocess.run([sys.executable, os.path.join(tmp, 'scripts', 'sync_trace_badges.py')],
                             capture_output=True, text=True, encoding='utf-8', errors='replace')
        if run.returncode != 0:
            return [f'sync_trace_badges.py failed: {run.stderr[-400:]}']
        norm = lambda b: b.replace(b'\r\n', b'\n')
        return [os.path.relpath(p, tmp) for p, b in before.items() if norm(open(p, 'rb').read()) != norm(b)]
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def gradle_tests(touched):
    """Unit tests for the gradle modules whose code changed."""
    jobs = {}
    for path in touched:
        if path.endswith('.md'):
            continue
        for repo in (PLATFORM, OPEN):
            if path.startswith(repo + os.sep):
                rel = os.path.relpath(path, repo).split(os.sep)
                module = rel[0] if rel[0] not in ('apps',) else f'{rel[0]}:{rel[1]}'
                if os.path.isfile(os.path.join(repo, *module.split(':'), 'build.gradle.kts')):
                    jobs.setdefault(repo, set()).add(module)
    for repo, modules in jobs.items():
        gradlew = os.path.join(repo, 'gradlew.bat' if os.name == 'nt' else 'gradlew')
        tasks = []
        for m in sorted(modules):
            task = 'testDebugUnitTest' if os.path.isdir(os.path.join(repo, *m.split(':'), 'src', 'main')) else 'test'
            tasks.append(f':{m}:{task}')
        run = subprocess.run([gradlew, '-q', *tasks], cwd=repo, capture_output=True, text=True,
                             encoding='utf-8', errors='replace')
        if run.returncode != 0:
            raise Failure(f'gradle {" ".join(tasks)} failed in {os.path.basename(repo)}:\n{run.stdout[-1500:]}{run.stderr[-1500:]}')
        print(f'    gradle ok: {os.path.basename(repo)} {" ".join(tasks)}')


# ---------------------------------------------------------------- map

def load_map():
    with open(MAP_PATH, encoding='utf-8', newline='') as f:
        rows = list(csv.DictReader(f))
    news = {}
    for r in rows:
        if r['kind'] not in ('rename', 'roadmap', 'untraced'):
            continue
        new = r['new_id']
        if new in news:
            raise Failure(f'id_map: {new} is the target of both {news[new]} and {r["old_id"]}')
        news[new] = r['old_id']
        want = PREFIX_FOR_FILE.get(r['target_file'])
        if want and not new.startswith(want + '-'):
            raise Failure(f'id_map: {new} does not use the {want} prefix of {r["target_file"]}')
    return rows


def present(rid, texts):
    """texts: list of file texts, or one pre-joined string (fast path)."""
    t, a = token_re(rid), anchor_re(rid)
    if isinstance(texts, str):
        return bool(t.search(texts) or a.search(texts))
    return any(t.search(x) or a.search(x) for x in texts)


# ---------------------------------------------------------------- rename

def rename_text(text, old, new, n):
    tok_id, tok_anchor, tok_under = f'\u27e6RID:{n}\u27e7', f'rid-tmp-{n}', f'RIDTMP_{n}'
    # phase A: old -> temp tokens (anchor first: it is lowercase and distinct)
    text = anchor_re(old).sub(tok_anchor, text)
    text = token_re(old).sub(tok_id, text)
    text = under_re(old).sub(tok_under, text)
    # phase B: temp tokens -> new
    text = text.replace(tok_anchor, anchor_of(new)).replace(tok_id, new).replace(tok_under, under_of(new))
    return text


def fix_trace_domain(text, new):
    prefix = new.split('-')[0]
    pat = re.compile(r'^(\|[^|\n]*\*\*`' + re.escape(new) + r'`\*\*[^|\n]*\|)([^|\n]*)(\|)', re.M)
    return pat.sub(lambda m: m.group(1) + prefix + m.group(3), text)


def apply_one(old, new, n, files):
    originals, changed = {}, []
    slug_before = {}
    for path in files:
        raw, text = read(path)
        if text is None:
            continue
        if not (token_re(old).search(text) or anchor_re(old).search(text) or under_re(old).search(text)):
            continue
        updated = rename_text(text, old, new, n)
        if os.path.isfile(TRACE) and file_id(path) == file_id(TRACE):  # TRACE is listed via bindx-plan
            updated = fix_trace_domain(updated, new)
        if updated != text:
            originals[path] = raw
            if path.endswith('.md'):
                slug_before[path] = heading_slugs(text)
            write_in_place(path, updated.encode('utf-8'))
            changed.append(path)
    # heading-slug links: a heading whose text held OLD has a new slug
    moved = {}
    for path, before in slug_before.items():
        after = heading_slugs(read(path)[1])
        if len(after) == len(before):
            for a, b in zip(before, after):
                if a != b:
                    moved[(os.path.normcase(path), a)] = b
    if moved:
        for path in md_files(files):
            raw, text = read(path)
            if text is None:
                continue

            def fix(m):
                target, frag = m.group(1), m.group(2)
                dest = path if target == '' else link_dest(path, target)
                nf = moved.get((os.path.normcase(dest), frag))
                return f']({target}#{nf})' if nf else m.group(0)

            updated = LINK_RE.sub(fix, text)
            if updated != text:
                originals.setdefault(path, raw)
                write_in_place(path, updated.encode('utf-8'))
                if path not in changed:
                    changed.append(path)
    return originals, changed, len(moved)


def apply_labels(labels):
    """Rename informal labels (e.g. mermaid "INSP-01") that would clash with
    real target IDs. Exact token match, only inside each row's target_file."""
    by_file = {}
    for r in labels:
        by_file.setdefault(r['target_file'], []).append(r)
    for name, rs in by_file.items():
        path = os.path.join(SPEC_DIR, name)
        raw, text = read(path)
        updated = text
        for n, r in enumerate(rs, 1):
            updated = token_re(r['old_id']).sub(f'\u27e6LBL:{n}\u27e7', updated)
        for n, r in enumerate(rs, 1):
            updated = updated.replace(f'\u27e6LBL:{n}\u27e7', r['new_id'])
        left = [r['old_id'] for r in rs if token_re(r['old_id']).search(updated)]
        if left or '\u27e6LBL:' in updated:
            raise Failure(f'label rename incomplete in {name}: {left}')
        if updated != text:
            write_in_place(path, updated.encode('utf-8'))
    return ', '.join(by_file)


def restore(originals):
    for path, raw in originals.items():
        write_in_place(path, raw)


def verify(old, new, files, baseline_links, baseline_bundle, kind='rename'):
    texts = {p: read(p)[1] or '' for p in files}
    left = [os.path.relpath(p, REPOS_ROOT) for p, t in texts.items()
            if token_re(old).search(t) or anchor_re(old).search(t) or under_re(old).search(t)]
    if left:
        raise Failure(f'{old} still present in: {", ".join(left[:10])}')
    temp = [os.path.relpath(p, REPOS_ROOT) for p, t in texts.items() if TMP_RE.search(t)]
    if temp:
        raise Failure(f'temporary tokens left in: {", ".join(temp)}')
    heads = sum(len(re.findall(r'^######\s+' + re.escape(anchor_of(new)) + r'\s*$', texts.get(os.path.join(SPEC_DIR, f), ''), re.M))
                for f in os.listdir(SPEC_DIR) if f.endswith('.md'))
    rows = len(re.findall(r'^\|[^\n]*\*\*`' + re.escape(new) + r'`\*\*', read(TRACE)[1], re.M))
    if kind == 'rename' and (heads, rows) != (1, 1):
        raise Failure(f'{new}: {heads} spec anchor heading(s) and {rows} TRACE row(s); want 1 and 1')
    if kind == 'untraced' and (heads, rows) != (1, 0):
        raise Failure(f'{new}: untraced spec ID wants 1 spec anchor and no TRACE row, found {heads} and {rows}')
    if kind == 'roadmap' and (heads, rows) != (0, 0):
        raise Failure(f'{new}: roadmap code must not have a requirement anchor or TRACE row')
    new_broken = broken_links(files) - baseline_links
    if new_broken:
        raise Failure('new unresolved links: ' + '; '.join(f'{a} -> {b}' for a, b in sorted(new_broken)[:10]))
    diff = sync_is_noop()
    if diff:
        raise Failure('sync_trace_badges.py is not a no-op afterwards: ' + ', '.join(diff[:10]))
    bundle = bundle_unresolved()
    if bundle > baseline_bundle:
        raise Failure(f'bundle unresolved links {bundle} > baseline {baseline_bundle}')
    problems = check_links_and_junction()
    if problems:
        raise Failure('; '.join(problems))


def main():
    for repo in REPOS:
        if os.path.isdir(repo) and git(repo, 'status', '--porcelain').strip():
            print(f'refusing to run: {repo} has uncommitted changes')
            return 2
    rows = load_map()
    files = scope_files()
    texts = '\n\x00\n'.join(read(p)[1] or '' for p in files)
    renames = [r for r in rows if r['kind'] in ('rename', 'roadmap', 'untraced')]
    clash = [r for r in renames if present(r['old_id'], texts) and present(r['new_id'], texts)
             and not any(o['old_id'] == r['new_id'] and not present(o['new_id'], texts) for o in renames)]
    pending = [r for r in renames if present(r['old_id'], texts) and not present(r['new_id'], texts)]
    if not pending:
        print('nothing pending in id_map.csv')
        return 0
    batch = pending[0]['batch']
    labels = [r for r in rows if r['kind'] == 'label' and r['batch'] == batch]
    if labels:
        done = apply_labels(labels)
        print(f'labels: {len(labels)} informal label(s) renamed in {done}')
        texts = '\n\x00\n'.join(read(p)[1] or '' for p in files)
        clash = [r for r in renames if present(r['old_id'], texts) and present(r['new_id'], texts)
                 and not any(o['old_id'] == r['new_id'] and not present(o['new_id'], texts) for o in renames)]
        pending = [r for r in renames if present(r['old_id'], texts) and not present(r['new_id'], texts)]
    todo = [r for r in pending if r['batch'] == batch]
    clash = [r for r in clash if r['batch'] == batch]
    if clash:
        print('refusing: target ID(s) already exist: ' + ', '.join(f"{r['old_id']}->{r['new_id']}" for r in clash))
        return 2
    problems = check_links_and_junction()
    if problems:
        print('refusing: ' + '; '.join(problems))
        return 2
    baseline_links = broken_links(files)
    baseline_bundle = bundle_unresolved()
    print(f'batch "{batch}": {len(todo)} ID(s); baseline {len(baseline_links)} unresolved file links, '
          f'{baseline_bundle} in the bundle')
    for n, r in enumerate(todo, 1):
        old, new = r['old_id'], r['new_id']
        originals, changed, slugs = apply_one(old, new, n, files)
        try:
            verify(old, new, files, baseline_links, baseline_bundle, r['kind'])
            gradle_tests(changed)
        except Failure as e:
            restore(originals)
            print(f'FAILED {old} -> {new}: {e}\nrestored {len(originals)} file(s); stopping.')
            return 1
        print(f'  {old} -> {new}: {len(changed)} file(s), {slugs} heading slug(s) re-linked')
        for p in changed:
            print(f'    {os.path.relpath(p, REPOS_ROOT)}')
    print('done. Review with git diff in each repo, then commit.')
    return 0


if __name__ == '__main__':
    try:
        sys.exit(main())
    except Failure as e:
        print(f'FAILED: {e}')
        sys.exit(1)
