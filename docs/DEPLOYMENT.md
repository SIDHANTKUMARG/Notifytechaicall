# Deploy your private company pilot

This is a single-company, single-server pilot. No real server, domain, cloud account, or permanent hosting has been provisioned by this implementation. The workspace preview is not an employee production endpoint.

## 1. Decide the employee data policy first

Use company phones where possible. Document which call metadata is collected, why, who can access it, how long it is retained, how employees can pause/disconnect, and how deletion requests are handled. All enabled SIM call records may include personal calls. Obtain appropriate legal/privacy review for your actual use and location. The app's consent checkbox alone does not settle employment-law or privacy obligations.

## 2. Prepare a server and domain

- Linux VM with Docker Engine + Docker Compose v2. Start with at least 2 GB RAM and persistent encrypted storage; validate capacity for your real call volume.
- A public hostname, such as `calls.yourcompany.com`, with DNS pointing to the VM.
- Firewall: allow 80/443 for HTTPS issuance/access; restrict SSH to administrators. Do not expose port 8000 publicly.
- Keep the operating system and container dependencies patched. The pinned versions are a reproducible development baseline, not a promise of ongoing security maintenance.

Copy the repository, then:

```bash
cp .env.example .env
chmod 600 .env
# Edit .env locally (do not commit it):
# CALLSYNC_ADMIN_EMAIL=your real admin email
# CALLSYNC_ADMIN_PASSWORD=a unique random password of at least 12 characters
# CALLSYNC_DOMAIN=your actual DNS hostname, without https://
docker compose up -d --build
docker compose logs --tail=50 web caddy
```

The compose configuration forces non-demo mode and secure cookies, stores SQLite in a persistent Docker volume, binds the direct web port to loopback, and puts Caddy in front for TLS. Docker configuration is supplied but was **not deployed or Docker-tested in the workspace**.

Open `https://YOUR_ACTUAL_HOSTNAME/`. Sign in using your private admin credentials. A production database has **no seeded employees or sample calls**. The demo password works only in explicit demo mode.

The initial admin is created only when the database is empty. Editing the password environment variable later does not change an existing account. Use the reset command below.

## 3. Build your APK

Use Android Studio or the wrapper with JDK 17 and SDK 35:

```bash
./gradlew :app:assembleDebug :app:lintDebug
```

For a real rollout, use **Android Studio → Build → Generate Signed App Bundle / APK → APK** to create a release APK with **your own persistent signing key**. This repository has no production signing key or signing passwords. Release builds without a configured signing step are unsigned and cannot be distributed as a finished installer.

- Back up your keystore securely, outside Git.
- Keep the same signing key for future updates; increment `versionCode`.
- Debug package ID: `com.notifytechai.callsync.debug`.
- Release package ID: `com.notifytechai.callsync`.
- The supplied test APK is debug-signed and debuggable, not an employee production build.
- Because the server URL is entered during enrollment, a new build is not needed for a server hostname change (disconnect/re-enroll to change the saved endpoint).
- Share APKs through an authenticated company channel. Do not ask employees to disable platform security scanning. Respect Android installation and restricted-permission controls.

There is no automatic APK updater, public APK hosting, or MDM integration in this version. Maintain your own trusted distribution channel.

## 4. Onboard employees

1. Dashboard → Employees → Add employee.
2. Choose Enroll phone. This creates a 24-hour one-time code; generating another invalidates prior unused codes for that employee.
3. Share the server origin and code privately with the intended employee. Enrollment is possession-based identity verification, so verify who receives the code. No OTP/SSO or employee password login is implemented.
4. Employee installs the company APK, enters the trusted HTTPS origin and code, reads the disclosure and consents, and grants Call logs/Phone permissions.
5. Confirm the device appears under Devices & consent. Make test calls and manually verify durations and counts.
6. Roll out first to 2–3 representative phones. Follow `EMPLOYEE_PILOT.md` before the wider 26–100 employee rollout.

HTTPS is required by the Android app; do not enter `localhost` on an employee phone to reach your computer. Self-signed certificates are not trusted by default, and TLS verification is not bypassed.

## 5. Run without Docker (alternative)

