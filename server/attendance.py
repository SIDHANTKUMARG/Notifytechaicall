"""Attendance is explicit server-confirmed punching, independent of call/SIM sharing."""
import hashlib
import io
import json
import uuid
from datetime import date, datetime, time, timedelta, timezone
from typing import Literal
from fastapi import Depends, HTTPException
from fastapi.responses import StreamingResponse
from openpyxl import Workbook
from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator
from .db import connect
from .analytics import TZ, bounds


def clock():
    return datetime.now(timezone.utc)


def stamp(d):
    return d.astimezone(timezone.utc).isoformat(timespec='milliseconds').replace('+00:00', 'Z')


def init_schema(db):
    db.executescript('''
    CREATE TABLE IF NOT EXISTS attendance_policies (
      id INTEGER PRIMARY KEY, employee_id INTEGER NOT NULL DEFAULT 0,
      effective_from TEXT NOT NULL, policy TEXT, created_at TEXT NOT NULL, admin_id INTEGER NOT NULL REFERENCES admins(id)
    );
    CREATE INDEX IF NOT EXISTS idx_att_policy ON attendance_policies(employee_id,effective_from,id);
    CREATE TABLE IF NOT EXISTS attendance_calendar (
      employee_id INTEGER NOT NULL DEFAULT 0, date TEXT NOT NULL, kind TEXT NOT NULL,
      reason TEXT NOT NULL, updated_at TEXT NOT NULL, PRIMARY KEY(employee_id,date)
    );
    CREATE TABLE IF NOT EXISTS attendance_records (
      id INTEGER PRIMARY KEY, employee_id INTEGER NOT NULL REFERENCES employees(id), date TEXT NOT NULL,
      check_in TEXT, check_out TEXT, policy TEXT NOT NULL, day_kind TEXT NOT NULL,
      revision INTEGER NOT NULL DEFAULT 1, source TEXT NOT NULL, updated_at TEXT NOT NULL,
      UNIQUE(employee_id,date)
    );
    CREATE UNIQUE INDEX IF NOT EXISTS idx_att_one_open ON attendance_records(employee_id)
      WHERE check_in IS NOT NULL AND check_out IS NULL;
    CREATE TABLE IF NOT EXISTS attendance_commands (
      employee_id INTEGER NOT NULL REFERENCES employees(id), request_id TEXT NOT NULL,
      fingerprint TEXT NOT NULL, response TEXT NOT NULL, PRIMARY KEY(employee_id,request_id)
    );
    CREATE TABLE IF NOT EXISTS attendance_requests (
      id TEXT PRIMARY KEY, employee_id INTEGER NOT NULL REFERENCES employees(id), date TEXT NOT NULL,
      check_in TEXT NOT NULL, check_out TEXT, reason TEXT NOT NULL, base_revision INTEGER NOT NULL,
      status TEXT NOT NULL DEFAULT 'pending', decision_reason TEXT, decided_at TEXT,
      created_at TEXT NOT NULL, request_id TEXT NOT NULL, UNIQUE(employee_id,request_id)
    );
    CREATE UNIQUE INDEX IF NOT EXISTS idx_att_pending ON attendance_requests(employee_id,date) WHERE status='pending';
    CREATE TABLE IF NOT EXISTS attendance_changes (
      id INTEGER PRIMARY KEY, employee_id INTEGER NOT NULL REFERENCES employees(id), date TEXT NOT NULL,
      actor TEXT NOT NULL, reason TEXT NOT NULL, before_json TEXT NOT NULL, after_json TEXT NOT NULL, at TEXT NOT NULL
    );
    ''')


class AttendanceBody(BaseModel):
    model_config = ConfigDict(str_strip_whitespace=True, extra='forbid')


