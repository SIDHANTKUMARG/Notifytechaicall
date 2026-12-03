> For 0.3, also follow the selected-SIM and target tests in [UPDATE_0_3.md](UPDATE_0_3.md). No unselected/personal-call sharing is intended by the new client.

# Employee-device pilot checklist

Use the same **signed release APK** and trusted installation method planned for employees. The supplied debug APK is useful for development, not a substitute for release testing. This checklist has not been executed on real hardware in the workspace.

## Consent and identity

- [ ] Wrong/expired/already-used enrollment code is rejected.
- [ ] Consent is unchecked by default; enrollment is blocked until checked.
- [ ] The employee sees their correct name and trusted server URL.
- [ ] No pre-enrollment call history appears on the server.
- [ ] Call Log and Phone runtime permissions can be granted using your actual installer. If restricted permissions are installer-blocked, resolve using an approved deployment method rather than bypassing security controls.
- [ ] No contact, SMS, location, microphone, or audio-recording access is requested.

## Verify each call type against the phone's own log

Make distinct calls and compare start time, number, type, seconds, and SIM account:

- [ ] Outgoing, answered, >60 seconds.
- [ ] Outgoing unanswered (0 seconds).
- [ ] Incoming answered.
- [ ] Incoming missed.
- [ ] Rejected call; blocked calls where available.
- [ ] Repeated calls to the same number in `+91`, `0` and local formats count as one unique number.
- [ ] Unknown/withheld caller number is handled without app crashes and excluded from unique numbers.
- [ ] Dual-SIM calls, call waiting, back-to-back calls, and long calls; SIM account labels may be opaque IDs.
- [ ] VoIP/WhatsApp calls are not claimed as supported.

## Reliability tests

- [ ] Screen off and app backgrounded; compare prompt call-end sync and later catch-up.
- [ ] Airplane mode/offline calls, then restore data and verify queued uploads.
- [ ] Kill app process without force-stop; verify scheduled work resumes when Android permits.
- [ ] Force-stop app; verify no claim of capture while stopped, reopen and verify catch-up for remaining post-consent logs.
- [ ] Reboot, unlock, and test delayed WorkManager scheduling.
- [ ] Revoke permissions, observe status, restore permissions and use Sync now.
- [ ] Test at least one device from every intended manufacturer with normal and restricted battery settings.
- [ ] Correctly configured phone clock; incorrect clock must produce an actionable upload error rather than silently corrupt reports.
- [ ] Repeated upload attempts do not duplicate records.
- [ ] Logs deleted before capture and very late provider entries are documented as potential gaps; there is no completeness guarantee.

## Pause/disconnect/revocation

- [ ] Pause prevents future collection; pending local records are discarded (in-flight requests may complete).
- [ ] Make calls while paused; resume and verify those calls are excluded.
- [ ] Calls starting before resume but ending after are excluded.
- [ ] Disconnect clears local credentials/queue and requires new enrollment.
- [ ] Disconnect while offline; admin manually revokes that old device.
- [ ] Admin revocation/employee disable blocks future uploads.
- [ ] Employee re-enable does not automatically reactivate revoked device credentials.

## Analytics and exports

- [ ] Today/7 days/30 days/custom inclusive date range matches IST.
- [ ] Calls around 00:00 IST fall on the correct date, based on **start time**.
- [ ] Total talk time / positive-duration incoming+outgoing calls matches average talk time.
- [ ] Unique numbers match normalized distinct numbers, not total connected calls.
- [ ] Employee filter, call-type filter, number/name search, and pagination work.
- [ ] Excel has four worksheets and agrees with the same selected filters.
- [ ] Days with zero calls appear in daily output.
- [ ] More than 50,000 calls gives a clear instruction to narrow the export.
- [ ] Decide how your company will interpret Android's duration values; some networks may include voicemail/automated-answer time.

Rollout recommendation: 2–3 representative company phones first, then a small group, then the full 26–100 employee team only after the above checks and the deployment/security review pass.
