#!/usr/bin/env python3
"""Install and verify the BindX native build prerequisites.

Reads the one manifest, `bindx-service/src/main/cpp/native_prerequisites.json`, and does
exactly what each provenance class allows (docs/spec/SPEC_INFRA.md#req-infra-12):

  class 1  Licensed (Qualcomm QAIRT). Verified against the manifest, never downloaded,
           never uploaded, never vendored. The license permits copying the SDK onto a
           build machine and shipping its object code; it forbids publishing it.
  class 2  Redistributable prebuilt. Downloaded from the pinned release URL, checked
           against the pinned archive and member digests, transformed only by the
           byte patches the manifest records, checked against the final digest, then
           written into place.
  class 3  BindX build output. Reported only. It comes from the build or it is stale.

A file whose digest is recorded and does not match is an error, never a warning: that
is how a hand-copied older SDK or a locally rebuilt library silently changes a build.

    python scripts/fetch_native_prerequisites.py            # install what it can, report the rest
    python scripts/fetch_native_prerequisites.py --check     # verify only; non-zero exit needs action
    python scripts/fetch_native_prerequisites.py --force     # rewrite a class-2 file that mismatched
"""

import argparse
import hashlib
import io
import json
import os
import sys
import tarfile
import tempfile
import urllib.request
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
MANIFEST = REPO / "bindx-service" / "src" / "main" / "cpp" / "native_prerequisites.json"
DEFAULT_CACHE = Path(os.environ.get("BINDX_NATIVE_CACHE", "")) if os.environ.get("BINDX_NATIVE_CACHE") \
    else Path.home() / "AppData" / "Local" / "bindx-native-cache" if os.name == "nt" \
    else Path.home() / ".cache" / "bindx-native"

OK, ACTION, BAD = "ok", "action", "bad"


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def resolve_path(entry: dict) -> Path:
    base = MANIFEST.parent
    return (base / entry["path"]).resolve()


def describe(entry: dict) -> str:
    return f"[class {entry['class']}] {entry['id']}"


def cached_archive(url: str, want_sha: str, cache: Path) -> Path:
    cache.mkdir(parents=True, exist_ok=True)
    target = cache / url.rsplit("/", 1)[-1]
    if target.exists() and sha256_file(target) == want_sha:
        return target
    if target.exists():
        target.unlink()
    print(f"    downloading {url}")
    with urllib.request.urlopen(url) as r, open(target, "wb") as f:
        while chunk := r.read(1 << 20):
            f.write(chunk)
    got = sha256_file(target)
    if got != want_sha:
        target.unlink(missing_ok=True)
        raise SystemExit(f"{BAD}: pinned archive digest changed\n  url     : {url}\n  expected: {want_sha}\n  found   : {got}\n"
                         f"  Refusing to use it. Update {MANIFEST.relative_to(REPO)} deliberately, in a commit that says why.")
    return target


def member_from_archive(archive: Path, member: str) -> bytes:
    """Look the member up by path suffix, because release tarballs disagree about a ./ prefix."""
    want = member.lstrip("./")
    with tarfile.open(archive, "r:*") as tf:
        hits = [n for n in tf.getnames() if n.lstrip("./") == want]
        if len(hits) != 1:
            raise SystemExit(f"{BAD}: {member!r} matched {len(hits)} entries in {archive.name}, expected exactly 1")
        data = tf.extractfile(hits[0])
        if data is None:
            raise SystemExit(f"{BAD}: {hits[0]} is not a regular file in {archive.name}")
        return data.read()


def apply_patches(data: bytes, entry: dict) -> bytes:
    for p in entry.get("patch", []):
        off, want_from, want_to = int(p["offset"]), int(p["from"], 16), int(p["to"], 16)
        got = data[off]
        if got == want_to:
            continue
        if got != want_from:
            raise SystemExit(f"{BAD}: {describe(entry)} byte {p['hex']} is {got:#04x}, "
                             f"neither the upstream {p['from']} nor the patched {p['to']}. "
                             f"The pinned upstream build is not the one this recipe was derived from.")
        buf = bytearray(data)
        buf[off] = want_to
        data = bytes(buf)
    return data


