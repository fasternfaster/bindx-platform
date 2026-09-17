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
   git clone https://github.com/bindx-org/binder-service-android.git
   cd binder-service-android
   ./gradlew assembleDebug
   ```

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

## Submitting Pull Requests

1. Fork the repo and create your feature branch: `git checkout -b feat/my-feature`.
2. Ensure all unit tests pass: `./gradlew testDebugUnitTest`.
3. Submit your PR against `master` with a clear description of your changes.
