import io
from datetime import datetime, timedelta
import pytest
from openpyxl import load_workbook
from server import attendance as a, db
from server.tests.test_api import client, employee, enroll, H

POLICY = dict(name='Day shift', start_time='10:00', end_time='19:00', grace_minutes=15, weekly_off=[6], work_mode='office')

@pytest.fixture
def fixed(monkeypatch):
    value = [datetime.fromisoformat('2026-12-03T10:00:00+05:30')]
    monkeypatch.setattr(a, 'clock', lambda: value[0])
    return value

def auth(d): return {'Authorization': 'Bearer '+d['token']}
def setup(c, **p):
    eid=employee(c); d,_=enroll(c,eid)
    r=c.post('/api/admin/attendance/settings',json=dict(effective_from='2026-12-03',policy=POLICY|p,reason='Initial company policy'),headers=H)
    assert r.status_code==200,r.text
    return eid,d

def punch(c,d,action='in',rid='synthetic-punch-00000001'):
    return c.post('/api/device/attendance/punch',json=dict(request_id=rid,action=action),headers=auth(d))

def own(c,d,**params):
    return c.get('/api/device/attendance',headers=auth(d),params=params)

def correction(c,d,**kw):
    return c.post('/api/device/attendance/corrections',headers=auth(d),json=dict(request_id='synthetic-correction-0001',date='2026-12-03',check_in='2026-12-03T10:00:00+05:30',check_out='2026-12-03T18:00:00+05:30',reason='Forgot to record checkout')|kw)

def test_unconfigured_no_collection_and_auth(client,fixed):
    eid=employee(client); d,_=enroll(client,eid)
    assert own(client,d).json()['current']['status']=='not_configured'
    assert punch(client,d).status_code==409
    assert client.get('/api/device/attendance').status_code==401
    assert client.get('/api/admin/attendance/settings',headers=auth(d),cookies={'callsync_session':''}).status_code==401
    assert client.post('/api/admin/attendance/settings',json={}).status_code==403

def test_server_time_idempotency_duplicate_and_scope(client,fixed):
    eid,d=setup(client)
    r=punch(client,d); assert r.status_code==200,r.text
    assert r.json()['confirmed'] and r.json()['attendance']['check_in']=='2026-12-03T04:30:00.000Z'
    fixed[0]+=timedelta(minutes=20)
    assert punch(client,d).json()==r.json()
    assert punch(client,d,rid='another-command-0000001').status_code==409
    assert punch(client,d,'out').status_code==409
    r=punch(client,d,'out','checkout-command-00001'); assert r.status_code==200
    assert r.json()['attendance']['duration_seconds']==1200
    assert punch(client,d,'in','second-checkin-000001').status_code==409
    e2=employee(client,'Other','other@example.com'); d2,_=enroll(client,e2)
    other=own(client,d2,employee_id=eid).json()
    assert other['current']['check_in'] is None
    with db.connect() as conn: assert conn.execute('SELECT count(*) FROM attendance_records').fetchone()[0]==1

def test_grace_boundary_and_no_auto_absence(client,fixed):
    eid,d=setup(client)
    fixed[0]=fixed[0].replace(minute=15)
    assert punch(client,d).json()['attendance']['status']=='present'
    fixed[0]=fixed[0].replace(hour=20)
    r=own(client,d).json()['current']; assert r['checkout_missing'] and r['status']=='present'
    e2=employee(client,'Second','second@example.com'); d2,_=enroll(client,e2)
    assert own(client,d2).json()['current']['status']=='not_checked_in'
    assert punch(client,d2).status_code==409

def test_late_after_grace_and_paused_calls_independent(client,fixed):
    eid,d=setup(client)
    fixed[0]+=timedelta(minutes=15,seconds=1)
    assert punch(client,d).json()['attendance']['status']=='late'
    # Device call-sharing policy is not consulted by attendance.
    with db.connect() as conn: conn.execute('UPDATE device_privacy SET enabled=0 WHERE device_id=?',(d['device_id'],))
    fixed[0]+=timedelta(hours=1)
    assert punch(client,d,'out','checkout-independent-001').status_code==200