def install_class_two(manifest_entry: dict, cache: Path, force: bool) -> tuple[str, str]:
    target = resolve_path(manifest_entry)
    want = manifest_entry["sha256"]
    if target.exists():
        found = sha256_file(target)
        if found == want:
            return OK, f"{describe(manifest_entry)}: present and correct ({target.name}, v{manifest_entry.get('version')})"
        if not force:
            return BAD, (f"{describe(manifest_entry)}: digest does not match the manifest\n"
                         f"    path    : {target}\n    wanted  : {want}\n    found   : {found}\n"
                         f"    do this : rerun with --force to replace it from {manifest_entry['source']}")
    data = member_from_archive(cached_archive(manifest_entry["source"], manifest_entry["source_archive_sha256"], cache),
                               manifest_entry["source_member"])
    src = sha256_bytes(data)
    if src != manifest_entry["source_sha256"]:
        return BAD, (f"{describe(manifest_entry)}: the pinned upstream file is not what this recipe was derived from\n"
                     f"    member  : {manifest_entry['source_member']}\n"
                     f"    wanted  : {manifest_entry['source_sha256']}\n    found   : {src}")
    built = apply_patches(data, manifest_entry)
    got = sha256_bytes(built)
    if got != want:
        return BAD, (f"{describe(manifest_entry)}: rebuilt file does not match the manifest\n"
                     f"    wanted  : {want}\n    produced: {got}\n"
                     f"    The recorded patch recipe is incomplete or wrong; fix it in the manifest rather than shipping a fourth binary.")
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_suffix(target.suffix + ".part")
    tmp.write_bytes(built)
    tmp.replace(target)
    how = "byte-identical to upstream" if not manifest_entry.get("patch") else f"{len(manifest_entry['patch'])}-byte patch applied"
    return OK, f"{describe(manifest_entry)}: installed v{manifest_entry.get('version')} ({how}) from {manifest_entry['source_member']} -> {target}"


def verify_only(entry: dict) -> tuple[str, str]:
    target = resolve_path(entry)
    if not target.exists():
        return ACTION, (f"{describe(entry)}: missing\n    path    : {target}\n"
                        f"    version : {entry.get('version')}\n    do this : {entry.get('remedy')}")
    want = entry.get("sha256")
    if want:
        found = sha256_file(target)
        if found != want:
            return BAD, (f"{describe(entry)}: digest does not match the manifest\n    path    : {target}\n"
                         f"    wanted  : {want}\n    found   : {found}\n    do this : {entry.get('remedy')}")
    return OK, f"{describe(entry)}: {target.name} verified{'' if want else ' (presence only, no digest pinned)'}"


