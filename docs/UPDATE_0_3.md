# Upgrade 0.2 → 0.3: selected SIM privacy and employee targets

This update is a pilot, not a guarantee of correct SIM attribution on every OEM. Physical dual-SIM acceptance tests are **mandatory** before using it for personal-call privacy. Work SIM selection controls sharing, not the Android permission itself.

## What is implemented

### Selected-SIM sharing
- Explicit consent 1.1; no SIM is preselected, and no calls are collected without a selection.
- Uses Android Telecom SIM-capable account handles and canonical `(account ID, component name)` identities. It does not infer SIMs from phone numbers, default dialer SIM, partial IDs, or guessed subscription-to-slot mappings.
- The provider query is restricted to selected identities, followed by an exact defensive predicate before payload construction. Missing/unselected identities never enter the outbox.
- Only selected account information is sent to the company server. A local hash of the complete observed SIM inventory is used to detect changes; unselected account details/counts are not sent. Selecting two SIMs is explicit, never a default.
- No verified active subscriptions, unsupported account attribution, duplicate/ambiguous account labels, removed/changed accounts, or missing permissions means collection stops or cannot start. On older Android phones slot mapping may not be available; do not guess ambiguous labels.
- Server policies are per device, revisioned, and have a sharing-start timestamp. The server rejects old clients, stale revisions, pre-policy calls, unknown identities, and calls outside selected accounts. It cannot cryptographically prove an untrusted client's physical SIM attribution; a compromised client/device is outside this pilot's guarantee.
- On app upgrade, unfiltered pending 0.2 outbox records are discarded and sharing starts paused. Employee must choose SIMs and consent again. The device token stays when an in-place Android update is possible.
- Changing/resuming SIM sharing clears pending calls and starts a new acknowledged time boundary. Calls before acknowledgment (including while offline) are not backfilled. Pausing is immediate locally; the server's configuration may be stale until it receives the change. In-flight uploads may finish.
- Observable account/subscription changes require selection again. Android does not expose a universal, reliable physical-SIM replacement identity to normal apps. A swap that reuses identical exposed identifiers may not be detectable; this is not certified per-SIM isolation. Prefer company phones if strict separation is essential.
- Shared SIM-account IDs can be sensitive OEM identifiers; protect the selected-SIM metadata as employee data. Unselected SIM identifiers remain local.

### Employee reports and targets
- Employee app → **My performance and targets**. Today, yesterday, last 7 days, or custom inclusive IST date range.
- Read-only, bearer-authenticated `/api/device/performance`. Employee identity is derived from the token, not a URL/query employee ID. Data is the same server-aggregated actuals that admin analytics uses.
- Count/unique/connected/missed/talk/average metrics and daily outgoing/unique/talk-time targets. Unique targets use all shared call types; they are not outgoing-only unique counts. Daily uniques are not summed into a distinct-number count for the entire range.
- Pending uploads are excluded from reports until acknowledged. The app labels server snapshots and offline/stale copies; there is no claim of real-time completeness.
- Dashboard → **Targets & progress**, or Employees → **Set targets**. Assign an employee date range, outgoing calls/day, unique numbers/day, and talk minutes/day. All dates inclusive IST; target minute values become seconds internally.
- Targets are stored by date, not a mutable single employee default. Past target dates cannot be edited via the API. Today's targets can be changed; save actions include settings in the audit table. There is no automatic recurring weekly schedule: assign a date range and then mark leave/off dates explicitly.
- Zero = no goal for that metric. Day off requires all-zero goals and is not marked as a missed target. Actual calls can still exist on an off day; a day-off target is not a collection/pause schedule.
- Excel: fifth **Daily targets** sheet with target, actual, and remaining. Date/employee filters apply; call type/search do not redefine target actuals. That scope is recorded in Overview.
- Historical pre-0.3 uploaded calls are retained and may include all SIMs. Both employee and admin reports include the same retained history. They are not retrospectively work-SIM-only. Cleanup requires a separate, authorized deletion after backup.

## Safe rollout order (the assistant can guide one step at a time)

