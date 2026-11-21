#!/usr/bin/env python3
"""Pair the composite build: check that platform implements exactly the AIDL :spec declares.

`:bindx-service` compiles against `bindx-open` through `includeBuild("../bindx-open")`
(`settings.gradle.kts:25`) — a directory, with no gitlink and no recorded commit, so neither
tree says which `:spec` it was built against. The AIDL methods are **abstract**, so every
method `:spec` declares needs an `override fun` in each platform Stub that implements it. On
2026-11-12 that drifted in both directions inside one day: platform read `onAudioChunk` and
`mixedVoice` from commits that existed only on one machine, and pushing those made the SDK
ahead instead, because the published platform implemented both Stubs with zero overrides of
either. A green local build proves nothing about the pair; this check compares the two trees
that actually compile together.

    python scripts/check_ipc_pairing.py
    python scripts/check_ipc_pairing.py --print-pair    # just record the pair in a CI log
    python scripts/check_ipc_pairing.py --update-pin    # pin bindx-open.rev to ../bindx-open HEAD
    python scripts/check_ipc_pairing.py --ignore-pin    # warn instead of failing on pin mismatch

Exits 0 when ../bindx-open matches bindx-open.rev, every class implementing `X.Stub`
overrides every method `X` declares, and nothing overrides a method no interface declares.
"""

import argparse
import re
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
PIN_FILE = REPO / "bindx-open.rev"
SHA_RE = re.compile(r"^[0-9a-f]{40}$", re.I)
DEFAULT_SPECS = [REPO.parent / "bindx-open" / "spec" / "src" / "main" / "aidl"]
LOCAL_AIDL = [REPO / "bindx-service" / "src" / "main" / "aidl"]
KOTLIN_ROOTS = [
    REPO / "bindx-service" / "src" / "main",
    REPO / "bindx-ui" / "src" / "main",
    REPO / "apps",
]
FROM_ANY = {"equals", "hashCode", "toString"}
NOT_A_METHOD = {"if", "for", "while", "return", "oneway", "interface"}
INTERFACE_RE = re.compile(r"^\s*(?:oneway\s+)?interface\s+(\w+)\s*\{", re.M)
METHOD_RE = re.compile(r"^\s*([A-Za-z_][\w.<>\[\], ]*?)\s+(\w+)\s*\(", re.M)
OVERRIDE_RE = re.compile(r"override\s+fun\s+(?:<[^>]*>\s*)?(\w+)\s*\(")
STUB_RE = re.compile(r"(?<![\w.])(\w+)\.Stub\s*\(")


def git(*args: str, cwd: Path) -> str:
    p = subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    return (p.stdout or "").strip()


TOKEN_RE = re.compile(
    r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*[\s\S]*?\*/|//[^\n]*'
)


def strip_comments(text: str) -> str:
    # Single-pass match blanks comments and string/char literals while preserving newlines
    # so "//" inside URLs like "webapi://" or braces in strings never skew balanced_end().
    return TOKEN_RE.sub(lambda m: re.sub(r"[^\n]", " ", m.group(0)), text)


def balanced_end(text: str, brace_at: int) -> int:
    """Index just past the closing brace of the region that starts at brace_at."""
    depth, i = 0, brace_at
    while i < len(text):
        if text[i] == "{":
            depth += 1
        elif text[i] == "}":
            depth -= 1
            if depth == 0:
                return i + 1
        i += 1
    return len(text)


def parse_interfaces(roots: list[Path]) -> dict[str, set[str]]:
    out: dict[str, set[str]] = {}
    for root in roots:
        if not root.is_dir():
            continue
        for aidl in sorted(root.rglob("*.aidl")):
            body = strip_comments(aidl.read_text(encoding="utf-8"))
            for m in INTERFACE_RE.finditer(body):
                start = body.index("{", m.start())
                inner = body[start + 1:balanced_end(body, start)]
                methods = {mm.group(2) for mm in METHOD_RE.finditer(inner)} - NOT_A_METHOD
                out.setdefault(m.group(1), set()).update(methods)
    return out


def kotlin_files() -> list[Path]:
    return [p for root in KOTLIN_ROOTS if root.is_dir() for p in sorted(root.rglob("*.kt"))]


