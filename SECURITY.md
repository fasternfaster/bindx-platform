# Security Policy

## The Zero-Trust Architectural Guarantee

The BindX ecosystem enforces a strict security boundary by separating the inference runtime from network capabilities:

1. **Zero Internet Daemon (`org.bindx.runtime`):**
   - The manifest intentionally omits `android.permission.INTERNET`.
   - The OS kernel physically blocks socket creation and outbound network traffic at the Linux UID level.
   - Any third-party security auditor can inspect the APK manifest with `aapt dump permissions bindx-service.apk` or Android OS App Info to verify the absence of internet permission.

2. **Calling App Authentication:**
   - Callers are verified via `Binder.getCallingUid()` and their cryptographic APK signing certificate SHA-256 fingerprint.
   - Unauthorized callers are stopped by `AppAuthenticator` and routed to the user consent bottom-sheet.

3. **Cloud Gateway Isolation:**
   - `org.bindx.manager.service.CloudGatewayService` is secured with a `signature`-level permission (`org.bindx.manager.permission.BIND_CLOUD`).
   - Third-party apps cannot bind to this service directly. Only the official `bindx-service` APK signed with the same developer key can bridge cloud fallback requests.

## Reporting a Vulnerability

If you discover a security vulnerability or IPC bypass within BindX, please do not open a public GitHub issue.

Please report vulnerabilities privately via [GitHub Private Vulnerability Reporting](https://github.com/fasternfaster/bindx-platform/security/advisories/new) or by emailing:
**security@bindx.dev** with "BindX Security" in the subject.

We respond within 48 hours and coordinate a coordinated disclosure timeline.
