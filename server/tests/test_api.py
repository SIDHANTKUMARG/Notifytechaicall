import io
from datetime import datetime, timedelta, timezone
import pytest
from fastapi.testclient import TestClient
from openpyxl import load_workbook
from server import db
from server import app as module
from server.analytics import iso, normalize_number

H={'X-Requested-With':'CallSync'}

@pytest.fixture
def client(tmp_path,monkeypatch):
    monkeypatch.setattr(db,'DB_PATH',str(tmp_path/'test.sqlite3'))
    monkeypatch.setattr(module,'DEMO',False)
    monkeypatch.setattr(module,'SECURE',False)
    monkeypatch.setenv('CALLSYNC_ADMIN_EMAIL','owner@example.com')
    monkeypatch.setenv('CALLSYNC_ADMIN_PASSWORD','StrongTestPassword123!')
    module.attempts.clear()
    with TestClient(module.app) as c:
        r=c.post('/api/admin/login',json={'email':'owner@example.com','password':'StrongTestPassword123!'},headers=H)
        assert r.status_code==200
        yield c

def employee(c,name='Test Agent',email='test@example.com'):
    r=c.post('/api/admin/employees',json={'name':name,'email':email,'team':'Sales'},headers=H)
    assert r.status_code==201,r.text
    return r.json()['id']

def enroll(c,eid):
    r=c.post(f'/api/admin/employees/{eid}/enrollment',headers=H)
    assert r.status_code==200,r.text
    code=r.json()['code']
    r=c.post('/api/device/enroll',json={'code':code,'label':'Pixel test','consent':True,'consent_version':'1.0'})
    assert r.status_code==200,r.text
    # Pin consent to a past date to test known IST date boundaries, without relying on clock timing.
    with db.connect() as conn: conn.execute("UPDATE devices SET consent_at='2026-11-01T00:00:00.000Z' WHERE id=?",(r.json()['device_id'],))
    d=r.json()
    p=c.post('/api/device/privacy',json={'request_id':'test-policy-00000001','consent_version':'1.1','enabled':True,'accounts':[{'id':'work','component':'com.android.phone/com.android.services.telephony.TelephonyConnectionService','label':'Work SIM'}]},headers={'Authorization':'Bearer '+d['token']})
    assert p.status_code==200,p.text
    d['policy_revision']=p.json()['revision']
    with db.connect() as conn: conn.execute("UPDATE device_privacy SET enabled_from='2026-11-01T00:00:00.000Z' WHERE device_id=?",(d['device_id'],))
    return d,code

def upload(c,d,calls):
    return c.post('/api/device/calls',json={'calls':calls,'client_version':'0.3.0','policy_revision':d['policy_revision']},headers={'Authorization':'Bearer '+d['token']})

def call(i='1',**kwargs):
    return {'external_id':i,'number':'+919876543210','duration':120,'type':'OUTGOING','started_at':'2026-11-10T05:00:00Z','sim_account':'work','sim_component':'com.android.phone/com.android.services.telephony.TelephonyConnectionService',**kwargs}

def report(c,**kwargs):
    return c.get('/api/admin/analytics',params={'start':'2026-11-10','end':'2026-11-10',**kwargs}).json()

def test_auth_and_csrf(client):
    assert client.post('/api/admin/employees',json={'name':'xx','email':'a@b.com'}).status_code==403
    client.cookies.clear()
    assert client.get('/api/admin/calls').status_code==401
    assert client.get('/api/admin/export.xlsx').status_code==401
    assert client.post('/api/device/calls',json={'calls':[]}).status_code==401

def test_invalid_login_and_rate_limit(client):
    for i in range(14): assert client.post('/api/admin/login',json={'email':'bad','password':'bad'},headers=H).status_code==401
    assert client.post('/api/admin/login',json={'email':'bad','password':'bad'},headers=H).status_code==429

def test_employee_validation_and_unique_email(client):
    employee(client)
    assert client.post('/api/admin/employees',json={'name':'Another','email':'test@example.com'},headers=H).status_code==409
    assert client.post('/api/admin/employees',json={'name':'Another','email':'bad'},headers=H).status_code==422

def test_one_time_enrollment_consent_and_expiry(client):
    eid=employee(client);d,code=enroll(client,eid)
    assert client.post('/api/device/enroll',json={'code':code,'label':'Test','consent':True,'consent_version':'1.0'}).status_code==401
    code=client.post(f'/api/admin/employees/{eid}/enrollment',headers=H).json()['code']
    assert client.post('/api/device/enroll',json={'code':code,'label':'Test','consent':False,'consent_version':'1.0'}).status_code==422
    with db.connect() as conn: conn.execute("UPDATE enrollments SET expires_at='2000-01-01T00:00:00.000Z'")
    assert client.post('/api/device/enroll',json={'code':code,'label':'Test','consent':True,'consent_version':'1.0'}).status_code==401

def test_deduplication(client):
    d,_=enroll(client,employee(client))
    assert upload(client,d,[call()]).json()=={'success':True,'accepted':1,'inserted':1,'duplicates':0}
    assert upload(client,d,[call()]).json()['duplicates']==1
    assert report(client)['summary']['total_calls']==1

def test_metrics_unique_and_connected_denominator(client):
    d,_=enroll(client,employee(client))
    calls=[call('1'),call('2',number='09876543210',duration=60,type='INCOMING'),call('3',number='9876543210',duration=0),call('4',number='',duration=0,type='MISSED'),call('5',number='+919999999999',duration=0,type='REJECTED')]
    assert upload(client,d,calls).status_code==200
    s=report(client)['summary']
    assert s['total_calls']==5 and s['unique_numbers']==2
    assert s['talk_seconds']==180 and s['connected']==2 and s['average_talk_seconds']==90
    assert s['outgoing']==2 and s['incoming']==1 and s['missed']==1 and s['other']==1
    assert s['connection_rate']==66.7 and s['unanswered_outgoing']==1