def read_pinned_sha() -> str:
    if not PIN_FILE.is_file():
        raise SystemExit(
            f"check_ipc_pairing: missing {PIN_FILE.name}. Run 'python scripts/check_ipc_pairing.py --update-pin' to create it."
        )
    sha = PIN_FILE.read_text(encoding="utf-8").strip().lower()
    if not SHA_RE.match(sha):
        raise SystemExit(
            f"check_ipc_pairing: {PIN_FILE.name} must contain a 40-char git commit SHA (found {sha!r})."
        )
    return sha


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--spec-root", type=Path, action="append",
                    help="aidl source root of bindx-open (default ../bindx-open/spec/src/main/aidl)")
    ap.add_argument("--print-pair", action="store_true", help="print the platform/:spec pair and exit")
    ap.add_argument("--update-pin", action="store_true", help="write ../bindx-open HEAD to bindx-open.rev and exit")
    ap.add_argument("--ignore-pin", action="store_true", help="warn instead of failing when ../bindx-open differs from bindx-open.rev")
    args = ap.parse_args()

    open_root = REPO.parent / "bindx-open"
    if args.update_pin:
        if not open_root.is_dir():
            print(f"MISSING {open_root} — cannot update {PIN_FILE.name} without ../bindx-open.")
            return 2
        full_head = git("rev-parse", "HEAD", cwd=open_root).lower()
        if not SHA_RE.match(full_head):
            print(f"check_ipc_pairing: failed to read HEAD SHA from {open_root}: {full_head!r}")
            return 2
        if git("status", "--porcelain", cwd=open_root):
            print(f"WARNING: {open_root} has uncommitted changes; pinning its HEAD commit {full_head}.")
        PIN_FILE.write_text(f"{full_head}\n", encoding="utf-8", newline="\n")
        print(f"updated {PIN_FILE.name} -> {full_head}")
        return 0

    pinned = read_pinned_sha()

    spec_roots = args.spec_root or DEFAULT_SPECS
    platform_head = git("rev-parse", "--short", "HEAD", cwd=REPO)
    platform_branch = git("rev-parse", "--abbrev-ref", "HEAD", cwd=REPO)
    platform_dirty = git("status", "--porcelain", cwd=REPO)
    print(f"pair: bindx-platform {platform_head} ({platform_branch}){', dirty' if platform_dirty else ', clean'}")

    missing = [r for r in spec_roots if not r.is_dir()]
    if missing:
        for r in missing:
            print(f"  MISSING {r} — the composite build cannot compile without it either "
                  f"(settings.gradle.kts includes ../bindx-open); clone it beside this repository.")
        return 2

    pin_mismatch = False
    if open_root.is_dir():
        full_head = git("rev-parse", "HEAD", cwd=open_root).lower()
        head = git("rev-parse", "--short", "HEAD", cwd=open_root)
        branch = git("rev-parse", "--abbrev-ref", "HEAD", cwd=open_root)
        dirty = git("status", "--porcelain", cwd=open_root)
        pin_ok = full_head == pinned
        pin_mismatch = not pin_ok
        pin_state = f"pin: {pinned[:8]} OK" if pin_ok else f"pin: {pinned[:8]} MISMATCH"
        print(f"pair: bindx-open   {head} ({branch}){', dirty' if dirty else ', clean'}  [{pin_state}]")
    if args.print_pair:
        return 0
    if pin_mismatch:
        msg = (
            f"../bindx-open is at {full_head}, but {PIN_FILE.name} pins {pinned}. "
            f"Checkout the pinned commit or run 'python scripts/check_ipc_pairing.py --update-pin'."
        )
        if args.ignore_pin:
            print(f"  WARNING: {msg} (--ignore-pin set)")
        else:
            print(f"\ncheck_ipc_pairing: {msg}")
            return 1

    interfaces = parse_interfaces(list(spec_roots) + LOCAL_AIDL)
    if not interfaces:
        print("check_ipc_pairing: no AIDL interfaces found — is the aidl path right?")
        return 2
    declared_all = {m for methods in interfaces.values() for m in methods}
    files = kotlin_files()
    print(f"\ncheck_ipc_pairing: {len(interfaces)} interface(s), {len(declared_all)} declared method(s), "
          f"{len(files)} Kotlin file(s)")

    problems: list[str] = []
    checked = 0
    for kt in files:
        text = strip_comments(kt.read_text(encoding="utf-8"))
        regions = []
        for m in STUB_RE.finditer(text):
            if m.group(1) not in interfaces:
                continue
            brace = text.find("{", m.end())
            if brace == -1:
                continue
            regions.append({"iface": m.group(1), "start": brace, "end": balanced_end(text, brace), "at": m.start(), "over": set()})
        if not regions:
            continue
        checked += len(regions)
        # An override belongs to the innermost Stub region containing it: callbacks nest (a
        # worker callback that constructs a client callback), and crediting the outer object
        # invents drift no compiler would report.
        for om in OVERRIDE_RE.finditer(text):
            host = [r for r in regions if r["start"] < om.start() < r["end"]]
            if host:
                min(host, key=lambda r: r["end"] - r["start"])["over"].add(om.group(1))
        for r in regions:
            line = len(text[:r["at"]].splitlines())
            where = f"{kt.relative_to(REPO)}:{line}"
            absent = interfaces[r["iface"]] - r["over"]
            if absent:
                problems.append(f"{where} implements {r['iface']}.Stub without overriding {sorted(absent)} "
                                f"— a clean clone of :spec will not compile against this")
            extra = {n for n in r["over"] if n not in declared_all and n not in FROM_ANY}
            if extra:
                problems.append(f"{where} overrides {sorted(extra)} inside {r['iface']}.Stub, but no AIDL "
                                f"interface declares it — platform is ahead of :spec")

    print(f"                {checked} Stub implementation(s) checked\n")
    if problems:
        print(f"check_ipc_pairing: {len(problems)} drift problem(s):")
        for p in problems:
            print(f"  - {p}")
        print("\n  Push :spec and platform as a pair, or fix the override. INFRA-04, TC-INF-004.")
        return 1
    print("check_ipc_pairing: every Stub overrides exactly what the AIDL declares.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