def test_effective_policy_assignment_snapshot_and_inherit(client,fixed):
    eid,d=setup(client)
    assert punch(client,d).status_code==200
    new=POLICY|dict(name='New shift',start_time='11:00',work_mode='remote')
    r=client.post('/api/admin/attendance/settings',headers=H,json=dict(employee_id=eid,effective_from='2026-12-03',policy=new,reason='Assigned remote shift'))
    assert r.status_code==200
    assert own(client,d).json()['current']['policy']['start_time']=='10:00'
    fixed[0]+=timedelta(hours=9)
    assert punch(client,d,'out','close-first-day-00001').status_code==200
    fixed[0]+=timedelta(days=1)
    assert own(client,d).json()['current']['policy']['work_mode']=='remote'
    r=client.post('/api/admin/attendance/settings',headers=H,json=dict(employee_id=eid,effective_from='2026-12-04',policy=None,reason='Back to company default'))
    assert r.status_code==200
    assert own(client,d).json()['current']['policy']['work_mode']=='office'
    assert client.post('/api/admin/attendance/settings',headers=H,json=dict(effective_from='2026-12-01',policy=POLICY,reason='Backdate forbidden')).status_code==422

def test_calendar_precedence_and_existing_snapshot(client,fixed):
    eid,d=setup(client)
    def cal(eid,kind):
        return client.post('/api/admin/attendance/calendar',headers=H,json=dict(employee_id=eid,start='2026-12-03',end='2026-12-03',kind=kind,reason='Calendar decision'))
    assert cal(None,'holiday').status_code==200
    assert own(client,d).json()['current']['status']=='holiday'
    assert punch(client,d).status_code==409
    assert cal(eid,'working').status_code==200
    assert punch(client,d).status_code==200
    assert cal(eid,'leave').status_code==200
    assert own(client,d).json()['current']['day_kind']=='working'

def test_weekly_off_and_overnight_shift_date(client,fixed):
    eid,d=setup(client,start_time='22:00',end_time='06:00')
    fixed[0]=fixed[0].replace(hour=23)
    assert punch(client,d).json()['attendance']['date']=='2026-12-03'
    fixed[0]+=timedelta(hours=7)
    r=punch(client,d,'out','overnight-checkout-001'); assert r.status_code==200
    assert r.json()['attendance']['date']=='2026-12-03'
    assert r.json()['attendance']['duration_seconds']==7*3600
    fixed[0]=datetime.fromisoformat('2026-12-06T22:00:00+05:30')
    assert own(client,d).json()['current']['status']=='weekly_off'
    assert punch(client,d,rid='sunday-checkin-000001').status_code==409

def test_after_midnight_checkin_uses_previous_shift(client,fixed):
    eid,d=setup(client,start_time='22:00',end_time='06:00')
    fixed[0]=datetime.fromisoformat('2026-12-04T01:00:00+05:30')
    r=punch(client,d); assert r.status_code==200,r.text
    assert r.json()['attendance']['date']=='2026-12-03'

def test_request_approval_audit_and_replay(client,fixed):
    eid,d=setup(client); fixed[0]=fixed[0].replace(hour=20)
    r=correction(client,d); assert r.status_code==200,r.text
    assert correction(client,d).json()==r.json()
    assert own(client,d).json()['current']['check_in'] is None
    rid=r.json()['id']
    decision=client.post(f'/api/admin/attendance/requests/{rid}/decision',headers=H,json=dict(approve=True,reason='Times verified with supervisor'))
    assert decision.status_code==200,decision.text
    row=own(client,d).json()['current']; assert row['source']=='admin_approved' and row['duration_seconds']==8*3600
    assert client.post(f'/api/admin/attendance/requests/{rid}/decision',headers=H,json=dict(approve=True,reason='Replay')).status_code==409
    history=client.get('/api/admin/attendance/history',params=dict(employee_id=eid,date='2026-12-03')).json()['rows']
    assert len(history)==1 and 'supervisor' in history[0]['reason']