def test_ist_inclusive_date_boundaries(client):
    d,_=enroll(client,employee(client))
    upload(client,d,[call('before',started_at='2026-11-09T18:29:59Z'),call('first',started_at='2026-11-09T18:30:00Z'),call('last',started_at='2026-11-10T18:29:59Z'),call('after',started_at='2026-11-10T18:30:00Z')])
    r=report(client)
    assert r['summary']['total_calls']==2
    assert len(r['daily'])==1 and r['daily'][0]['total_calls']==2

def test_date_validation_empty_days(client):
    assert client.get('/api/admin/analytics?start=bad').status_code==422
    assert client.get('/api/admin/analytics?start=2026-11-12&end=2026-11-10').status_code==422
    assert client.get('/api/admin/analytics?start=2020-01-01&end=2026-11-10').status_code==422
    assert report(client)['summary']['average_talk_seconds']==0
    assert len(client.get('/api/admin/analytics?start=2026-11-01&end=2026-11-05').json()['daily'])==5

def test_device_revocation_and_employee_disable(client):
    eid=employee(client);d,_=enroll(client,eid)
    assert upload(client,d,[]).status_code==200
    assert client.patch(f'/api/admin/employees/{eid}',json={'active':False},headers=H).status_code==200
    assert upload(client,d,[]).status_code==401
    client.patch(f'/api/admin/employees/{eid}',json={'active':True},headers=H)
    assert upload(client,d,[]).status_code==401 # enabling does not resurrect revoked tokens
    d,_=enroll(client,eid)
    assert client.delete('/api/admin/devices/'+d['device_id'],headers=H).status_code==200
    assert upload(client,d,[]).status_code==401

def test_self_disconnect(client):
    d,_=enroll(client,employee(client))
    assert client.post('/api/device/disconnect',headers={'Authorization':'Bearer '+d['token']}).status_code==200
    assert upload(client,d,[]).status_code==401

def test_ingestion_validation_is_atomic(client):
    d,_=enroll(client,employee(client))
    assert upload(client,d,[call(duration=-1)]).status_code==422
    assert upload(client,d,[call(type='INVALID')]).status_code==422
    assert upload(client,d,[call(started_at='2026-11-10T05:00:00')]).status_code==422
    assert upload(client,d,[call(started_at=iso(datetime.now(timezone.utc)+timedelta(hours=1)))]).status_code==422
    assert upload(client,d,[call('valid'),call('preconsent',started_at='2020-01-01T00:00:00Z')]).status_code==422
    assert report(client)['summary']['total_calls']==0
    assert upload(client,d,[call(str(i)) for i in range(501)]).status_code==422

def test_filter_pagination_and_search(client):
    e1=employee(client);d1,_=enroll(client,e1)
    e2=employee(client,'Second Agent','second@example.com');d2,_=enroll(client,e2)
    upload(client,d1,[call('1'),call('2',type='INCOMING')]);upload(client,d2,[call('1')])
    assert report(client,employee_id=e1)['summary']['total_calls']==2
    assert report(client,call_type='INCOMING')['summary']['total_calls']==1
    r=client.get('/api/admin/calls',params={'start':'2026-11-10','end':'2026-11-10','page_size':1,'page':2}).json()
    assert r['total']==3 and len(r['items'])==1
    assert report(client,search='Second')['summary']['total_calls']==1
    assert report(client,search="' OR 1=1 --")['summary']['total_calls']==0
    assert client.get('/api/admin/calls?page=0').status_code==422

def test_excel_four_sheets_and_formula_safety(client):
    d,_=enroll(client,employee(client,'=HYPERLINK("bad")'))
    upload(client,d,[call()])
    r=client.get('/api/admin/export.xlsx?start=2026-11-10&end=2026-11-10')
    assert r.status_code==200
    wb=load_workbook(io.BytesIO(r.content))
    assert wb.sheetnames==['Overview','Daily','Employees','Call records','Daily targets']
    assert wb['Employees']['A2'].value.startswith("'=")
    assert wb['Call records']['D2'].value.startswith("'+91")
    assert wb['Call records']['D2'].data_type=='s'
    assert wb['Call records']['G2'].value==120
    assert wb['Call records']['A2'].value=='2026-11-10 10:30:00'

def test_no_tokens_returned_in_device_list(client):
    d,_=enroll(client,employee(client))
    text=client.get('/api/admin/devices').text
    assert d['token'] not in text and 'token_hash' not in text
    with db.connect() as conn:
        assert conn.execute('SELECT token_hash FROM devices').fetchone()[0]!=d['token']

def test_demo_blocks_real_enrollment_and_ingestion(client,monkeypatch):
    eid=employee(client);d,_=enroll(client,eid)
    monkeypatch.setattr(module,'DEMO',True)
    assert client.post(f'/api/admin/employees/{eid}/enrollment',headers=H).status_code==403
    assert upload(client,d,[call()]).status_code==403

def test_logout_invalidates_session(client):
    assert client.post('/api/admin/logout',headers=H).status_code==200
    assert client.get('/api/admin/me').status_code==401

def test_indian_number_normalization():
    assert normalize_number('+91 98765-43210')==normalize_number('09876543210')==normalize_number('9876543210')
    assert normalize_number('')==''
    assert normalize_number('112')=='112'
