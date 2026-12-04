# CallSync Android 0.4.0 — pilot update

## What this package is

Native Android employee-app update implementing the approved visual direction. App version **0.4.0**, versionCode **5**. It uses the existing **0.3 backend** and the selected-SIM upload protocol named `0.3.0` (this protocol identifier is intentional, not the app version).

The accompanying ZIP is an **Android-only overlay**, not a server deployment. It contains `app/` source and this guide. No server code, database, credentials, enrollment tokens, SDK, signing key, or build cache is included. Existing root Gradle files from the previously supplied 0.3 project are required.

## Included

- Native guided Welcome → Company connect → disclosure/consent → Android permissions → work-SIM selection → confirmation.
- Home with actual server target/progress, unique and connected counts, talk duration, last upload/pending status and seven-day activity chart.
- Employee-scoped reports: today, yesterday, seven days and custom inclusive date ranges up to 366 days; daily targets, remaining amounts and leave/day-off states.
- Privacy tab: explicit verified-account selection, confirmation, pause/resume and device-support explanations. No automatic SIM selection during initial setup.
- Settings: permissions, company connection, appearance, sync troubleshooting and disconnect.
- Green/white visual system, native icons/cards, system/light/dark appearance, screen-reader labels and actionable touch targets.
- READ_PHONE_NUMBERS manifest/runtime verification fix alongside Call Log and Phone permission checks.
- Bounded session/range-specific saved reports labeled stale, explicit unavailable/loading/errors instead of invented zero metrics. Cached reports hidden when report access is denied.
- Existing selected-account filtering remains before queue insertion. Selection changes clear pending local calls; collection requires server policy acknowledgment. Permission loss stops sharing and requires explicit resume.

QR enrollment, follow-up reminders and call outcomes are not implemented.

## Verification performed

- Android `assembleDebug`: PASS.
- Android JVM tests: **16 passed** (six existing SIM-filtering, six presentation/validation, four report contract/timestamp tests).
- Report parser tested against a fixture produced by the actual FastAPI employee-report endpoint with an isolated synthetic database. No production data/tokens are in the fixture.
- Backend regression suite: **26 passed**.
- Android lint: **0 errors, 22 warnings**. Warnings remain; this is not a lint-clean or production-certified release.
- Approved HTML preview was browser-tested separately. It is not a native Android runtime test.

**Not performed here:** native emulator/physical-phone UI interaction tests, real dual-SIM call attribution, OEM battery/background behavior, accessibility/device-size acceptance, 26–100-phone load testing, production security certification. The Android build and JVM tests do not establish those results.

## Safest first step — one administrator test phone

1. Keep the existing app installed. Record its visible last-sync/pending status and company connection. Resolve pending uploads before update if their retention matters. Do not send credentials or backups in chat.
2. Verify your existing server is running backend 0.3, not 0.2. This Android-only overlay does not upgrade the server or database. No server restart is required solely for this UI update.
3. Try installing `NotifyTechAI-CallSync-0.4.0-test.apk` **over** the existing test app.
4. If Android rejects it as a conflicting package/signature or downgrade, **stop**. Do not uninstall or clear storage as a workaround. Those actions lose local enrollment and queued calls. An in-place update requires the exact same application ID and signing certificate as the installed APK. Debug signing certificates can differ between this workspace and GitHub Actions, and between ephemeral CI runners.
5. After a successful compatible update, confirm the employee identity/server and saved SIM selection. Existing enrolled v0.3 users go to the workspace; new users get onboarding. Review permissions, especially Phone/phone-number access. If Android restricts sideloaded Call Log permission, use device settings/admin guidance; the app cannot bypass this.
6. Do the device acceptance checks below before employee rollout.

This is a **debug test APK**, package `com.notifytechai.callsync.debug`, not a production-signed company release. Keep the old APK and its signing arrangement available. Establish controlled company signing before distributing widely. Never upload a signing private key to chat or source control.

## Apply source update in the existing Codespace (optional)

Expected existing workspace: `/workspaces/Notifytechaicall`, branch `feature/sim-privacy-targets`. Confirm the correct repository/Codespace first. No remote changes have been made automatically.