def test_stale_correction_rejected_and_reject_does_not_edit(client,fixed):
    eid,d=setup(client); assert punch(client,d).status_code==200
    fixed[0]=fixed[0].replace(hour=20)
    r=correction(client,d); assert r.status_code==200
    assert punch(client,d,'out','late-out-command-0001').status_code==200
    path=f"/api/admin/attendance/requests/{r.json()['id']}/decision"
    assert client.post(path,headers=H,json=dict(approve=True,reason='Stale approval')).status_code==409
    assert client.post(path,headers=H,json=dict(approve=False,reason='Fresh checkout already recorded')).status_code==200
    assert own(client,d).json()['current']['source']=='device'

@pytest.mark.parametrize('update',[
    dict(check_in='2026-12-03T10:00:00'),
    dict(check_out='2026-12-03T09:00:00+05:30'),
    dict(check_out='2026-12-04T18:00:00+05:30'),
    dict(date='2026-12-04'),
])
def test_bad_or_future_corrections(client,fixed,update):
    eid,d=setup(client); fixed[0]=fixed[0].replace(hour=20)
    assert correction(client,d,**update).status_code==422

@pytest.mark.parametrize('update',[dict(start_time='9:00'),dict(end_time='10:00'),dict(weekly_off=[7]),dict(weekly_off=[6,6]),dict(grace_minutes=-1)])
def test_bad_policy(client,fixed,update):
    r=client.post('/api/admin/attendance/settings',headers=H,json=dict(effective_from='2026-12-03',policy=POLICY|update,reason='Invalid policy check'))
    assert r.status_code==422

def test_export_and_migration_idempotent(client,fixed):
    eid,d=setup(client); assert punch(client,d).status_code==200
    db.init_db(); db.init_db()
    params=dict(start='2026-12-03',end='2026-12-03',employee_id=eid)
    r=client.get('/api/admin/attendance/export.xlsx',params=params); assert r.status_code==200
    wb=load_workbook(io.BytesIO(r.content)); ws=wb['Attendance']
    assert ws.cell(3,2).value=='Test Agent'
    assert ws.cell(3,6).value=='2026-12-03 10:00:00'
    assert ws.cell(3,8).value is None
    assert own(client,d).json()['current']['check_in']
    assert client.get('/api/admin/attendance',params=dict(start='2026-12-04',end='2026-12-03')).status_code==422

def test_revoked_device_and_demo_cannot_write(client,fixed,monkeypatch):
    eid,d=setup(client)
    from server import app as module
    monkeypatch.setattr(module,'DEMO',True)
    assert punch(client,d).status_code==403
    monkeypatch.setattr(module,'DEMO',False)
    with db.connect() as conn: conn.execute('UPDATE devices SET active=0 WHERE id=?',(d['device_id'],))
    assert punch(client,d).status_code==401

def test_admin_marks_absence_explicitly_and_can_correct_status_with_revision(client,fixed):
    eid,d=setup(client)
    body=dict(employee_id=eid,date='2026-12-03',kind='absent',reason='Supervisor confirmed absence')
    r=client.post('/api/admin/attendance/status',headers=H,json=body); assert r.status_code==200,r.text
    assert own(client,d).json()['current']['status']=='absent'
    assert punch(client,d).status_code==409
    assert client.post('/api/admin/attendance/status',headers=H,json=body|dict(kind='leave')).status_code==409
    assert client.post('/api/admin/attendance/status',headers=H,json=body|dict(kind='leave',expected_revision=1)).status_code==200
    assert own(client,d).json()['current']['status']=='leave'
    fixed[0]=fixed[0].replace(hour=20)
    r=client.post('/api/admin/attendance/corrections',headers=H,json=dict(employee_id=eid,request_id='admin-correction-000001',date='2026-12-03',check_in='2026-12-03T10:00:00+05:30',check_out='2026-12-03T19:00:00+05:30',reason='Verified employee was working'))
    assert r.status_code==200,r.text
    assert r.json()['status']=='pending'
    assert client.post('/api/admin/attendance/requests/'+r.json()['id']+'/decision',headers=H,json=dict(approve=True,reason='Verified employee was working')).status_code==200
    assert own(client,d).json()['current']['status']=='present'
    assert own(client,d).json()['current']['revision']==3
    assert len(client.get('/api/admin/attendance/history',params=dict(employee_id=eid,date='2026-12-03')).json()['rows'])==3

