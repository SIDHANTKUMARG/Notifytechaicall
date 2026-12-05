#!/usr/bin/env bash
# CallSync server — daily run script. Usage: ./run-server.sh  (Ctrl+C to stop)
set -euo pipefail
cd "$(dirname "$0")"

# ---- one-time setup: put these two lines in ~/.bashrc (edit values) ----
# export CALLSYNC_ADMIN_EMAIL='you@company.com'
# export CALLSYNC_ADMIN_PASSWORD='your-strong-password'   # 12+ characters
# ------------------------------------------------------------------------

# Live database (default matches the pilot DB; override with CALLSYNC_DB=...)
export CALLSYNC_DB="${CALLSYNC_DB:-$PWD/server/data/pilot.sqlite3}"

# Phone over plain-LAN http://<PC-IP>:8000 breaks secure cookies -> uncomment:
# export CALLSYNC_COOKIE_SECURE=0
# Codespace HTTPS URL keeps the default secure=1.

if [ "${CALLSYNC_DEMO:-0}" != "1" ]; then
  if [ -z "${CALLSYNC_ADMIN_EMAIL:-}" ] || [ -z "${CALLSYNC_ADMIN_PASSWORD:-}" ]; then
    echo "ERROR: set CALLSYNC_ADMIN_EMAIL and CALLSYNC_ADMIN_PASSWORD (12+ chars),"
    echo "one time in ~/.bashrc — or run with CALLSYNC_DEMO=1 for synthetic preview."
    exit 1
  fi
fi

python3 -c 'import uvicorn, fastapi' 2>/dev/null || {
  echo "Dependencies missing. Run once:  python3 -m pip install -r server/requirements.txt"
  exit 1
}

echo "CallSync server → http://0.0.0.0:8000  (DB: $CALLSYNC_DB)"
exec python3 -m uvicorn server.app:app --host 0.0.0.0 --port 8000 --workers 1 --no-access-log
