# NotifyTechAI CallSync 0.5.0 — attendance QA candidate

A company-owned **Android SIM-call analytics pilot** with a private employee APK, authenticated backend, company admin dashboard, and Excel reports.

**Status:** implemented and build-tested pilot, not a production-certified service. Single-company deployment; not a multi-tenant SaaS. Real-phone capture and OEM reliability have not been validated in this workspace.

![Dashboard using synthetic sample data](docs/screenshots/dashboard.png)

## New in 0.5.0 — configurable attendance (QA candidate)

See [attendance setup, verification and safe upgrade guide](docs/ATTENDANCE_0_5.md). **This version requires the backend update as well as Android. General employee rollout remains on hold pending new CI/emulator and real-phone attendance acceptance.**

- Admin company/employee shifts, grace, weekly offs, work mode, effective dates and holidays/leave.
- Native Attendance screen from Home/Settings: explicit server-confirmed check-in/out, history and correction requests; independent of call sharing/permissions.
- Overnight shift-start dates, duplicate-command protection, one open record per employee and audited admin approvals/status corrections.
- Attendance-specific Excel export. Call counts never automatically mark an employee absent.
- No GPS/selfie, payroll, break tracking, multiple daily shifts or automatic offline punches.

## New in 0.3.0 — SIM privacy + employee targets

See [the upgrade and rollback guide](docs/UPDATE_0_3.md) **before updating an existing installation**. Back up the live database and pause old apps first. The new server blocks unrestricted 0.2 uploads (HTTP 426). Existing uploaded history is preserved, not retroactively made SIM-private.

- Employees explicitly select work SIM phone accounts; there is no default/all-SIM selection.
- Device-side provider query + exact composite account-ID/component checks exclude unselected/unknown calls before the outbox. Only selected account settings reach the server.
- Per-device versioned policy and sharing-start boundary are server-acknowledged before new collection. Policy changes clear pending local records; in-flight requests may finish.
- Observable SIM/account-inventory changes stop collection and require confirmation. OEMs may expose ambiguous/unsupported identities: fail closed, do not guess. Identical reused identifiers cannot universally prove a physical SIM swap.
- Employee **My Performance** uses bearer-scoped server reports: today, yesterday, seven days, custom date range, counts/talk time, and day-wise target progress. No other employee's report is accessible through this API.
- Admin **Targets & progress**, employee **Set targets**, and sharing-configuration status. Assign daily outgoing/unique/talk-time goals over an inclusive date range; mark leave/day off. Zero means no goal for that metric. Past target dates are locked; today's goals may be edited and saved actions are audited.
- Excel now includes a fifth **Daily targets** sheet. It respects date/employee filters but intentionally ignores call-type/search filters; this is stated in the workbook.

These are build/API-tested pilot features, **not physically dual-SIM-verified**. Test work and personal SIM calls before employee rollout. Number normalization, captured metadata, and Android reliability limits below still apply.

## Included

- Employee profiles and teams; active/disabled access.
- Expiring, one-use enrollment codes tied to an employee (24 hours).
- Visible employee disclosure and consent before enrollment and permission requests.
- Android call-log capture for incoming, outgoing, missed, rejected, blocked, voicemail, externally answered, and unknown records.
- Actual call-start timestamps and SIM account IDs when Android supplies them.
- App-private SQLite outbox, retry/backoff, periodic catch-up, and idempotent uploads.
- Android Keystore-encrypted device bearer token; server stores token hashes only.
- Pause/resume and disconnect on the employee phone; admin device revocation.
- Dashboard: totals, distinct normalized numbers, connected calls, total talk time, average talk time, and connection rate.
- Employee/date-range filtering, daily charts, searchable/paginated call records.
- Excel export with **Overview, Daily, Employees, Call records, and Daily targets** worksheets.
- API tests, browser smoke test, Android build/lint CI, Docker/Caddy deployment configuration.

## Try the synthetic dashboard locally

Requires Python 3.11+ (tested with 3.13).

```bash
python -m venv .venv
source .venv/bin/activate
pip install -r server/requirements.txt
CALLSYNC_DEMO=1 CALLSYNC_COOKIE_SECURE=0 CALLSYNC_DB=server/data/demo.sqlite3 \
  python -m uvicorn server.app:app --host 0.0.0.0 --port 8000
```

Open `http://localhost:8000` and click **Use demo credentials**:

- Email: `demo@notifytech.ai`
- Password: `DemoPreview!2026`

Demo mode seeds fictional employees and synthetic numbers/calls. It **blocks real device enrollment and call ingestion**. Never use demo mode for employee data. The demo database is separate from a private deployment. Shared demo changes are not private.

> `CALLSYNC_COOKIE_SECURE=0` is for local HTTP testing only. The hosted workspace preview and real deployment use secure cookies over HTTPS.

## Set up for your own employees

See [Deployment guide](docs/DEPLOYMENT.md) and [Employee pilot checklist](docs/EMPLOYEE_PILOT.md).

1. Deploy a **private HTTPS backend** with `CALLSYNC_DEMO=0`, a fresh database, and your own strong administrator credentials.
2. Build and sign your company APK with your own signing key. Use the supplied debug APK only for initial device testing.
3. Sign into the dashboard → **Employees → Add employee → Enroll phone**.
4. Securely share the server URL and one-time code with that employee.
5. The employee installs the APK, reads the disclosure, consents, enrolls, and grants Phone/Call log permissions.
6. Make work SIM calls, then use **Sync now** and verify the actual Android call-log durations against the dashboard.
7. Choose dates/employee and click **Export Excel**.

