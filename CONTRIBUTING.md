# Contributing to BindX Android

Thank you for your interest in contributing to the on-device AI ecosystem!

## Development Environment Setup

1. **Prerequisites:**
   - Android Studio Ladybug (2024.2+) or higher
   - JDK 17
   - Android SDK API 35 + NDK 26.1+
   - CMake 3.22.1+
   - Windows only, once: `git config --global core.longpaths true`. Without it the `llama.cpp` checkout silently skips four long `tools/ui` paths at `MAX_PATH` (260) and the submodule then reports those files as deleted.

2. **Clone & Build:**
   ```bash
   git clone https://github.com/fasternfaster/bindx-platform.git
   git clone https://github.com/fasternfaster/bindx-open.git
   cd bindx-platform
   git submodule update --init --recursive
   ./gradlew assembleDebug
   ```
   Clone both repositories into the same parent directory. The platform build includes `../bindx-open`.

   **Native engine submodules.** The native engines are Git submodules under `bindx-service/src/main/cpp/` and the CMake configure step fails without them (`add_subdirectory(llama.cpp)`), so the `submodule update` line in the block above is not optional. All three trees are pinned to **BindX forks**, not upstream, and `.gitmodules` names those forks (including the nested one inside `stable-diffusion.cpp`), so `git submodule update --init --recursive` needs no manual remote:

   | Submodule | Fork | Branch | Based on |
   | :--- | :--- | :--- | :--- |
   | `bindx-service/src/main/cpp/llama.cpp` | `fasternfaster/llama.cpp` | `bindx/lfm3` | upstream `b11962` |
   | `bindx-service/src/main/cpp/stable-diffusion.cpp` | `fasternfaster/stable-diffusion.cpp` | `bindx/sd-core-logging` | upstream `3f8527a` |
   | `…/stable-diffusion.cpp/ggml` (nested) | `fasternfaster/ggml` | `bindx/vulkan-qualcomm-android` | `89c4413f` |

   The llama.cpp base is a floor: the LFM3-Audio / LFM3-Omni speech and vision path needs `b11960` (`v0.8.0`) or newer, so do not rebase that pin below it. Some of the first-party deltas over upstream are mirrored as `.patch` files in `bindx-service/src/main/cpp/patches/`; the fork branch is the authoritative record and the patches are a convenience. `docs/spec/SPEC_INFRA.md` ([`INFRA-04`](docs/spec/SPEC_INFRA.md#req-infra-04)) records every native pin and where it comes from.

   `--recursive` also pulls `stable-diffusion.cpp`'s optional server frontend and `libwebp` / `libwebm`. The phone build never opens them; a plain `git submodule update --init` plus `--init` on the `ggml` path is enough to compile BindX.

   The native QNN target needs the Qualcomm AI Runtime SDK on this machine. Those files are gitignored **by design: the SDK is licensed and is never published with this repository**, so a clean clone that stops at `CMakeLists.txt:124` is behaving correctly. Follow `bindx-service/src/main/cpp/qnn/README.md` to supply it. Two gitignored trees are needed before any native target builds: `bindx-service/src/main/cpp/qnn/include/` (QAIRT headers) and `bindx-service/src/main/jniLibs/` (prebuilt runtime libraries, including `libsherpa-onnx-c-api.so`, which `libbindx_stt.so` links against). A clone with the headers but not `jniLibs/` configures cleanly and then fails inside ninja with `error: '...libsherpa-onnx-c-api.so', missing and no known rule to make it` — that is a missing prerequisite, not a broken build.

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
