# Contributing to BindX Android

Thank you for your interest in contributing to the on-device AI ecosystem!

## Development Environment Setup

1. **Prerequisites:**
   - Android Studio Ladybug (2024.2+) or higher
   - JDK 17
   - Android SDK API 36 + NDK 26.1+
   - CMake 3.22.1+
   - Windows only, once: `git config --global core.longpaths true`. Without it the `llama.cpp` checkout silently skips four long `tools/ui` paths at `MAX_PATH` (260) and the submodule then reports those files as deleted.

2. **Clone & Build:**
   ```bash
   git clone https://github.com/fasternfaster/bindx-platform.git
   git clone https://github.com/fasternfaster/bindx-open.git
   cd bindx-platform
   git -C ../bindx-open checkout $(cat bindx-open.rev)
   git submodule update --init --recursive
   ./gradlew assembleDebug
   ```
   Clone both repositories into the same parent directory. The platform build includes `../bindx-open`. `bindx-open.rev` pins the exact `bindx-open` commit `bindx-platform` builds against (`python scripts/check_ipc_pairing.py` enforces it).

   **Native engine submodules.** The native engines are Git submodules under `bindx-service/src/main/cpp/` and the CMake configure step fails without them (`add_subdirectory(llama.cpp)`), so the `submodule update` line in the block above is not optional. Both trees are pinned to **BindX forks**, not upstream, and `.gitmodules` names those forks, so `git submodule update --init --recursive` needs no manual remote:

   | Submodule | Fork | Branch | Based on |
   | :--- | :--- | :--- | :--- |
   | `bindx-service/src/main/cpp/llama.cpp` | `fasternfaster/llama.cpp` | `bindx/qwen4-v1.1.1` | upstream `b11962` |

   The llama.cpp base is a floor: the LFM3-Audio / LFM3-Omni speech and vision path needs `b11960` (`v0.8.0`) or newer, so do not rebase that pin below it. Some of the first-party deltas over upstream are mirrored as `.patch` files in `bindx-service/src/main/cpp/patches/`; the fork branch is the authoritative record and the patches are a convenience. `docs/spec/SPEC_INFRA.md` ([`INFRA-04`](docs/spec/SPEC_INFRA.md#req-infra-04)) records every native pin and where it comes from.

   Every file the native build reads that is not in git is declared in `bindx-service/src/main/cpp/native_prerequisites.json`, and `cpp/CMakeLists.txt` verifies that manifest before configuring anything else. A missing or drifted file therefore names itself, its provenance class, and the command that supplies it; that message is a setup step, not a broken build. Two classes, two treatments:

   * **Licensed, never published with this repository.** `bindx-service/src/main/cpp/qnn/include/` (QAIRT 2.50.0.260828 headers) and the `libQnn*.so` runtime libraries under `jniLibs/arm64-v8a/` are gitignored by design, and the manifest deliberately records no download URL for them. Follow `bindx-service/src/main/cpp/qnn/README.md` to place them by hand.
   * **Redistributable, fetched by script.** `python scripts/fetch_native_prerequisites.py` installs `jniLibs/<abi>/libsherpa-onnx-c-api.so` from the pinned sherpa-onnx v1.13.8 release, verifies the archive and member digests, and applies the two-byte ONNX Runtime version retarget the manifest records (upstream requires `VERS_1.28.2`; BindX ships 1.28.0 from the AAR, see [`INFRA-12`](docs/spec/SPEC_INFRA.md#req-infra-12)). Add `--check` to verify everything and write nothing; it exits non-zero when anything is missing or has drifted.

3. **Running Tests:**
   ```bash
   ./gradlew testDebugUnitTest
   ```

## Commit Guidelines

We adhere to Conventional Commits:
- `feat(...)`: New feature or user-facing capability
- `fix(...)`: Bug fix
- `docs(...)`: Documentation changes
- `refactor(...)`: Code refactoring without behavior change
- `test(...)`: Adding or updating tests

## Copyright and pull requests

BindX platform code in this repository is released under the GNU GPL v3. Lev Sterkis owns that copyright and may also license the same code on separate commercial and B2B terms.

A pull request is merged only under this agreement. Opening a pull request, or otherwise sending a patch for inclusion in this repository, is acceptance of all of the following:

1. You wrote the contribution, or you have the right to submit it.
2. You assign the copyright in the contribution to Lev Sterkis. Where the law that applies to you does not allow that assignment, you grant Lev Sterkis a perpetual, irrevocable, worldwide, royalty-free, transferable, and sublicensable license to use, change, and distribute the contribution under any terms. Those terms include the GPL v3 and proprietary commercial licenses, and they include the right to sell B2B licenses that contain the contribution.
3. You keep no copyright and no authorship interest that would force the contribution to remain under a single license, or that would block a commercial license of this repository. Git may record your name on the commit. That record is attribution. It is not an ownership share and it is not a claim on the repository.
4. You will not submit code that an employer or another rights holder has not allowed you to grant on these terms.

A pull request that does not accept this agreement will be closed and will not be merged.

## Submitting Pull Requests

1. Fork the repo and create your feature branch: `git checkout -b feat/my-feature`.
2. Ensure all unit tests pass: `./gradlew testDebugUnitTest`.
3. Submit your PR against `master`. The submission is acceptance of the copyright agreement above.
