> **0.3 update:** This document records the original 0.2 baseline. Current results and limitations are in [UPDATE_0_3.md](UPDATE_0_3.md).

# Verification results — 3 December 2026

## Actually executed in the workspace

| Check | Result |
|---|---|
| Backend API tests | **17 passed** using pytest and FastAPI TestClient against fresh temporary databases. |
| Android compilation / packaging | **BUILD SUCCESSFUL** for `:app:assembleDebug` using JDK 17, Gradle 8.7, SDK 35, AGP 8.6.1, and Kotlin 2.0.21. |
| Android lint | `:app:lintDebug` completed successfully; **0 errors, 35 warnings**. |
| APK signature | Verified with Android SDK `apksigner`; Android Debug certificate. |
| Browser smoke | Chromium exercised demo login, date presets, employee filtering, call type/search, demo enrollment blocking, four-sheet Excel download, devices, settings, 390px mobile layout, and logout. Passed with no JavaScript page errors. |
| Workbook download | Browser-downloaded XLSX opened with openpyxl; four expected worksheets verified. Test sample contained 5,584 synthetic records for the 30-day selection. |
| JavaScript syntax | `node --check server/static/app.js` passed. |
| Python syntax | `python -m compileall -q server` passed. |
| Git whitespace | `git diff --check` passed. |

Lint warnings are primarily hardcoded English UI text, newer dependency-version suggestions, synchronous preference writes, string internationalization, unused theme resources, and UI/backup-rule recommendations. These were not represented as a warning-free production audit. Localization and visual Android device testing remain future work.

The first unconstrained Gradle attempt exceeded the workspace's resource budget; the completed build used one worker, a 512 MB heap, 256 MB metaspace, and in-process Kotlin compilation. No real-phone testing was inferred from build success.

## API test coverage

- Authentication, missing session, logout invalidation, CSRF request header.
- Invalid login and process-local attempt throttling.
- Employee validation and duplicate email handling.
- One-time enrollment, expiry, and required consent.
- Idempotent duplicate call ingestion.
- Phone-number normalization and distinct-number count.
- Talk-time average using connected calls, not all attempts.
- Correct inclusive IST date boundaries, including midnight.
- Empty reports, zero-call days, and date-range validation.
- Employee disable, device revocation, and employee re-enable semantics.
- Employee-initiated server-side disconnect.
- Atomic validation rollback, invalid duration/type/timezone/future date, pre-consent rejection, and batch-size limit.
- Employee/type/search filters and SQL pagination response behavior.
- Four-sheet Excel structure, IST timestamps, and formula-injection safety.
- Device list does not expose raw bearer tokens or token hashes.
- Public demo blocks real enrollment and ingestion.

## Test APK

- File: `NotifyTechAI-CallSync-0.2.0-test.apk`
- Package: `com.notifytechai.callsync.debug`
- Version: `0.2.0` (versionCode 2)
- Minimum Android: API 26 / Android 8.0
- Target Android: API 35
- Signing: development/debug, not a company production signing identity
- SHA-256: `d732534991c3ae23889db230cf45dee84c869794cfed7e406147a57fb1be044f`

This APK needs a **private non-demo HTTPS server and an employee enrollment code** to test real syncing. The public/synthetic preview intentionally cannot accept employee phones or real call metadata.

## Not verified / not done

- Installation, permission grant/installer allowlisting, or actual SIM-call capture on a physical phone or Android emulator.
- Dual-SIM/OEM/background/reboot/force-stop reliability in the real world.
- Production release signing, R8 release runtime validation, or safe update distribution.
- Docker/Compose/Caddy deployment, public DNS/TLS issuance, or permanent hosting.
- Load testing for 26–100 real employees; implemented SQL aggregation and bounded pagination are not a capacity certification.
- Penetration testing, legal/privacy review, production monitoring, MFA/SSO, distributed rate limiting, and disaster-recovery validation.
- GitHub changes were not committed or pushed; implementation files are in the workspace/source archive.

See `EMPLOYEE_PILOT.md` and `DEPLOYMENT.md` before connecting employee phones.