No Google Sheets, Apps Script URL, or external analytics account is needed for the new version. Historical webhook code lives in `legacy-webhook/`; the original flow document is historical and no longer describes the current API.

## Metrics: exact definitions

| Metric | Definition |
|---|---|
| Total calls | Every ingested call-log record in the selected time/employee/type/search filters, including missed/rejected/other types. |
| Unique numbers | Distinct normalized non-empty phone numbers across all matching call types. Repeated calls to the same number count once. This is **not** a count of only connected calls. |
| Incoming / outgoing | Records with Android's incoming/outgoing type. Outgoing attempts with duration 0 remain outgoing. |
| Connected calls | Incoming/outgoing records whose reported duration is greater than 0 seconds. This is a proxy based on Android metadata, not a guarantee a person answered. |
| Total talk time | Sum of duration for connected incoming/outgoing calls. |
| Average talk time | Total talk seconds ÷ connected calls; 0 when none are connected. Backend retains one decimal; dashboard rounds seconds for display. |
| Connection rate | Connected calls ÷ all incoming/outgoing attempts × 100. Missed/rejected/other types are excluded from this denominator. |
| Reporting date | Call **start time**, converted to Asia/Kolkata. Start/end dates are inclusive in IST. |

Defaults normalize Indian 10-digit numbers and `0`/`+91` variants together. This is a pragmatic India-only normalizer, not a global numbering library. Withheld numbers are excluded from unique-number counts. An Android SIM account ID is not guaranteed to be a friendly "SIM 1"/"SIM 2" label.

## Android build

Requirements: JDK 17, Android SDK platform 35, SDK licenses, and internet access to Gradle/Maven.

```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
# app/build/outputs/apk/debug/app-debug.apk
```

The project now uses a standard root `app/` layout, a valid Gradle wrapper, Gradle 8.7, AGP 8.6.1, Kotlin 2.0.21, and target SDK 35. Minimum Android version is 8.0 (API 26).

For memory-constrained build machines:

```bash
./gradlew :app:assembleDebug --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs='-Xmx512m -XX:MaxMetaspaceSize=256m' \
  -Pkotlin.compiler.execution.strategy=in-process
```

## Tests

```bash
python -m pytest server/tests -q
# Optional: running demo required; install browser + OS dependencies first.
pip install playwright
playwright install --with-deps chromium
python -m server.tests.browser_smoke
```

See [Verification results](docs/VERIFICATION.md) for what was actually run and what still needs validation.

## Architecture

```text
Company admin → web dashboard → cookie-authenticated admin API
                             → SQLite/WAL company database
Employee Android app → consent + one-time code → device bearer token
SIM call log → call-end WorkManager job / periodic catch-up
             → local SQLite outbox → HTTPS batch API → idempotent calls table
                                              → analytics / Excel export
```

Dashboard assets are served by the backend, with no third-party scripts, fonts, or analytics. Browser API calls use relative URLs. SQLite is used for a **single-instance pilot**; benchmark your real call volume before rolling out to all 26–100 employees. Reports aggregate in SQL and call-record pagination happens in SQL. Excel exports are limited to 50,000 records per workbook and date ranges to 366 days. Split larger exports by employee or period. Migration to PostgreSQL, a job queue for large exports, SSO/MFA, multiple admin roles, and high availability are not implemented.

## Privacy and operating limits

- Version 0.3 shares only exact, selected work-SIM accounts after a server-acknowledged selection/resume. Android permission is still whole-call-log access. Personal calls made on a selected work SIM are also shared. Existing pre-0.3 history may include all SIMs; the upgrade does not delete it. Prefer company/work phones.
- No call audio, contact-book access, SMS, location, WhatsApp calls, or iPhone support.
- It is not hidden tracking software. Employees can pause/disconnect. Pausing discards pending local records and excludes the paused interval. In-flight uploads may finish. Previously uploaded records remain until company retention/deletion actions.
- No pre-consent history import. Calls starting before enrollment/resume or the acknowledged current SIM policy are excluded, even if they end later. Calls during configuration/network-ack delays are not backfilled.
- Android may delay/deny jobs. Periodic work has a 15-minute minimum, not a strict schedule. Force-stop, battery restrictions, denied/restricted permissions, late/deleted logs, device clock errors, and OEM behavior can cause gaps. There is no guarantee of complete capture.
- Private APK installation does **not** bypass Android's restricted call-log permission controls. Validate your distribution/installer and phones; managed deployment may be necessary on some devices. No Play Store eligibility claim is made.
- See deployment docs for HTTPS, backups, operator deletion, database access, and retention requirements. A checkbox is not a substitute for appropriate employee notices, lawful processing, access controls, and company policy.

## Repository map

```text
app/                    Android employee app
server/app.py           Admin + device APIs, auth, export
server/analytics.py     SQL analytics and IST reporting boundaries
server/db.py            Additive SQLite schema migration
server/features.py      SIM policies, employee reports, daily targets
server/static/          Responsive admin dashboard (HTML/CSS/JS)
server/tests/           API and optional browser tests
server/manage.py        Operator backup, retention purge, admin password reset
.github/workflows/      Backend tests + Android APK/lint CI
compose.yaml            Single-server pilot deployment
Caddyfile               HTTPS reverse proxy
legacy-webhook/         Original Apps Script integration (not used)
docs/                   Setup, validation, and pilot checklists
```