def lint(doc: dict) -> int:
    """TC-INF-005 (d) and (e): the manifest is self-consistent, and jniLibs/ holds nothing it does not name."""
    problems: list[str] = []
    roles = {"prerequisite", "packaged", "output"}
    seen: set[Path] = set()

    for entry in doc["entries"]:
        where = f"{entry.get('id', '?')}"
        if entry.get("role") not in roles:
            problems.append(f"{where}: unknown role {entry.get('role')!r}")
        if entry.get("class") not in (1, 2, 3):
            problems.append(f"{where}: provenance class must be 1, 2 or 3 (docs/spec/SPEC_INFRA.md#req-infra-12)")
        if "path" not in entry and "path_from_var" not in entry:
            problems.append(f"{where}: neither path nor path_from_var")
        if entry.get("class") == 1:
            blob = " ".join(str(v) for v in entry.values())
            if "http://" in blob or "https://" in blob:
                problems.append(f"{where}: class 1 names a download URL; the licensed SDK is never pointed at for download")
        if entry.get("class") == 2 and "path" in entry and entry.get("in_repo") is not True:
            if not entry.get("version") or not entry.get("sha256"):
                problems.append(f"{where}: an installed class-2 entry needs both version and sha256")
            if not entry.get("source", "").startswith("https://"):
                problems.append(f"{where}: an installed class-2 entry needs an https source")
        if entry.get("in_repo") is True and not entry.get("sha256"):
            problems.append(f"{where}: a file in git still needs a digest, so an edit is a commit and not a surprise")
        if "path" in entry:
            target = resolve_path(entry)
            if target in seen:
                problems.append(f"{where}: declares {target} twice")
            seen.add(target)

    jni = MANIFEST.parent.parent / "jniLibs"
    if jni.is_dir():
        for f in sorted(jni.rglob("*")):
            if f.is_file() and f.resolve() not in seen:
                problems.append(f"undeclared file in src/main/jniLibs: {f.relative_to(jni)} — the build reads this directory, so nothing belongs in it that the manifest does not name")

    print(f"lint: {len(doc['entries'])} manifest entries, {len(seen)} declared paths, jniLibs {'present' if jni.is_dir() else 'absent'}")
    if problems:
        for x in problems:
            print(f"  - {x}")
        print(f"lint: {len(problems)} problem(s) in {MANIFEST.relative_to(REPO)}")
        return 1
    print("lint: the manifest is self-consistent and jniLibs/ declares everything it holds.")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0], formatter_class=argparse.RawDescriptionHelpFormatter,
                                 epilog="See docs/spec/SPEC_INFRA.md#req-infra-12.")
    ap.add_argument("--check", action="store_true", help="verify everything, write nothing")
    ap.add_argument("--force", action="store_true", help="replace a class-2 file whose digest does not match")
    ap.add_argument("--skip-licensed", action="store_true",
                    help="class 1 is licensed and never distributed, so its absence is expected (CI). A class-1 file that IS present is still digest-verified.")
    ap.add_argument("--lint", action="store_true",
                    help="check the manifest itself (TC-INF-005 (d) and (e)) and exit; installs and verifies nothing")
    ap.add_argument("--abi", action="append", default=[], help="limit to this ABI (repeatable); default: every ABI in the manifest")
    ap.add_argument("--cache-dir", type=Path, default=DEFAULT_CACHE, help=f"download cache (default {DEFAULT_CACHE})")
    args = ap.parse_args()

    doc = json.loads(MANIFEST.read_text(encoding="utf-8"))
    if doc.get("schema_version") != 1:
        raise SystemExit(f"{BAD}: unsupported manifest schema {doc.get('schema_version')} in {MANIFEST}")

    if args.lint:
        return lint(doc)

    results: list[tuple[str, str]] = []
    for entry in doc["entries"]:
        if args.abi and entry.get("abi") not in set(args.abi) | {"any"}:
            continue
        if entry.get("path_from_var"):
            results.append((OK, f"[class {entry['class']}] {entry['id']}: provided by Gradle at configure time, nothing to install"))
            continue
        if entry["role"] == "output":
            # Informational only: a build output is never a prerequisite, and its digest
            # changes with every source edit, so it must not be able to fail the gate.
            note = "present in the build directory" if resolve_path(entry).exists() else "not built yet (normal before a native build)"
            results.append((OK, f"[class {entry['class']}] {entry['id']}: {note}"))
            continue
        if args.skip_licensed and entry["class"] == 1 and not resolve_path(entry).exists():
            results.append((OK, f"{describe(entry)}: licensed and absent, expected in this environment"))
            continue
        if entry["role"] == "packaged":
            results.append(verify_only(entry) if entry.get("sha256") else (OK, f"{describe(entry)}: no digest pinned"))
            continue
        if entry["class"] == 2 and not entry.get("in_repo") and not args.check:
            results.append(install_class_two(entry, args.cache_dir, args.force))
        else:
            results.append(verify_only(entry))

    for state, line in results:
        first, *rest = line.splitlines()
        print(f"  {state:<6} {first}")
        for extra in rest:
            print(f"         {extra.strip()}")
    bad = [s for st, s in results if st == BAD]
    todo = [s for st, s in results if st == ACTION]
    print(f"\n  {len(results)} manifest entries: {len(results) - len(bad) - len(todo)} ok, {len(todo)} need action, {len(bad)} wrong.")
    if bad:
        print("  Fix the ones marked wrong before building: a file that is present but not what the manifest names is the failure this check exists for.")
    if todo:
        print("  Licensed QAIRT files are placed by hand (cpp/qnn/README.md). Everything else installs from this script.")
    return 1 if bad or todo else 0


if __name__ == "__main__":
    sys.exit(main())