def test_old_open_shift_requires_correction_and_blocks_new_punch(client,fixed):
    eid,d=setup(client); assert punch(client,d).status_code==200
    fixed[0]+=timedelta(days=3)
    ctx=own(client,d).json()
    assert ctx['shift_date']=='2026-12-03'
    assert not ctx['can_check_in'] and not ctx['can_check_out']
    assert punch(client,d,'out','very-late-checkout-0001').status_code==409

def test_multi_device_concurrent_punch_has_single_record(client,fixed):
    from concurrent.futures import ThreadPoolExecutor
    eid,d=setup(client); d2,_=enroll(client,eid)
    with ThreadPoolExecutor(max_workers=2) as pool:
        results=list(pool.map(lambda args:punch(client,args[0],rid=args[1]),[(d,'concurrent-first-000001'),(d2,'concurrent-second-00001')]))
    assert sorted(r.status_code for r in results)==[200,409]
    with db.connect() as conn: assert conn.execute('SELECT count(*) FROM attendance_records').fetchone()[0]==1

def test_calendar_cannot_backdate_and_weekly_off_is_employee_override(client,fixed):
    eid,d=setup(client)
    payload=dict(employee_id=eid,start='2026-12-02',end='2026-12-02',kind='leave',reason='Late calendar change')
    assert client.post('/api/admin/attendance/calendar',headers=H,json=payload).status_code==422
    assert client.post('/api/admin/attendance/calendar',headers=H,json=payload|dict(start='2026-12-03',end='2026-12-03',kind='weekly_off')).status_code==200
    assert own(client,d).json()['current']['status']=='weekly_off'
    assert client.post('/api/admin/attendance/calendar',headers=H,json=payload|dict(start='2026-12-03',end='2026-12-03',kind='inherit')).status_code==200
    assert own(client,d).json()['current']['status']=='not_checked_in'

def test_attendance_migration_preserves_existing_call_sync_data(client,fixed):
    from server.tests.test_api import upload,call,report
    eid,d=setup(client)
    assert upload(client,d,[call('retained-call')]).status_code==200
    with db.connect() as conn:
        before={table:conn.execute('SELECT count(*) FROM '+table).fetchone()[0] for table in ['employees','devices','calls','device_privacy']}
    db.init_db();db.init_db()
    with db.connect() as conn:
        after={table:conn.execute('SELECT count(*) FROM '+table).fetchone()[0] for table in before}
    assert before==after
    assert report(client)['summary']['total_calls']==1
    assert punch(client,d).status_code==200

def test_whitespace_reasons_and_spoofed_punch_time_are_rejected(client,fixed):
    eid,d=setup(client)
    assert client.post('/api/device/attendance/punch',headers=auth(d),json=dict(request_id='forged-timestamp-00001',action='in',check_in='2026-12-03T08:00:00Z')).status_code==422
    assert client.post('/api/admin/attendance/settings',headers=H,json=dict(effective_from='2026-12-03',policy=POLICY,reason='   ')).status_code==422

def test_lost_response_retry_after_checkout_returns_original_receipt(client,fixed):
    eid,d=setup(client); first=punch(client,d)
    fixed[0]+=timedelta(hours=8)
    assert punch(client,d,'out','normal-checkout-00001').status_code==200
    assert punch(client,d).json()==first.json()
    assert own(client,d).json()['current']['check_out'] is not None
