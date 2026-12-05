# CallSync 0.5.0 — configurable attendance (QA candidate)

## Status — implemented locally, HOLD general employee rollout

Android app **0.5.0 / versionCode 9**, backend **0.5.0**. This is a coordinated backend + dashboard + Android update, not an Android-only overlay. Existing call ingestion still uses the compatible selected-SIM protocol `0.3.0` intentionally.

Attendance is implemented and locally tested as described below. The updated 0.5.0 GitHub emulator workflow has **not** been run by this assistant, and no real-phone attendance acceptance or production signing has been performed. The previously green 0.4.2 CI does not certify this new version.

## Included employee experience

Home → **Attendance · Check In / Check Out** (also Settings → Attendance & corrections).

- Shows server-selected shift date, assigned timing, work mode, grace period, check-in/out and elapsed duration.
- Explicit check-in/out, confirmed only after server acknowledgment. No SIM selection or Call Log/Phone permission is required for attendance. Call sharing can stay paused.
- Server receipt timestamps, in IST for display. A phone-supplied punch timestamp is rejected; changing phone clock does not set attendance time.
- Seven-day / 30-day and custom date-range history, up to 366 inclusive days.
- Employee time-correction requests with reason, proposed IST timestamps and visible admin decisions. Requests do not change attendance before approval.
- On an uncertain submission, original request ID/body is retained privately, scoped to enrollment and server. The user explicitly retries the same request. No automatic offline check-in or invented success. If the first request never arrived, retry uses the new server receipt time, not the original offline tap time.
- Missing checkout is flagged, not automatically filled.

## Admin → Attendance

### Shifts & effective-dated assignments

Use **Configure shift**:

- Company default, or an employee-specific policy.
- Shift name and start/end time (24-hour IST).
- Grace minutes (0–180).
- Weekly offs, independently selectable Mon–Sun. No selected off days means all days are working.
- Office / field / remote mode (classification only; not location verification).
- Effective-from date and a required reason.

No default company office hours are assumed. Until a policy applies, employee status is **Not configured**, and check-in is unavailable. Shifts must be 1–16 hours; overnight shifts are supported.

Every saved policy is an immutable revision. Employee overrides remain effective until a later employee policy or **Revert this employee to company policy** revision applies. Future effective dates are supported; backdated policy edits are blocked. Punched/explicitly marked records retain their saved policy snapshot, even if the company changes its timing later the same day.

### Calendar exceptions

**Add calendar exception** supports company holidays/weekly-off/working overrides and employee leave/off/working overrides. Choose an inclusive date range and reason. An employee-specific calendar entry takes priority over a company entry; calendar entries take priority over policy weekdays. **Inherit** removes that scoped exception.

Calendar changes are allowed today/future only and do not rewrite existing punched/marked records. For historical leave/absence, use **Mark status** on a date with a configured policy and no punches/pending correction. Explicit status marks require a reason and checked revision; prior status marks can be amended with a new audited revision. A punched date must use time-correction approval instead.

### Reports, corrections and history

- Header date/employee filters apply to attendance employee-day reports and the separate **Attendance Excel** download.
- Reports show Present, Late, Not checked in, Absent (admin marked only), Leave, Holiday, Weekly off and Not configured. Missing checkout is a separate flag, not loss of present/late status.
- **Not checked in is not automatically Absent.** Call counts and daily call targets do not decide attendance.
- **Correction approvals**: pending/approved/rejected requests. Approve/reject requires an admin reason. Approval is rejected if attendance revision changed after submission, if timestamps are invalid/future, or if intervals overlap another recorded/open shift. Rejection leaves attendance unchanged.
- **Correct times** lets an admin propose verified timestamps and a reason. It creates a pending correction; review and approve it in the same correction queue. This intentional two-step flow shares employee-correction validation/audit rules.
- **History** shows before/after snapshots, actor, reason and timestamp for actual punches, explicit status marks and approved corrections. Policy/calendar/request/decision actions are also written to the existing server audit table.
- Attendance export is a separate `.xlsx` workbook. Existing five-sheet call/targets Excel is unchanged. Attendance export contains employee/date/status, shift/mode, IST timestamps, elapsed hours, late minutes, missing checkout, source and revision. No unsynced or fabricated elapsed total is exported. Formula-like employee/shift names are escaped.

## Precise timing and safety rules

- One check-in/check-out pair per employee per shift-start date; one open attendance record per employee across all enrolled devices. This is not multiple-punch/break tracking.
- Check-in window is **two hours before assigned start through shift end**. This is a documented fixed guardrail in this version, not an admin-configurable setting.
- For an overnight shift, an open attendance record keeps its original shift-start date through checkout. After-midnight check-in during the preceding overnight shift uses that preceding date. Endpoints use IST.
- Late means server check-in is strictly later than shift start + grace. Check-in exactly at the grace boundary is present. `late_minutes` reports whole minutes after start, not minutes beyond grace.
- Open checkout may be completed within 48 hours of check-in. Older open shifts block new punches and require admin correction. There is no automatic midnight checkout or silent auto-close.
- Correction window: today / preceding 366 days, with an existing applicable policy, timezone-aware timestamps, no future timestamps and check-out after check-in by at most 48 hours. Proposed check-in must be inside that shift's check-in window. A complete pair is required for non-working-day corrections.
- SQLite transactions, unique employee/date and one-open indexes prevent concurrent multi-device duplicate attendance. Employee-scoped request IDs provide idempotent retries; reusing an ID for another action/body is rejected.
- Attendance is employee-scoped, not per phone. Revoked devices/disabled employees cannot punch. Admin routes retain existing session + CSRF protection.
- Demo mode blocks attendance mutations; test scripts use separate temporary synthetic databases.
- No GPS, selfie, geofence, biometric proof, overtime/payroll calculation, break deductions, leave-balance management, automatic reminders or multiple shifts per day are implemented. Work mode/check-in does not prove physical presence or productive work. Offline/server outages require refresh/retry or an audited correction.

