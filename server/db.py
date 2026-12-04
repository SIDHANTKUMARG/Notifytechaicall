import os
import sqlite3
from contextlib import contextmanager

DB_PATH = os.getenv('CALLSYNC_DB', os.path.join(os.path.dirname(__file__), 'data', 'callsync.sqlite3'))

@contextmanager
def connect():
    os.makedirs(os.path.dirname(os.path.abspath(DB_PATH)), exist_ok=True)
    db = sqlite3.connect(DB_PATH, timeout=20)
    db.row_factory = sqlite3.Row
    db.execute('PRAGMA foreign_keys=ON')
    db.execute('PRAGMA journal_mode=WAL')
    try:
        yield db
        db.commit()
    except Exception:
        db.rollback()
        raise
    finally:
        db.close()

def init_db():
    with connect() as db:
        db.executescript('''
        CREATE TABLE IF NOT EXISTS admins (
            id INTEGER PRIMARY KEY, email TEXT UNIQUE NOT NULL, password_hash TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS sessions (
            token_hash TEXT PRIMARY KEY, admin_id INTEGER NOT NULL REFERENCES admins(id), expires_at TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS employees (
            id INTEGER PRIMARY KEY, name TEXT NOT NULL, email TEXT NOT NULL UNIQUE,
            team TEXT NOT NULL DEFAULT 'Sales', active INTEGER NOT NULL DEFAULT 1, created_at TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS enrollments (
            token_hash TEXT PRIMARY KEY, employee_id INTEGER NOT NULL REFERENCES employees(id),
            expires_at TEXT NOT NULL, used INTEGER NOT NULL DEFAULT 0
        );
        CREATE TABLE IF NOT EXISTS devices (
            id TEXT PRIMARY KEY, employee_id INTEGER NOT NULL REFERENCES employees(id),
            token_hash TEXT UNIQUE NOT NULL, label TEXT NOT NULL, consent_at TEXT NOT NULL,
            consent_version TEXT NOT NULL, last_sync TEXT, active INTEGER NOT NULL DEFAULT 1
        );
        CREATE TABLE IF NOT EXISTS calls (
            id INTEGER PRIMARY KEY, device_id TEXT NOT NULL REFERENCES devices(id),
            employee_id INTEGER NOT NULL REFERENCES employees(id), external_id TEXT NOT NULL,
            number TEXT NOT NULL, normalized_number TEXT NOT NULL, type TEXT NOT NULL,
            duration INTEGER NOT NULL, started_at TEXT NOT NULL, sim_account TEXT NOT NULL DEFAULT '',
            received_at TEXT NOT NULL, UNIQUE(device_id, external_id)
        );
        CREATE INDEX IF NOT EXISTS idx_calls_date_employee ON calls(started_at, employee_id);
        CREATE INDEX IF NOT EXISTS idx_calls_employee_date ON calls(employee_id, started_at);
        CREATE TABLE IF NOT EXISTS audit (
            id INTEGER PRIMARY KEY, at TEXT NOT NULL, action TEXT NOT NULL, detail TEXT NOT NULL
        );
        ''')
        # Additive, idempotent v0.3 migration: existing employees, devices, and calls are retained.
        columns={r['name'] for r in db.execute('PRAGMA table_info(calls)')}
        for name,definition in [('sim_component',"TEXT NOT NULL DEFAULT ''"),('privacy_version',"TEXT NOT NULL DEFAULT 'legacy'")]:
            if name not in columns: db.execute(f'ALTER TABLE calls ADD COLUMN {name} {definition}')
        db.executescript('''
        CREATE TABLE IF NOT EXISTS device_privacy (
            device_id TEXT PRIMARY KEY REFERENCES devices(id), revision INTEGER NOT NULL,
            request_id TEXT NOT NULL, request_hash TEXT NOT NULL, accounts TEXT NOT NULL,
            enabled INTEGER NOT NULL, enabled_from TEXT NOT NULL, updated_at TEXT NOT NULL,
            consent_version TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS daily_targets (
            employee_id INTEGER NOT NULL REFERENCES employees(id), date TEXT NOT NULL,
            outgoing INTEGER NOT NULL, unique_numbers INTEGER NOT NULL, talk_seconds INTEGER NOT NULL,
            day_off INTEGER NOT NULL DEFAULT 0, updated_at TEXT NOT NULL,
            PRIMARY KEY(employee_id,date)
        );
        ''')
        # Additive attendance migration; no employee/device/call data is replaced.
        from .attendance import init_schema
        init_schema(db)
