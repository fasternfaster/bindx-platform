# Contributing to BindX Android

Thank you for your interest in contributing to the on-device AI ecosystem!

## Development Environment Setup

1. **Prerequisites:**
   - Android Studio Ladybug (2024.2+) or higher
   - JDK 17
   - Android SDK API 35 + NDK 26.1+
   - CMake 3.22.1+

2. **Clone & Build:**
   ```bash
   git clone https://github.com/fasternfaster/bindx-platform.git
   git clone https://github.com/fasternfaster/bindx-open.git
   cd bindx-platform
   ./gradlew assembleDebug
   ```
   Clone both repositories into the same parent directory. The platform build includes `../bindx-open`.

   The native QNN target needs the Qualcomm AI Runtime SDK on this machine. Those files are gitignored. Follow `bindx-service/src/main/cpp/qnn/README.md`.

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