## Verification actually completed locally

- **54 backend API tests passed**, including 28 new attendance tests plus the existing 26 privacy/call/target tests. Coverage includes grace boundary, overnight shifts, effective policies, employee overrides/inherit, holidays/leave, no automatic absence, request retries, simultaneous two-device check-in, revocation, approval/rejection/stale revisions, explicit absence/status revision, migration preservation and Excel.
- **35 JVM/framework checks passed per SDK on API 26, 28, 30 and 35**, zero failures/errors. This is Robolectric Android-framework simulation, not physical devices. Each run repeats 16 base checks; 19 framework checks run per SDK (including five new attendance checks). Total 140 executions across four runs, not 140 independent test cases.
- Attendance screen contract test uses a fixture produced by the real FastAPI endpoint against an isolated synthetic database. Checks include initial safe launch, real shift JSON rendering, paused-call/denied-permission independence, non-working disabled action, request session/server scope and actionable errors.
- Chromium browser integration with real ASGI routes: company policy form, real server employee punch, missing-checkout display, correction approval/history, calendar form and attendance Excel. Desktop/mobile screenshots captured; no JavaScript errors.
- Debug APK build: PASS.
- Minified **unsigned** release APK build: PASS (not a production-signed release).
- Instrumentation test APK: compiled. New attendance launch/recreation smoke test added for CI emulators API 26/35; **not executed locally**.
- Lint: **0 errors, 30 warnings**. Warnings remain; no production-readiness claim.
- Local release build initially exceeded resource limits; a separate R8 run with 768MB heap / 384MB metaspace succeeded. This is a sandbox build-resource issue, not an observed app crash.

## Upgrade safely in the existing Codespace

No live server, remote repository, phone or company database has been changed automatically.

1. Keep old APK/source and current signing arrangement. Do not uninstall/Clear Data to fix an update conflict; enrollment and pending calls would be lost. Use the same application ID and signing certificate for compatible updates. CI debug signing is not a stable production signing scheme.
2. Keep employee rollout paused. First review/push this source update and pass the new CI: backend, browser integration, emulator API 26/35, framework matrix, builds and lint. Artifact is deliberately named **CallSync-0.5.0-attendance-QA-NOT-employee-rollout**.
3. Before deploying server code, stop the existing pilot server cleanly during a coordinated maintenance window. Preserve the existing `server/data/pilot.sqlite3` database and runtime environment. Never delete/recreate it or run demo seed against it.
4. Back up source (`app`, `server` excluding runtime secrets/data, workflow) and use SQLite's backup API for the existing pilot DB. Plain copying a live WAL database is unsafe. Keep backups private and outside Git/source ZIPs. Example while server is stopped, from project root:

```bash
python - <<'PY'
from pathlib import Path
from datetime import datetime
import sqlite3
source=Path('server/data/pilot.sqlite3').resolve()
assert source.is_file(), 'STOP: existing database missing'
folder=Path('/workspaces/callsync-private-backups')
folder.mkdir(parents=True,exist_ok=True,mode=0o700)
target=folder/('before-attendance-'+datetime.now().strftime('%Y%m%d-%H%M%S')+'.sqlite3')
with sqlite3.connect(str(source)) as src, sqlite3.connect(str(target)) as dst:
    src.backup(dst)
target.chmod(0o600)
print('Private DB backup created:',target)
PY
```

5. Apply only verified source files from the supplied source overlay in the correct existing project/feature branch. The ZIP contains no `.env`, database, tokens, signing key, SDK or generated build files. Existing root Gradle files from working 0.4.2 are required.
6. Install pinned backend requirements if needed. Restart backend using **the same existing pilot database** and admin environment, `CALLSYNC_DEMO=0`. `init_db()` adds attendance tables/indexes idempotently and preserves employees, devices, calls and privacy policies. The upgrade does not backfill attendance from historical calls.
7. Verify `/api/health` reports **0.5.0**. Open dashboard and hard-refresh once for versioned JS. Confirm existing employees/call reports still appear before configuring attendance.
8. Admin → Attendance → Configure company shift effective today/future. Set real organization rules; no hardcoded example shift is created in the live database. Add employee overrides and holidays/leave as required.
9. On designated test phone, install compatible 0.5.0 candidate, verify startup + all tabs, open Attendance, then run a real server-confirmed check-in/out test. Recheck the affected employee phone startup. Keep SIM privacy test separate.
10. Only after acceptance on designated phones and stable signing/always-on server arrangements, proceed to a small pilot. Codespaces can stop; this feature does not make a stopped server reachable.

### Rollback boundaries

Do not drop the new tables or restore an old database over newly recorded attendance without a deliberate data-recovery plan. Old 0.4.2 app still uses existing call endpoints; it simply has no attendance screen. Android normally blocks lower versionCode installs. Rebuild prior source with a higher code and the same signing key if needed; do not casually uninstall. Preserve private DB backups and any new attendance records.

## Required remaining acceptance

- Updated 0.5.0 CI/emulators and actual affected-device startup.
- Compatible upgrade preserving real enrollment and pending calls.
- Real phone → HTTPS server → admin report check-in/out, lost-response retry, denied access and correction request/decision.
- Night-shift/date boundary on a designated test setup, phone clock wrong, offline server, request interrupted by navigation/restart, reboot/background and large fonts/TalkBack.
- Same employee on two test devices; actual organizational shift/leave policies confirmed by admin.
- No 26–100-phone attendance load, production security assessment or payroll certification has been completed.