Upload the ZIP outside the project, for example `/tmp/NotifyTechAI-CallSync-android-update-0.4.0.zip`. Then review and run:

```bash
cd /workspaces/Notifytechaicall
# Verify these describe your existing active project. Stop if not.
pwd
git branch --show-current
test -f app/build.gradle && test -f server/features.py && test -f gradlew || exit 1
# Back up app source OUTSIDE the repository; no database extraction is needed.
mkdir -p /tmp/callsync-ui-backups
tar -czf "/tmp/callsync-ui-backups/app-before-0.4.0-$(date +%Y%m%d-%H%M%S).tgz" app
python - <<'PY'
from pathlib import Path, PurePosixPath
from zipfile import ZipFile
root = Path.cwd().resolve()
assert str(root) == '/workspaces/Notifytechaicall', 'Wrong workspace — stop'
with ZipFile('/tmp/NotifyTechAI-CallSync-android-update-0.4.0.zip') as z:
    for name in z.namelist():
        p = PurePosixPath(name)
        assert not p.is_absolute() and '..' not in p.parts
        assert name.startswith('app/') or name == 'docs/UI_UPDATE_0_4.md', name
    assert z.testzip() is None, 'Corrupt ZIP'
    z.extractall(root)
PY
git diff --check
# Use JDK 17 and Android SDK 35, as in the existing workflow.
chmod +x gradlew
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug --no-daemon
# Review before any commit/push; do not add runtime data or secrets.
git status --short
```

Only after review, commit the intended Android source and guide to your existing feature branch and use your established CI process. **Neither this ZIP nor an arbitrary CI rebuild guarantees the signing certificate matches your installed app.** A successful build is not authorization to uninstall the old app.

## Physical phone acceptance — required

Use controlled test calls and administrator reports; do not rely only on the screen saying enabled.

- Fresh enrollment: no default work account; no collection before disclosure, permissions, explicit SIM confirmation and server ACK.
- Existing enrollment: correct employee and server preserved after compatible update.
- Grant/deny/permanently deny permissions; verify READ_PHONE_NUMBERS failure is resolved on the affected phone. Revoke permissions and verify local sharing stops.
- Select only Work SIM. Place controlled outgoing and incoming calls on Work SIM and Personal SIM. Compare Android call-log account mapping and dashboard records. Personal/unselected calls and unknown/ambiguous identities must not appear.
- Pause while online and offline: no new collection, queued local records discarded; server pause acknowledgment eventually shown. Already in-flight uploads may finish.
- Resume: fresh boundary; paused-period calls are not backfilled.
- Change selected SIMs and change/disable the device SIM inventory: collection must stop/reconfirmation be required; never silently substitute a fallback SIM. OEM identity reuse remains a limitation.
- Verify Home and Reports against admin metrics and IST dates. Test target assignment, zero/no target, day off, custom date validation, offline/stale state, authorization denied and retry.
- Verify dark/light/device appearance, rotation, back navigation, keyboard, large fonts, TalkBack, and narrow-screen layouts on actual supported devices.
- Reboot, background, force-stop/reopen, battery restrictions and temporarily unavailable server. Scheduling is Android-controlled, not guaranteed real time.
- Disconnect test account: local reports/enrollment/queue removed. If server disconnect fails offline, admin must revoke the old device manually.

## Privacy and pilot boundaries

Android grants whole-call-log access; filtering is app-side. Personal calls on the selected work SIM may be shared. No audio/contact-book/SMS/location collection is implemented. Unknown/unselected exact account identities are excluded. Physical attribution is OEM-dependent and cannot be universally proven for reused identifiers or compromised devices.

Uploaded historical records are not erased by pause, disconnect, selection change or this UI update; pre-0.3 records may contain all-SIM data. A successful sync is not proof of complete capture. Public Codespaces is temporary pilot infrastructure, not a production security assurance.

## Rollback

Keep source backup and the prior APK/signing arrangement. Android normally blocks installing a lower versionCode over a newer one. Prefer rebuilding the prior source with an increased versionCode and the **same signing certificate** when rollback is necessary. Do not casually uninstall or clear app storage; it destroys enrollment and pending local data. This Android-only update does not change the database schema, so no database rollback is part of it.
