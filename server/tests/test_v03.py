import io
import sqlite3
from datetime import datetime,timedelta
import pytest
from openpyxl import load_workbook
from server import db
from server.analytics import TZ,now
from server.tests.test_api import client,employee,enroll,upload,call,H,report

COMP='com.android.phone/com.android.services.telephony.TelephonyConnectionService'
def headers(d):return {'Authorization':'Bearer '+d['token']}
def policy(c,d,**kwargs):
    data={'request_id':'new-policy-0000000001','consent_version':'1.1','enabled':True,'accounts':[{'id':'work','component':COMP,'label':'Work only'}],**kwargs}
    return c.post('/api/device/privacy',json=data,headers=headers(d))
def test_legacy_uploads_are_blocked(client):
    d,_=enroll(client,employee(client))
    assert client.post('/api/device/calls',json={'calls':[call()]},headers=headers(d)).status_code==426
    assert report(client)['summary']['total_calls']==0

def test_selected_identity_is_exact_and_atomic(client):
    d,_=enroll(client,employee(client))
    for bad in [call(sim_account='personal'),call(sim_component='other/Provider'),call(sim_component=''),call(sim_account='')]:
        r=upload(client,d,[call('valid'),dict(bad,external_id='bad')])
        assert r.status_code==422,r.text
        assert report(client)['summary']['total_calls']==0
    assert upload(client,d,[call()]).status_code==200

def test_policy_idempotence_stale_revision_pause_and_boundary(client):
    d,_=enroll(client,employee(client))
    first=policy(client,d);assert first.status_code==200
    again=policy(client,d);assert again.json()==first.json()
    assert policy(client,d,enabled=False).status_code==409 # Same ID, different content.
    assert upload(client,d,[call()]).status_code==409 # Old revision cannot upload.
    d['policy_revision']=first.json()['revision']
    assert upload(client,d,[call()]).status_code==422 # Before new sharing-start boundary.
    assert upload(client,d,[call(started_at=now())]).status_code==200
    p=policy(client,d,request_id='pause-policy-00000001',enabled=False)
    assert p.status_code==200
    d['policy_revision']=p.json()['revision']
    assert upload(client,d,[]).status_code==409

def test_consent_no_default_sim_and_min_configuration(client):
    d,_=enroll(client,employee(client))
    assert policy(client,d,accounts=[]).status_code==422
    assert policy(client,d,consent_version='1.0').status_code==422
    assert policy(client,d,accounts=[{'id':'work','component':'','label':'Work'}]).status_code==422
    assert policy(client,d,accounts=[] ,enabled=False).status_code==200

def test_employee_report_is_scoped_and_matches_admin(client):
    e1=employee(client);d1,_=enroll(client,e1)
    e2=employee(client,'Other Person','other@example.com');d2,_=enroll(client,e2)
    upload(client,d1,[call('1'),call('2',number='09876543210',duration=60,type='INCOMING')]);upload(client,d2,[call('1',duration=800)])
    args={'start':'2026-11-10','end':'2026-11-10','employee_id':e2}
    r=client.get('/api/device/performance',params=args,headers=headers(d1));assert r.status_code==200
    body=r.json();admin=report(client,employee_id=e1)
    assert body['summary']==admin['summary']
    assert body['summary']['talk_seconds']==180
    assert len(body['daily'])==1 and body['daily'][0]['employee_id']==e1
    assert 'Other Person' not in r.text and '+919' not in r.text
    assert client.get('/api/admin/employees',headers=headers(d1),cookies={'callsync_session':''}).status_code==401
    assert client.get('/api/device/performance').status_code==401

