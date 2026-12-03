"""v0.3: fail-closed selected-SIM ingestion, employee-scoped reports, date-snapshot targets."""
import hashlib
import json
from datetime import date, datetime, timedelta
from typing import Literal
from fastapi import Depends, HTTPException
from pydantic import BaseModel, Field, model_validator
from .db import connect
from .analytics import TZ, bounds, now, build_report, derived, AGGREGATES, JOIN, selection

class Account(BaseModel):
    id: str = Field(min_length=1,max_length=128)
    component: str = Field(min_length=1,max_length=256)
    label: str = Field(min_length=1,max_length=80)

class Privacy(BaseModel):
    request_id: str = Field(min_length=16,max_length=80)
    consent_version: Literal['1.1']
    enabled: bool
    accounts: list[Account] = Field(max_length=4)
    @model_validator(mode='after')
    def validate_accounts(self):
        if self.enabled and not self.accounts: raise ValueError('Select at least one work SIM')
        pairs=[(a.id,a.component) for a in self.accounts]
        if len(set(pairs))!=len(pairs): raise ValueError('Duplicate SIM accounts')
        return self

class Targets(BaseModel):
    start: date
    end: date
    outgoing: int = Field(ge=0,le=10000)
    unique_numbers: int = Field(ge=0,le=10000)
    talk_minutes: int = Field(ge=0,le=1440)
    day_off: bool = False

def validate_batch_policy(db,device_id,body):
    if body.client_version!='0.3.0' or body.policy_revision is None:
        raise HTTPException(426,'Update to app 0.3.0 and select work SIMs. Legacy unrestricted uploads are blocked.')
    p=db.execute('SELECT * FROM device_privacy WHERE device_id=?',(device_id,)).fetchone()
    if not p or not p['enabled'] or p['revision']!=body.policy_revision:
        raise HTTPException(409,'SIM sharing configuration changed or is paused. Refresh configuration on the phone.')
    allowed={(a['id'],a['component']) for a in json.loads(p['accounts'])}
    for c in body.calls:
        if not c.sim_account or not c.sim_component or (c.sim_account,c.sim_component) not in allowed:
            raise HTTPException(422,'Batch rejected: a call is not associated with a selected work SIM')
        from .analytics import iso
        if iso(c.started_at)<p['enabled_from']:
            raise HTTPException(422,'Batch rejected: call started before the current sharing configuration')
    return p

def target_report(db,start=None,end=None,employee_id=None):
    a,b,where,args=selection(start,end,employee_id)
    grouped={ (r['employee_id'],r['date']):derived(r) for r in db.execute(
        "SELECT c.employee_id,date(c.started_at,'+330 minutes') AS date,"+AGGREGATES+JOIN+where+' GROUP BY 1,2',args)}
    employees=[dict(r) for r in db.execute('SELECT id,name,team FROM employees'+(' WHERE id=?' if employee_id else '')+' ORDER BY name', [employee_id] if employee_id else [])]
    params=[a.isoformat(),b.isoformat()]
    sql='SELECT * FROM daily_targets WHERE date>=? AND date<=?'
    if employee_id: sql+=' AND employee_id=?';params.append(employee_id)
    targets={(r['employee_id'],r['date']):dict(r) for r in db.execute(sql,params)}
    zero=derived({k:0 for k in ['total_calls','unique_numbers','incoming','outgoing','missed','connected','unanswered_outgoing','other','talk_seconds']})
    rows=[]
    for e in employees:
        d=a
        while d<=b:
            key=(e['id'],d.isoformat());actual=grouped.get(key,zero);target=targets.get(key)
            progress={}
            for k in ['outgoing','unique_numbers','talk_seconds']:
                goal=target[k] if target and not target['day_off'] and target[k]>0 else None
                progress[k]={'target':goal,'actual':actual[k], 'remaining':max(0,goal-actual[k]) if goal else None,'percent':round(actual[k]/goal*100,1) if goal else None}
            rows.append(dict(employee_id=e['id'],name=e['name'],team=e['team'],date=d.isoformat(),
                             day_off=bool(target and target['day_off']),target_assigned=target is not None,
                             actual=actual,progress=progress))
            d+=timedelta(days=1)
    return dict(start=a.isoformat(),end=b.isoformat(),timezone='Asia/Kolkata',rows=rows,
                definition='Daily unique numbers use all shared call types. Zero means no goal for that metric; day off is not a missed target. Historical pre-0.3 calls are retained and may include all SIMs.')

