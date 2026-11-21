#!/usr/bin/env python3
"""TC-INF-004 reachability half: prove every native pin is fetchable from the URL .gitmodules names.

A gitlink is only a pin when the remote it names holds a **ref** on that commit. Fetchability
is not the test: GitHub serves any object in a fork network, so a pin can be pulled from an
upstream URL that has no ref pointing at it, and the clone that depends on it looks healthy
until somebody renames a fork or GitHub changes a policy. Measured on 2026-11-12 with the
old setup: `git fetch <upstream> <sha>` succeeded while `git ls-remote` over all 28,788 refs
of that URL showed nothing pointing at the commit.

    python scripts/check_native_pins.py              # check the checkout you are standing in
    python scripts/check_native_pins.py --fetch      # also verify the objects are in the clone

Exits 0 when every entry in .gitmodules names a URL whose declared branch points at the
recorded gitlink and `git submodule status` shows nothing uninitialized or drifted.
"""

import argparse
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent


def git(*args: str, cwd: Path = REPO) -> tuple[int, str]:
    p = subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    return p.returncode, (p.stdout or "").strip()


def parse_gitmodules() -> list[dict]:
    rc, out = git("config", "-f", ".gitmodules", "--list")
    if rc != 0:
        raise SystemExit("check_native_pins: cannot read .gitmodules")
    entries: dict[str, dict] = {}
    for line in out.splitlines():
        key, _, value = line.partition("=")
        key = key.strip()
        # A submodule name is a path: it contains both slashes and dots
        # ("submodule.bindx-service/src/main/cpp/llama.cpp.path"), so split on the first
        # and last dot only.
        if not key.startswith("submodule.") or key.count(".") < 2:
            continue
        name, field = key[len("submodule."):].rsplit(".", 1)
        entries.setdefault(name, {})[field] = value.strip()
    return [{"name": k, **v} for k, v in sorted(entries.items())]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--fetch", action="store_true", help="also check the objects exist locally (needs initialized submodules)")
    ap.add_argument("--allow-uninitialized", action="store_true",
                    help="report an uninitialized submodule without failing it, for a checkout that cannot fetch the pin")
    args = ap.parse_args()

    entries = parse_gitmodules()
    if not entries:
        print("check_native_pins: .gitmodules declares no submodule; nothing to verify.")
        return 0

    problems: list[str] = []
    print(f"check_native_pins: {len(entries)} declared pin(s)\n")
    rc, status = git("submodule", "status", "--recursive")
    status_by_path = {line.split(" ", 1)[-1].strip(): line.split(" ")[0] for line in status.splitlines() if line.strip()}

    for e in entries:
        path, url, branch = e.get("path"), e.get("url"), e.get("branch")
        print(f"  {path}")
        print(f"    url     : {url}")
        if not branch:
            problems.append(f"{path}: .gitmodules declares no branch =, so nothing names the pin's ref")
            print("    branch  : MISSING (INFRA-04 requires branch = on every fork pin)")
            continue
        print(f"    branch  : {branch}")

        rc, listed = git("ls-tree", "HEAD", path)
        if rc != 0 or not listed:
            problems.append(f"{path}: git ls-tree HEAD shows no gitlink for this path")
            print("    gitlink : MISSING in HEAD")
            continue
        recorded = listed.split()[2]
        print(f"    gitlink : {recorded}")

        rc, remote = git("ls-remote", url, f"refs/heads/{branch}")
        if rc != 0:
            problems.append(f"{path}: git ls-remote {url} refs/heads/{branch} failed (private repo, no network, or no such branch)")
            print("    remote  : ls-remote FAILED")
            continue
        if not remote:
            problems.append(f"{path}: {url} has no refs/heads/{branch} — the pin is named by nothing on the remote it declares")
            print("    remote  : no such branch")
            continue
        tip = remote.split()[0]
        print(f"    remote  : {tip} (refs/heads/{branch})")
        if tip != recorded:
            problems.append(f"{path}: the declared branch points at {tip} but HEAD records {recorded}; "
                            f"the pin is either an unpushed commit or the branch moved without the gitlink")

        flag = status_by_path.get(path, "")
        if flag.startswith("-") and args.allow_uninitialized:
            print("    note    : not initialized here (--allow-uninitialized)")
        elif flag.startswith("-"):
            problems.append(f"{path}: submodule is not initialized in this checkout (git submodule status shows '-'); "
                            f"files may still be on disk, which is why a green build here proves nothing about the pin. "
                            f"Run: git submodule update --init --recursive")
        elif flag.startswith("+"):
            problems.append(f"{path}: submodule HEAD ({flag}) differs from the recorded gitlink ({recorded})")

        if args.fetch:
            rc, _ = git("cat-file", "-e", f"{recorded}^{{commit}}", cwd=REPO / path)
            if rc != 0:
                problems.append(f"{path}: {recorded} is not present in the submodule object store; initialize it first")

    print()
    if problems:
        print(f"check_native_pins: {len(problems)} problem(s) — a pin no declared remote serves can still be committed.")
        for p in problems:
            print(f"  - {p}")
        print("\n  docs/spec/SPEC_INFRA.md#req-infra-04 states the rule; TC-INF-004 runs this check.")
        return 1
    print("check_native_pins: every declared pin is named by a branch on the URL .gitmodules gives for it.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