def test_targets_dates_leave_zero_and_current_day_edits(client):
    e=employee(client);d,_=enroll(client,e)
    today=datetime.now(TZ).date(); tomorrow=today+timedelta(days=1)
    payload={'start':str(today),'end':str(tomorrow),'outgoing':100,'unique_numbers':50,'talk_minutes':60,'day_off':False}
    url=f'/api/admin/employees/{e}/targets'
    assert client.post(url,json=payload,headers=H).json()=={'saved_days':2}
    upload(client,d,[call('today',started_at=now(),duration=120)])
    r=client.get('/api/admin/targets',params={'start':str(today),'end':str(today),'employee_id':e}).json()['rows'][0]
    assert r['progress']['outgoing']=={'target':100,'actual':1,'remaining':99,'percent':1.0}
    assert r['progress']['talk_seconds']['target']==3600
    perf=client.get('/api/device/performance',params={'start':str(today),'end':str(today)},headers=headers(d)).json()
    assert perf['daily'][0]==r
    assert client.post(url,json={**payload,'start':str(today-timedelta(days=1))},headers=H).status_code==422
    assert client.post(url,json={**payload,'outgoing':-1},headers=H).status_code==422
    assert client.post(url,json={**payload,'day_off':True},headers=H).status_code==422
    off={**payload,'start':str(tomorrow),'outgoing':0,'unique_numbers':0,'talk_minutes':0,'day_off':True}
    assert client.post(url,json=off,headers=H).status_code==200
    days=client.get('/api/admin/targets',params={'start':str(today),'end':str(tomorrow),'employee_id':e}).json()['rows']
    assert days[0]['progress']['outgoing']['target']==100 # Other date unchanged.
    assert days[1]['day_off'] and days[1]['progress']['outgoing']['percent'] is None
    zero={**off,'start':str(today),'end':str(today),'day_off':False}
    assert client.post(url,json=zero,headers=H).status_code==200
    r=client.get('/api/admin/targets',params={'start':str(today),'end':str(today),'employee_id':e}).json()['rows'][0]
    assert r['target_assigned'] and not r['day_off'] and r['progress']['outgoing']['target'] is None

def test_targets_export_is_fifth_sheet_and_respects_employee_dates(client):
    e=employee(client);employee(client,'Other','other@example.com');d,_=enroll(client,e)
    day=datetime.now(TZ).date().isoformat()
    client.post(f'/api/admin/employees/{e}/targets',json={'start':day,'end':day,'outgoing':20,'unique_numbers':10,'talk_minutes':5},headers=H)
    upload(client,d,[call(started_at=now())])
    r=client.get('/api/admin/export.xlsx',params={'start':day,'end':day,'employee_id':e})
    wb=load_workbook(io.BytesIO(r.content));ws=wb['Daily targets']
    assert ws.max_row==2 and ws['D2'].value==20 and ws['E2'].value==1
    assert ws['J2'].value==300 and ws['K2'].value==120

def test_admin_sharing_exposes_selected_labels_only(client):
    d,_=enroll(client,employee(client))
    result=client.get('/api/admin/sharing')
    assert result.status_code==200 and result.json()[0]['selected_labels']==['Work SIM']
    assert d['token'] not in result.text and COMP not in result.text

def test_migration_preserves_legacy_and_is_idempotent(tmp_path,monkeypatch):
    path=tmp_path/'legacy.sqlite3'
    with sqlite3.connect(path) as c:
        c.execute('''CREATE TABLE calls(id INTEGER PRIMARY KEY,device_id TEXT,employee_id INTEGER,external_id TEXT,number TEXT,normalized_number TEXT,type TEXT,duration INTEGER,started_at TEXT,sim_account TEXT,received_at TEXT)''')
        c.execute("INSERT INTO calls VALUES(1,'old-device',1,'1','123','123','OUTGOING',10,'2026-11-10T00:00:00Z','old-sim','2026-11-10T00:00:00Z')")
    monkeypatch.setattr(db,'DB_PATH',str(path))
    db.init_db();db.init_db()
    with db.connect() as c:
        row=dict(c.execute('SELECT * FROM calls').fetchone())
        assert row['number']=='123' and row['duration']==10 and row['privacy_version']=='legacy'
        assert c.execute('SELECT COUNT(*) FROM calls').fetchone()[0]==1