class Policy(AttendanceBody):
    name: str = Field(min_length=2, max_length=60)
    start_time: str
    end_time: str
    grace_minutes: int = Field(ge=0, le=180)
    weekly_off: list[int] = Field(max_length=7)
    work_mode: Literal['office', 'field', 'remote']

    @field_validator('start_time', 'end_time')
    @classmethod
    def valid_time(cls, value):
        try:
            assert len(value) == 5 and time.fromisoformat(value).strftime('%H:%M') == value
        except (ValueError, AssertionError):
            raise ValueError('Use HH:MM in 24-hour format')
        return value

    @field_validator('weekly_off')
    @classmethod
    def valid_days(cls, value):
        if len(set(value)) != len(value) or any(d < 0 or d > 6 for d in value):
            raise ValueError('Distinct weekdays 0=Monday to 6=Sunday required')
        return sorted(value)

    @model_validator(mode='after')
    def shift_length(self):
        a = time.fromisoformat(self.start_time); b = time.fromisoformat(self.end_time)
        length = ((b.hour * 60 + b.minute) - (a.hour * 60 + a.minute)) % 1440
        if not 60 <= length <= 960:
            raise ValueError('Shift must be 1–16 hours, including overnight shifts')
        return self


class PolicyChange(AttendanceBody):
    employee_id: int | None = Field(default=None, gt=0)
    effective_from: date
    policy: Policy | None = None
    reason: str = Field(min_length=3, max_length=400)


class CalendarChange(AttendanceBody):
    employee_id: int | None = Field(default=None, gt=0)
    start: date
    end: date
    kind: Literal['leave', 'holiday', 'weekly_off', 'working', 'absent', 'inherit']
    reason: str = Field(min_length=3, max_length=400)


class Punch(AttendanceBody):
    request_id: str = Field(min_length=16, max_length=80)
    action: Literal['in', 'out']


class Correction(AttendanceBody):
    request_id: str = Field(min_length=16, max_length=80)
    date: date
    check_in: datetime
    check_out: datetime | None = None
    reason: str = Field(min_length=3, max_length=400)

    @field_validator('check_in', 'check_out')
    @classmethod
    def aware(cls, v):
        if v is not None and v.utcoffset() is None:
            raise ValueError('Timezone-aware timestamps required')
        return v

    @model_validator(mode='after')
    def ordered(self):
        if self.check_out and not 0 < (self.check_out - self.check_in).total_seconds() <= 172800:
            raise ValueError('Checkout must follow check-in by no more than 48 hours')
        return self


class AdminCorrection(Correction):
    employee_id: int = Field(gt=0)


class StatusMark(AttendanceBody):
    expected_revision: int = Field(default=0, ge=0)
    employee_id: int = Field(gt=0)
    date: date
    kind: Literal['absent', 'leave', 'holiday', 'weekly_off']
    reason: str = Field(min_length=3, max_length=400)


class Decision(AttendanceBody):
    approve: bool
    reason: str = Field(min_length=3, max_length=400)


def policy_at(db, employee_id, day):
    def latest(scope):
        return db.execute('SELECT * FROM attendance_policies WHERE employee_id=? AND effective_from<=? ORDER BY effective_from DESC,id DESC LIMIT 1', (scope, str(day))).fetchone()
    own = latest(employee_id)
    row = own if own and own['policy'] else latest(0)
    if not row or not row['policy']:
        return None
    return dict(json.loads(row['policy']), policy_id=row['id'], effective_from=row['effective_from'])


def day_kind(db, employee_id, day, policy):
    row = db.execute('SELECT kind FROM attendance_calendar WHERE employee_id IN (0,?) AND date=? ORDER BY employee_id DESC LIMIT 1', (employee_id, str(day))).fetchone()
    return row['kind'] if row else ('not_configured' if policy is None else 'weekly_off' if day.weekday() in policy['weekly_off'] else 'working')


def shift_times(day, policy):
    start = datetime.combine(day, time.fromisoformat(policy['start_time']), TZ)
    end = datetime.combine(day, time.fromisoformat(policy['end_time']), TZ)
    if end <= start:
        end += timedelta(days=1)
    return start, end