def register(app,admin,device,audit,is_demo):
    @app.post('/api/device/privacy')
    def privacy(body: Privacy,d=Depends(device)):
        if is_demo(): raise HTTPException(403,'Real device settings are disabled in the synthetic demo')
        at=now();payload=json.dumps(body.model_dump(),sort_keys=True);fingerprint=hashlib.sha256(payload.encode()).hexdigest()
        with connect() as db:
            db.execute('BEGIN IMMEDIATE')
            if not db.execute('SELECT d.id FROM devices d JOIN employees e ON e.id=d.employee_id WHERE d.id=? AND d.active=1 AND e.active=1',(d['id'],)).fetchone(): raise HTTPException(401,'Access revoked')
            old=db.execute('SELECT * FROM device_privacy WHERE device_id=?',(d['id'],)).fetchone()
            if old and old['request_id']==body.request_id:
                if old['request_hash']!=fingerprint: raise HTTPException(409,'Reused configuration ID with different settings')
                return {'revision':old['revision'],'enabled_from':old['enabled_from'],'enabled':bool(old['enabled'])}
            revision=old['revision']+1 if old else 1
            db.execute('''INSERT INTO device_privacy VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(device_id) DO UPDATE SET
                revision=excluded.revision,request_id=excluded.request_id,request_hash=excluded.request_hash,
                accounts=excluded.accounts,enabled=excluded.enabled,enabled_from=excluded.enabled_from,
                updated_at=excluded.updated_at,consent_version=excluded.consent_version''',
                (d['id'],revision,body.request_id,fingerprint,json.dumps([a.model_dump() for a in body.accounts]),int(body.enabled),at,at,body.consent_version))
            audit(db,'device.privacy_changed',f"{d['id']}:revision={revision}:enabled={body.enabled}:selected={len(body.accounts)}")
        return {'revision':revision,'enabled_from':at,'enabled':body.enabled}

    @app.get('/api/device/performance')
    def performance(start: str|None=None,end: str|None=None,d=Depends(device)):
        # Employee ID is always derived from bearer token, never from a caller-supplied employee ID.
        today=datetime.now(TZ).date().isoformat()
        with connect() as db:
            db.execute('BEGIN')
            r=build_report(db,start or today,end or today,d['employee_id'])
            t=target_report(db,r['start'],r['end'],d['employee_id'])
            name=db.execute('SELECT name FROM employees WHERE id=?',(d['employee_id'],)).fetchone()['name']
        return {'employee_name':name,'server_time':now(),'summary':r['summary'],'daily':t['rows'],
                'start':r['start'],'end':r['end'],'timezone':'Asia/Kolkata',
                'last_sync':d['last_sync'],'history_notice':t['definition']}

    @app.post('/api/admin/employees/{employee_id}/targets')
    def save_targets(employee_id: int,body: Targets,user=Depends(admin)):
        a,b,_,_=bounds(body.start.isoformat(),body.end.isoformat())
        if a<datetime.now(TZ).date(): raise HTTPException(422,'Past target dates are locked. Choose today or a future date.')
        if body.day_off and any([body.outgoing,body.unique_numbers,body.talk_minutes]):
            raise HTTPException(422,'Day-off targets must all be zero')
        with connect() as db:
            db.execute('BEGIN IMMEDIATE')
            if not db.execute('SELECT id FROM employees WHERE id=? AND active=1',(employee_id,)).fetchone(): raise HTTPException(404,'Active employee not found')
            d=a;n=0
            while d<=b:
                db.execute('''INSERT INTO daily_targets VALUES(?,?,?,?,?,?,?) ON CONFLICT(employee_id,date) DO UPDATE SET
                    outgoing=excluded.outgoing,unique_numbers=excluded.unique_numbers,talk_seconds=excluded.talk_seconds,
                    day_off=excluded.day_off,updated_at=excluded.updated_at''',
                    (employee_id,d.isoformat(),body.outgoing,body.unique_numbers,body.talk_minutes*60,int(body.day_off),now()))
                d+=timedelta(days=1);n+=1
            audit(db,'targets.saved',f'{employee_id}:{body.model_dump_json()}')
        return {'saved_days':n}

    @app.get('/api/admin/targets')
    def targets(start: str|None=None,end: str|None=None,employee_id: int|None=None,user=Depends(admin)):
        with connect() as db:
            db.execute('BEGIN')
            return target_report(db,start,end,employee_id)

    @app.get('/api/admin/sharing')
    def sharing(user=Depends(admin)):
        with connect() as db:
            rows=db.execute('''SELECT d.id,e.name,d.active,p.enabled,p.revision,p.accounts,p.updated_at
                FROM devices d JOIN employees e ON e.id=d.employee_id LEFT JOIN device_privacy p ON p.device_id=d.id ORDER BY e.name''')
            return [dict(device_id=r['id'],name=r['name'],active=bool(r['active']),enabled=bool(r['enabled']),
                         revision=r['revision'],updated_at=r['updated_at'],
                         selected_labels=[a['label'] for a in json.loads(r['accounts'] or '[]')],
                         status='Selected SIMs only' if r['enabled'] and r['active'] else 'Paused / setup required') for r in rows]