```bash
python -m venv .venv
source .venv/bin/activate
pip install -r server/requirements.txt
export CALLSYNC_ADMIN_EMAIL='YOUR_ADMIN_EMAIL'
read -rs CALLSYNC_ADMIN_PASSWORD; export CALLSYNC_ADMIN_PASSWORD
export CALLSYNC_DB='/your/private/data/directory/callsync.sqlite3'
export CALLSYNC_DEMO=0
export CALLSYNC_COOKIE_SECURE=1
python -m uvicorn server.app:app --host 127.0.0.1 --port 8000 --workers 1 --no-access-log
```

Place a maintained HTTPS reverse proxy in front. Run as a dedicated non-root OS user under your process supervisor. Set a request-body limit of 1 MB and edge request throttling. The built-in login/enrollment throttling is process-local; do not treat it as distributed abuse protection. Do not enable cross-origin APIs without a separate CSRF/CORS design review.

Disable ordinary access logs because URLs can include number searches. Audit entries record admin actions and export/purge counts, not entire call payloads. Audit-read UI, immutable audit storage, external alerting, and comprehensive read-access audit trails are not implemented.

## 6. Back up and restore

Use SQLite's backup API; do not simply copy the live main file while WAL writes are running.

```bash
# On a private deployment, set CALLSYNC_DB to the actual database path first.
python -m server.manage backup --output /secure/new-backup.sqlite3
# Container example, writing inside the persistent data volume:
docker compose exec web python -m server.manage backup --output /data/backup-2026-12-03.sqlite3
```

Encrypt, restrict permissions, and move backups to appropriate protected storage. Test restore procedures on an isolated copy. Stop the web service before restoring the chosen SQLite backup into the configured data path; do not combine a restored main database with stale `-wal`/`-shm` sidecars. Restore ownership for the service user. Backups contain call metadata, password hashes, device token hashes, and sessions.

## 7. Retention and deletion

No automatic retention schedule is enabled. Choose your policy, back up first, and use the operator-only command. The date boundary below is **UTC**, not the dashboard's IST date.

```bash
# Dry run: count matching records; nothing is deleted.
python -m server.manage purge-calls --before 2026-10-01
# After verifying policy and scope:
python -m server.manage purge-calls --before 2026-10-01 --execute
# Optional employee scope:
python -m server.manage purge-calls --before 2026-10-01 --employee-id 5 --execute
```

Call metadata deletion does not remove employee identity, device consent, audit history, or old backups. Handle those under an authorized company process as appropriate. SQL deletion is not secure erasure of storage sectors/WAL/backups. Use encrypted storage and appropriate key/backup lifecycle management. A full employee-erasure workflow is not implemented.

On Android, pending records stay in app-private storage until acknowledged, paused, disconnected, or app data is cleared. Successfully acknowledged payloads are cleared from the local outbox; non-payload dedup markers older than 30 days are removed during scans. Backup is disabled for the Android app, and the device token uses Android Keystore encryption. The local outbox and server SQLite database do not implement application-level encryption at rest; rely on device security and encrypted server storage, and review your threat model.

## 8. Reset admin password / revoke access

```bash
python -m server.manage reset-admin-password --email YOUR_EXISTING_ADMIN_EMAIL
# Or via Docker:
docker compose exec web python -m server.manage reset-admin-password --email YOUR_EXISTING_ADMIN_EMAIL
```

This interactively requests a new password and invalidates all existing administrator sessions. Disabling an employee revokes all devices and unused codes. Re-enabling does not revive old tokens: enroll again. Revoking a device blocks future ingestion; it does not remotely erase queued data on a disconnected phone or delete uploaded history. The phone checks the server's rejection on its next attempted sync. Local disconnect attempts server-side revocation; if offline, the administrator should revoke the old device manually.

## Before broader rollout

- Real-device capture, offline/reboot/battery behavior, installer permission allowlisting, and release-signing validation.
- Private HTTPS hosting, administrator credential security, backups, recovery testing, and retention schedule.
- Load testing at your actual calls/day and report ranges. Single SQLite instance/WAL is intentional for the pilot; migrate to PostgreSQL + background exports if performance or reliability requires it. Never mount the SQLite volume on shared network storage for multi-instance writes.
- Multiple administrators, MFA/SSO, RBAC, multi-company tenancy, production monitoring, and employee self-service data access are future work, not implemented features.