def row_for(db, employee_id, day, at):
    record = db.execute('SELECT * FROM attendance_records WHERE employee_id=? AND date=?', (employee_id, str(day))).fetchone()
    policy = json.loads(record['policy']) if record else policy_at(db, employee_id, day)
    kind = record['day_kind'] if record else day_kind(db, employee_id, day, policy)
    ci = record['check_in'] if record else None; co = record['check_out'] if record else None
    late = 0
    if ci and policy:
        start, end = shift_times(day, policy)
        delta = (datetime.fromisoformat(ci.replace('Z', '+00:00')) - start).total_seconds()
        late = max(0, int(delta // 60))
        status = 'late' if delta > policy['grace_minutes'] * 60 else 'present'
        end_missing = not co and at > end
    else:
        status = kind if kind != 'working' else 'not_checked_in'
        end_missing = False
    duration = int((datetime.fromisoformat(co.replace('Z', '+00:00')) - datetime.fromisoformat(ci.replace('Z', '+00:00'))).total_seconds()) if ci and co else None
    pending = db.execute("SELECT id FROM attendance_requests WHERE employee_id=? AND date=? AND status='pending'", (employee_id, str(day))).fetchone()
    return dict(date=str(day), status=status, day_kind=kind, check_in=ci, check_out=co, late_minutes=late,
                duration_seconds=duration, checkout_missing=end_missing, policy=policy,
                revision=record['revision'] if record else 0, source=record['source'] if record else None,
                pending_correction=pending['id'] if pending else None)


def context(db, employee_id, at):
    today = at.astimezone(TZ).date()
    opened = db.execute('SELECT date FROM attendance_records WHERE employee_id=? AND check_in IS NOT NULL AND check_out IS NULL', (employee_id,)).fetchone()
    shift_day = date.fromisoformat(opened['date']) if opened else today
    if not opened:
        prev = today - timedelta(days=1); p = policy_at(db, employee_id, prev)
        if p:
            start, end = shift_times(prev, p)
            if end.date() == today and start <= at <= end:
                shift_day = prev
    current = row_for(db, employee_id, shift_day, at)
    p = current['policy']; can_in = False
    if p and not current['check_in'] and not current['revision'] and current['day_kind'] == 'working':
        start, end = shift_times(shift_day, p)
        can_in = start - timedelta(hours=2) <= at <= end
    can_out = bool(opened and 0 <= (at - datetime.fromisoformat(current['check_in'].replace('Z', '+00:00'))).total_seconds() <= 172800)
    return dict(today=str(today), shift_date=str(shift_day), current=current, can_check_in=can_in,
                can_check_out=can_out, server_time=stamp(at), timezone='Asia/Kolkata',
                notice='Server-confirmed timestamps only. No GPS/selfie or physical-presence proof. Duration is elapsed check-in/out time, not verified productive hours. Check-in window: 2 hours before shift to shift end; checkout limited to 48 hours.')


def employee_exists(db, eid):
    if not db.execute('SELECT id FROM employees WHERE id=?', (eid,)).fetchone():
        raise HTTPException(404, 'Employee not found')


def live_device(db, d):
    if not db.execute('SELECT d.id FROM devices d JOIN employees e ON e.id=d.employee_id WHERE d.id=? AND d.active=1 AND e.active=1', (d['id'],)).fetchone():
        raise HTTPException(401, 'Device access revoked')


def correction_validate(db, employee_id, body, at):
    today = at.astimezone(TZ).date()
    if not today - timedelta(days=366) <= body.date <= today:
        raise HTTPException(422, 'Corrections cover today or the preceding 366 days only')
    row = row_for(db, employee_id, body.date, at); p = row['policy']
    if not p:
        raise HTTPException(409, 'No attendance policy exists for that date')
    start, end = shift_times(body.date, p)
    if not start - timedelta(hours=2) <= body.check_in <= end:
        raise HTTPException(422, 'Check-in must be within the assigned shift check-in window')
    if body.check_in > at or (body.check_out and body.check_out > at):
        raise HTTPException(422, 'Future attendance timestamps are not allowed')
    if not body.check_out and row['day_kind'] != 'working':
        raise HTTPException(422, 'Non-working-day corrections require a complete check-in/out pair')
    return row


def register(app, admin, device, audit, is_demo):
    def writable():
        if is_demo(): raise HTTPException(403, 'Attendance changes are disabled in the synthetic demo')

    @app.get('/api/admin/attendance/settings')
    def settings(user=Depends(admin)):
        with connect() as db:
            policies = [dict(r) for r in db.execute('SELECT * FROM attendance_policies ORDER BY effective_from DESC,id DESC')]
            for p in policies: p['policy'] = json.loads(p['policy']) if p['policy'] else None
            return dict(policies=policies, timezone='Asia/Kolkata', weekdays='0=Monday, 6=Sunday')

    @app.post('/api/admin/attendance/settings')
    def save_policy(body: PolicyChange, user=Depends(admin)):
        writable(); at = clock()
        if body.effective_from < at.astimezone(TZ).date(): raise HTTPException(422, 'Policy changes cannot be backdated')
        if body.employee_id is None and body.policy is None: raise HTTPException(422, 'Company default requires a policy')
        with connect() as db:
            db.execute('BEGIN IMMEDIATE')
            if body.employee_id: employee_exists(db, body.employee_id)
            payload = json.dumps(body.policy.model_dump()) if body.policy else None
            cur = db.execute('INSERT INTO attendance_policies(employee_id,effective_from,policy,created_at,admin_id) VALUES(?,?,?,?,?)', (body.employee_id or 0, str(body.effective_from), payload, stamp(at), user['id']))
            audit(db, 'attendance.policy', json.dumps(dict(actor=user['id'], id=cur.lastrowid, **body.model_dump(mode='json'))))
            return dict(id=cur.lastrowid)

    @app.post('/api/admin/attendance/calendar')
    def save_calendar(body: CalendarChange, user=Depends(admin)):
        writable(); a, b, _, _ = bounds(str(body.start), str(body.end)); at = clock()
        if a < at.astimezone(TZ).date(): raise HTTPException(422, 'Past calendar is locked; use an audited attendance correction')
        if body.kind in ('leave', 'absent') and not body.employee_id: raise HTTPException(422, 'Leave/absence requires one employee')
        with connect() as db:
            db.execute('BEGIN IMMEDIATE')
            if body.employee_id: employee_exists(db, body.employee_id)
            day = a
            while day <= b:
                if body.kind == 'inherit': db.execute('DELETE FROM attendance_calendar WHERE employee_id=? AND date=?', (body.employee_id or 0, str(day)))
                else: db.execute('INSERT OR REPLACE INTO attendance_calendar VALUES(?,?,?,?,?)', (body.employee_id or 0, str(day), body.kind, body.reason, stamp(at)))
                day += timedelta(days=1)
            audit(db, 'attendance.calendar', json.dumps(dict(actor=user['id'], **body.model_dump(mode='json'))))
            return dict(updated=(b-a).days+1, notice='Existing punched records keep their saved day classification.')

    @app.get('/api/admin/attendance/calendar')
    def calendar(start: str, end: str, user=Depends(admin)):
        a,b,_,_ = bounds(start,end)
        with connect() as db: return dict(rows=[dict(r) for r in db.execute('SELECT * FROM attendance_calendar WHERE date BETWEEN ? AND ? ORDER BY date,employee_id', (str(a),str(b)))])

    @app.get('/api/device/attendance')
    def own_attendance(start: str | None = None, end: str | None = None, d=Depends(device)):
        at = clock(); today = at.astimezone(TZ).date(); a,b,_,_ = bounds(start or str(today-timedelta(days=6)), end or str(today))
        with connect() as db:
            db.execute('BEGIN')
            result = context(db, d['employee_id'], at)
            result['rows'] = [row_for(db,d['employee_id'],a+timedelta(days=i),at) for i in range((b-a).days+1)]
            result['requests'] = [dict(r) for r in db.execute('SELECT * FROM attendance_requests WHERE employee_id=? AND date BETWEEN ? AND ? ORDER BY created_at DESC', (d['employee_id'],str(a),str(b)))]
            return result

    @app.post('/api/device/attendance/punch')
    def punch(body: Punch, d=Depends(device)):
        writable(); at = clock(); fingerprint = hashlib.sha256(body.action.encode()).hexdigest()
        with connect() as db:
            db.execute('BEGIN IMMEDIATE'); live_device(db,d); at=clock()
            previous = db.execute('SELECT * FROM attendance_commands WHERE employee_id=? AND request_id=?', (d['employee_id'], body.request_id)).fetchone()
            if previous:
                if previous['fingerprint'] != fingerprint: raise HTTPException(409, 'Request ID reused for a different action')
                return json.loads(previous['response'])
            ctx = context(db,d['employee_id'],at); row = ctx['current']
            if body.action == 'in':
                if not ctx['can_check_in']: raise HTTPException(409, 'Check-in unavailable: verify shift, working day, time window or existing/open attendance')
                # Unique(employee,date) and one-open-record index protect multi-device races.
                db.execute('INSERT INTO attendance_records(employee_id,date,check_in,policy,day_kind,source,updated_at) VALUES(?,?,?,?,?,?,?)', (d['employee_id'], ctx['shift_date'],stamp(at),json.dumps(row['policy']),row['day_kind'],'device',stamp(at)))
            else:
                if not ctx['can_check_out']: raise HTTPException(409, 'No eligible open check-in; request an admin correction if older than 48 hours')
                db.execute('UPDATE attendance_records SET check_out=?,revision=revision+1,updated_at=? WHERE employee_id=? AND date=?', (stamp(at),stamp(at),d['employee_id'],ctx['shift_date']))
            after = row_for(db,d['employee_id'],date.fromisoformat(ctx['shift_date']),at)
            db.execute('INSERT INTO attendance_changes(employee_id,date,actor,reason,before_json,after_json,at) VALUES(?,?,?,?,?,?,?)', (d['employee_id'],ctx['shift_date'],'device:'+d['id'],'check_'+body.action,json.dumps(row),json.dumps(after),stamp(at)))
            response = dict(success=True, confirmed=True, action=body.action, attendance=after, server_time=stamp(at))
            db.execute('INSERT INTO attendance_commands VALUES(?,?,?,?)', (d['employee_id'],body.request_id,fingerprint,json.dumps(response)))
            return response

    @app.post('/api/device/attendance/corrections')
    def request_correction(body: Correction, d=Depends(device)):
        writable(); at = clock()
        with connect() as db:
            db.execute('BEGIN IMMEDIATE'); live_device(db,d)
            old = db.execute('SELECT * FROM attendance_requests WHERE employee_id=? AND request_id=?', (d['employee_id'],body.request_id)).fetchone()
            ci=stamp(body.check_in); co=stamp(body.check_out) if body.check_out else None
            if old:
                if (old['date'],old['check_in'],old['check_out'],old['reason']) != (str(body.date),ci,co,body.reason): raise HTTPException(409,'Request ID reused with different correction')
                return dict(id=old['id'],status=old['status'])
            row = correction_validate(db,d['employee_id'],body,at)
            if db.execute("SELECT id FROM attendance_requests WHERE employee_id=? AND date=? AND status='pending'",(d['employee_id'],str(body.date))).fetchone(): raise HTTPException(409,'A correction is already pending for this date')
            rid = str(uuid.uuid4())
            db.execute('INSERT INTO attendance_requests(id,employee_id,date,check_in,check_out,reason,base_revision,created_at,request_id) VALUES(?,?,?,?,?,?,?,?,?)', (rid,d['employee_id'],str(body.date),ci,co,body.reason,row['revision'],stamp(at),body.request_id))
            audit(db,'attendance.request',json.dumps(dict(employee_id=d['employee_id'],id=rid)))
            return dict(id=rid,status='pending')

    @app.post('/api/admin/attendance/status')
    def mark_status(body: StatusMark, user=Depends(admin)):
        writable(); at=clock(); today=at.astimezone(TZ).date()
        if not today-timedelta(days=366) <= body.date <= today: raise HTTPException(422,'Status marks cover today or preceding 366 days')
        with connect() as db:
            db.execute('BEGIN IMMEDIATE'); employee_exists(db,body.employee_id)
            before=row_for(db,body.employee_id,body.date,at)
            if before['check_in'] or before['pending_correction'] or before['revision'] != body.expected_revision: raise HTTPException(409,'Punched/pending attendance or changed revision. Refresh or use time correction approval')
            if not before['policy']: raise HTTPException(409,'No policy exists for that date')
            db.execute('''INSERT INTO attendance_records(employee_id,date,policy,day_kind,revision,source,updated_at) VALUES(?,?,?,?,?,?,?)
              ON CONFLICT(employee_id,date) DO UPDATE SET day_kind=excluded.day_kind,revision=excluded.revision,source=excluded.source,updated_at=excluded.updated_at''',(body.employee_id,str(body.date),json.dumps(before['policy']),body.kind,before['revision']+1,'admin_marked',stamp(at)))
            after=row_for(db,body.employee_id,body.date,at)
            db.execute('INSERT INTO attendance_changes(employee_id,date,actor,reason,before_json,after_json,at) VALUES(?,?,?,?,?,?,?)',(body.employee_id,str(body.date),'admin:'+str(user['id']),body.reason,json.dumps(before),json.dumps(after),stamp(at)))
            audit(db,'attendance.status',json.dumps(dict(actor=user['id'],**body.model_dump(mode='json'))))
            return after

    @app.post('/api/admin/attendance/corrections')
    def admin_correction(body: AdminCorrection,user=Depends(admin)):
        writable(); at=clock()
        with connect() as db:
            db.execute('BEGIN IMMEDIATE'); employee_exists(db,body.employee_id)
            old=db.execute('SELECT * FROM attendance_requests WHERE employee_id=? AND request_id=?',(body.employee_id,body.request_id)).fetchone()
            if old:
                if (old['date'],old['check_in'],old['check_out'],old['reason']) != (str(body.date),stamp(body.check_in),stamp(body.check_out) if body.check_out else None,body.reason): raise HTTPException(409,'Request ID reused')
                return dict(id=old['id'],status=old['status'])
            before=correction_validate(db,body.employee_id,body,at)
            if before['pending_correction']: raise HTTPException(409,'Review the pending employee correction first')
            rid=str(uuid.uuid4())
            db.execute('INSERT INTO attendance_requests(id,employee_id,date,check_in,check_out,reason,base_revision,created_at,request_id) VALUES(?,?,?,?,?,?,?,?,?)',(rid,body.employee_id,str(body.date),stamp(body.check_in),stamp(body.check_out) if body.check_out else None,body.reason,before['revision'],stamp(at),body.request_id))
            audit(db,'attendance.admin_request',json.dumps(dict(id=rid,actor=user['id'],reason=body.reason)))
        return dict(id=rid,status='pending',notice='Admin correction created. Review and approve it in Correction approvals.')

    @app.get('/api/admin/attendance/requests')
    def requests(status: Literal['pending','approved','rejected'] = 'pending', user=Depends(admin)):
        with connect() as db: return dict(rows=[dict(r) for r in db.execute('SELECT r.*,e.name FROM attendance_requests r JOIN employees e ON e.id=r.employee_id WHERE r.status=? ORDER BY r.created_at DESC LIMIT 1000',(status,))])

    @app.post('/api/admin/attendance/requests/{request_id}/decision')
    def decide(request_id: str, body: Decision, user=Depends(admin)):
        writable(); at = clock()
        with connect() as db:
            db.execute('BEGIN IMMEDIATE')
            req = db.execute('SELECT * FROM attendance_requests WHERE id=?',(request_id,)).fetchone()
            if not req: raise HTTPException(404,'Correction not found')
            if req['status'] != 'pending': raise HTTPException(409,'Request already decided')
            if body.approve:
                proposed = Correction(request_id='admin-validation-0001',date=req['date'],check_in=req['check_in'],check_out=req['check_out'],reason=req['reason'])
                before = correction_validate(db,req['employee_id'],proposed,at)
                if before['revision'] != req['base_revision']: raise HTTPException(409,'Attendance changed after request. Reject and request a fresh correction')
                if db.execute('SELECT id FROM attendance_records WHERE employee_id=? AND date<>? AND check_in IS NOT NULL AND check_out IS NULL',(req['employee_id'],req['date'])).fetchone() and not req['check_out']: raise HTTPException(409,'Another attendance date is still open')
                # Reject overlapping corrected intervals, including another open shift.
                other = db.execute('SELECT check_in,check_out FROM attendance_records WHERE employee_id=? AND date<>? AND check_in IS NOT NULL',(req['employee_id'],req['date'])).fetchall()
                end = req['check_out'] or '9999'
                if any(req['check_in'] < (r['check_out'] or '9999') and r['check_in'] < end for r in other): raise HTTPException(409,'Correction overlaps another attendance interval')
                db.execute('''INSERT INTO attendance_records(employee_id,date,check_in,check_out,policy,day_kind,revision,source,updated_at) VALUES(?,?,?,?,?,?,?,?,?)
                  ON CONFLICT(employee_id,date) DO UPDATE SET check_in=excluded.check_in,check_out=excluded.check_out,
                  revision=excluded.revision,source=excluded.source,updated_at=excluded.updated_at''', (req['employee_id'],req['date'],req['check_in'],req['check_out'],json.dumps(before['policy']),before['day_kind'],before['revision']+1,'admin_approved',stamp(at)))
                db.execute("UPDATE attendance_requests SET status='approved' WHERE id=?",(request_id,))
                after=row_for(db,req['employee_id'],proposed.date,at)
                db.execute('INSERT INTO attendance_changes(employee_id,date,actor,reason,before_json,after_json,at) VALUES(?,?,?,?,?,?,?)',(req['employee_id'],req['date'],'admin:'+str(user['id']),body.reason,json.dumps(before),json.dumps(after),stamp(at)))
            status = 'approved' if body.approve else 'rejected'
            db.execute('UPDATE attendance_requests SET status=?,decision_reason=?,decided_at=? WHERE id=?',(status,body.reason,stamp(at),request_id))
            audit(db,'attendance.decision',json.dumps(dict(id=request_id,actor=user['id'],status=status,reason=body.reason)))
            return dict(status=status)

    def report_data(db,start,end,employee_id,at):
        a,b,_,_=bounds(start,end)
        employees = db.execute('SELECT id,name,active FROM employees'+(' WHERE id=?' if employee_id else '')+' ORDER BY name',(employee_id,) if employee_id else ()).fetchall()
        if employee_id: employee_exists(db,employee_id)
        if len(employees)*(b-a).days > 50000: raise HTTPException(422,'Choose a shorter date range or a single employee')
        rows=[]
        for e in employees:
            for i in range((b-a).days+1): rows.append(dict(employee_id=e['id'],name=e['name'],active=bool(e['active']),**row_for(db,e['id'],a+timedelta(days=i),at)))
        return dict(start=str(a),end=str(b),timezone='Asia/Kolkata',server_time=stamp(at),rows=rows)

    @app.get('/api/admin/attendance')
    def report(start: str, end: str, employee_id: int | None = None, user=Depends(admin)):
        with connect() as db:
            db.execute('BEGIN'); return report_data(db,start,end,employee_id,clock())

    @app.get('/api/admin/attendance/history')
    def history(employee_id: int, date: date, user=Depends(admin)):
        with connect() as db:
            return dict(rows=[dict(r) for r in db.execute('SELECT * FROM attendance_changes WHERE employee_id=? AND date=? ORDER BY id',(employee_id,str(date)))])

    @app.get('/api/admin/attendance/export.xlsx')
    def export(start: str,end: str,employee_id: int | None = None,user=Depends(admin)):
        with connect() as db:
            db.execute('BEGIN'); data=report_data(db,start,end,employee_id,clock())
        wb=Workbook(); ws=wb.active; ws.title='Attendance'
        ws.append(['Attendance • IST • elapsed time, not verified work hours. No check-in is not automatically absent.'])
        ws.append(['Employee ID','Employee','Date (shift start)','Status','Day type','Check in (IST)','Check out (IST)','Elapsed hours','Late minutes (from start)','Missing checkout','Shift','Work mode','Source','Revision'])
        def safe(s): return "'"+s if isinstance(s,str) and s.startswith(('=','+','-','@')) else s
        def local(s): return datetime.fromisoformat(s.replace('Z','+00:00')).astimezone(TZ).strftime('%Y-%m-%d %H:%M:%S') if s else ''
        for r in data['rows']:
            p=r['policy'] or {}
            ws.append([r['employee_id'],safe(r['name']),r['date'],r['status'],r['day_kind'],local(r['check_in']),local(r['check_out']),round(r['duration_seconds']/3600,2) if r['duration_seconds'] is not None else None,r['late_minutes'],r['checkout_missing'],safe(p.get('name','')),p.get('work_mode',''),r['source'],r['revision']])
        ws.freeze_panes='A3'; ws.auto_filter.ref=f'A2:N{ws.max_row}'
        for col in ws.columns: ws.column_dimensions[col[0].column_letter].width=24
        output=io.BytesIO(); wb.save(output); output.seek(0)
        return StreamingResponse(output,media_type='application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',headers={'Content-Disposition':'attachment; filename="attendance.xlsx"'})