1. Pause sharing in the old app after checking/syncing important pending work calls. Pause clears pending uploads. Do not uninstall yet.
2. Back up the live SQLite database with `server.manage backup`. Confirm the actual data path (the Codespaces walkthrough uses `server/data/pilot.sqlite3`). Do not send the database or secrets in chat or commit them to Git.
3. Work on `feature/sim-privacy-targets`, leaving `main` unchanged until validation.
4. Upload the new source ZIP, extract outside the repository, copy only source into the repository root. Do not copy a `.git`, `.env`, or data directory from elsewhere. The update archive excludes all of them.
5. Run `python3 -m pytest server/tests -q`. Test databases are temporary; these tests do not alter your live database.
6. Commit the updated source/workflow on the feature branch, excluding ZIP/APK files and secrets, and push that branch. CI runs API tests, Android debug build, six pure policy unit tests, and Android lint.
7. Stop the old backend with Ctrl+C in **its server terminal only**. Restart the new server with the **same database path** and the private admin initialization environment. An additive, idempotent migration creates new tables and adds call columns; no employee/device/call tables are dropped. Existing admin password hashes remain; changing startup env does not reset an existing password.
8. Refresh the dashboard (Ctrl+Shift+R), verify health `/api/health` reports 0.3.0, check old records and Targets & progress. Old APK uploads are deliberately blocked with 426 after this point; do not troubleshoot this by disabling the privacy guard.
9. Install the new APK. In-place update requires the same package and signing key. GitHub-hosted debug builds may use different keys; if Android rejects the update, do not immediately uninstall. Confirm pending data/backups first. If a reinstall is necessary, revoke the old device, reinstall, generate a new enrollment code **for the existing employee**, and consent/select SIMs. Uploaded employee history remains on the server; local token/settings/cache are lost on uninstall.
10. Keep a long-lived company signing key securely for real releases. No production key/password is included in this package. Do not commit signing keys to Git. Debug signature compatibility with your already-installed APK is not guaranteed.
11. Complete the tests below on your own phone, then a small representative pilot. Merge the feature branch only after validation and plan the permanent private HTTPS deployment. Codespaces is still a temporary test server, not permanent hosting.

## Required real-phone tests (not executed in this workspace)
- Select only the intended work SIM; verify Android account labels, especially same-carrier or eSIM phones. Do not guess when ambiguous.
- Make a known work-SIM outgoing and incoming call: number/type/duration should match the phone's own log after upload.
- Make a controlled, non-sensitive test call on the **unselected** SIM: no record or personal-call count should be sent to admin. Review server call records and local behavior before making actual personal calls.
- Unknown/missing account metadata must not fall back to a SIM or upload. Unsupported OEM attribution must stop capture.
- Pause, switch selection, resume, airplane mode, reboot, subscription changes, SIM removal/replacement, call waiting, and dual-SIM calling; confirm queue clearing and policy acknowledgment boundaries.
- Check 0.2 uploads are blocked by the new server, including existing old tokens.
- Assign targets and an off day; compare employee Today/Yesterday/custom dates, admin employee filter, and Excel against exactly the same dates. Verify remaining counts do not become negative after exceeding a goal.
- Compare daily vs period distinct-number semantics; repeated numbers across dates should not inflate the period distinct count.
- Test offline reporting: cached reports must be labeled stale and not counted as a new sync.

## Rollback

Keep both a source commit and the pre-upgrade backup. Prefer fixing forward. Do not switch to 0.2 while expecting SIM privacy: old client/server behavior is unrestricted. Keep phones paused during rollback. A full restoration should use a separately restored backup at an isolated path, followed by verification and employee notice; it can discard records received since the backup. Never delete the current database casually. Backups/WAL and privacy-retention responsibilities still apply.

## Verification for this package

- Backend: 26 tests pass (original regression tests adapted to selected-SIM policy + new privacy/scoping/targets/migration tests).
- Android: debug APK build successful; six pure JVM exact-match policy tests pass; lint completes with 0 errors and 60 warnings.
- Chromium: regression UI smoke and five-sheet Excel download pass; target assignment, filtered progress, acknowledged sharing-status display, and mobile target view checked with synthetic data, no JavaScript page errors.
- No physical-device/dual-SIM capture, release-signing runtime, or 26–100 employee load test was performed here.
