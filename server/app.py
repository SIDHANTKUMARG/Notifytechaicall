import hashlib
import hmac
import io
import os
import secrets
import time
import uuid
from collections import defaultdict, deque
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Literal

from fastapi import Depends, FastAPI, Header, HTTPException, Request, Response
from fastapi.responses import FileResponse, StreamingResponse
from fastapi.staticfiles import StaticFiles
from openpyxl import Workbook
from openpyxl.styles import Font, PatternFill, Alignment
from pydantic import BaseModel, Field, field_validator

from .db import connect, init_db
from .analytics import TZ, TYPES, bounds, build_report, iso, normalize_number, now, query_rows, count_rows

DEMO = os.getenv('CALLSYNC_DEMO', '0') == '1'
SECURE = os.getenv('CALLSYNC_COOKIE_SECURE', '1') == '1'
BASE = Path(__file__).parent
attempts = defaultdict(deque)

def digest(s): return hashlib.sha256(s.encode()).hexdigest()

def password_hash(password, salt=None):
    salt = salt or secrets.token_hex(16)
    return salt + ':' + hashlib.scrypt(password.encode(), salt=salt.encode(), n=16384, r=8, p=1).hex()

def verify_password(password, encoded):
    return hmac.compare_digest(password_hash(password, encoded.split(':')[0]), encoded)

def rate_limit(request, bucket, limit=15):
    key=(request.client.host if request.client else 'unknown',bucket)
    q=attempts[key]; t=time.monotonic()
    while q and t-q[0]>900: q.popleft()
    if len(q)>=limit: raise HTTPException(429,'Too many attempts. Try again in 15 minutes.')
    q.append(t)

def audit(db,action,detail): db.execute('INSERT INTO audit(at,action,detail) VALUES(?,?,?)',(now(),action,detail))

def admin(request: Request):
    token=request.cookies.get('callsync_session','')
    with connect() as db:
        row=db.execute('SELECT a.id,a.email FROM sessions s JOIN admins a ON a.id=s.admin_id WHERE s.token_hash=? AND s.expires_at>?',(digest(token),now())).fetchone()
    if not row: raise HTTPException(401,'Please sign in')
    return dict(row)

def device(authorization: str = Header(default='')):
    token=authorization.removeprefix('Bearer ')
    with connect() as db:
        row=db.execute('SELECT d.* FROM devices d JOIN employees e ON e.id=d.employee_id WHERE d.token_hash=? AND d.active=1 AND e.active=1',(digest(token),)).fetchone()
    if not row: raise HTTPException(401,'Device access revoked or invalid. Contact your administrator.')
    return dict(row)

@asynccontextmanager
async def lifespan(app):
    init_db()
    email='demo@notifytech.ai' if DEMO else os.getenv('CALLSYNC_ADMIN_EMAIL','')
    password='DemoPreview!2026' if DEMO else os.getenv('CALLSYNC_ADMIN_PASSWORD','')
    if not email or len(password)<12:
        raise RuntimeError('Set CALLSYNC_ADMIN_EMAIL and CALLSYNC_ADMIN_PASSWORD (at least 12 characters), or CALLSYNC_DEMO=1 for synthetic preview only.')
    with connect() as db:
        if not db.execute('SELECT id FROM admins LIMIT 1').fetchone():
            db.execute('INSERT INTO admins(email,password_hash) VALUES(?,?)',(email.lower(),password_hash(password)))
    if DEMO:
        from .seed import seed
        seed()
    yield

app=FastAPI(title='NotifyTechAI CallSync API',version='0.5.0',lifespan=lifespan)

@app.middleware('http')
async def security(request: Request, call_next):
    # Custom header + no CORS prevents cross-origin form/JS CSRF against cookie-auth routes.
    if request.method in ('POST','PUT','DELETE','PATCH') and request.url.path.startswith('/api/admin'):
        if request.headers.get('x-requested-with')!='CallSync':
            return Response('Missing CSRF request header',status_code=403)
    length=request.headers.get('content-length','0')
    if length.isdigit() and int(length)>1_000_000:
        return Response('Request too large',status_code=413)
    response=await call_next(request)
    response.headers['X-Content-Type-Options']='nosniff'
    response.headers['Referrer-Policy']='same-origin'
    if not DEMO: response.headers['X-Frame-Options']='DENY'
    response.headers['Content-Security-Policy']="default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'" + ("; frame-ancestors 'none'" if not DEMO else '')
    if request.url.path.startswith('/api/'):
        response.headers['Cache-Control']='no-store'
    return response

class Login(BaseModel):
    email: str = Field(max_length=180)
    password: str = Field(max_length=256)

@app.get('/api/config')
def config(): return dict(demo=DEMO,company='NotifyTechAI',timezone='Asia/Kolkata',demo_email='demo@notifytech.ai' if DEMO else None,demo_password='DemoPreview!2026' if DEMO else None)

@app.get('/api/health')
def health(): return {'status':'ok','version':'0.5.0'}

@app.post('/api/admin/login')
def login(body: Login, request: Request, response: Response):
    rate_limit(request,'login')
    with connect() as db:
        a=db.execute('SELECT * FROM admins WHERE email=?',(body.email.strip().lower(),)).fetchone()
        if not a or not verify_password(body.password,a['password_hash']):
            raise HTTPException(401,'Invalid email or password')
        token=secrets.token_urlsafe(40)
        db.execute('DELETE FROM sessions WHERE expires_at<?',(now(),))
        db.execute('INSERT INTO sessions VALUES(?,?,?)',(digest(token),a['id'],iso(datetime.now(timezone.utc)+timedelta(hours=8))))
        audit(db,'admin.login',a['email'])
    response.set_cookie('callsync_session',token,max_age=28800,httponly=True,secure=SECURE,samesite='strict',path='/')
    return {'email':a['email']}

@app.post('/api/admin/logout')
def logout(request: Request,response: Response, user=Depends(admin)):
    with connect() as db: db.execute('DELETE FROM sessions WHERE token_hash=?',(digest(request.cookies.get('callsync_session','')),))
    response.delete_cookie('callsync_session',path='/',secure=SECURE,samesite='strict')
    return {'ok':True}

@app.get('/api/admin/me')
def me(user=Depends(admin)): return user

class Employee(BaseModel):
    name: str = Field(min_length=2,max_length=80)
    email: str = Field(min_length=5,max_length=180)
    team: str = Field(default='Sales',min_length=1,max_length=60)
    @field_validator('name','email','team')
    @classmethod
    def clean(cls,v):
        v=v.strip()
        if not v: raise ValueError('Required')
        return v
    @field_validator('email')
    @classmethod
    def email_check(cls,v):
        if '@' not in v or '.' not in v.split('@')[-1]: raise ValueError('Enter a valid email')
        return v.lower()

@app.get('/api/admin/employees')
def employees(user=Depends(admin)):
    with connect() as db:
        return [dict(r) for r in db.execute('''SELECT e.*, (SELECT COUNT(*) FROM devices d WHERE d.employee_id=e.id AND d.active=1) AS devices,
            (SELECT MAX(last_sync) FROM devices d WHERE d.employee_id=e.id) AS last_sync FROM employees e ORDER BY e.name''')]

@app.post('/api/admin/employees',status_code=201)
def add_employee(body: Employee,user=Depends(admin)):
    import sqlite3
    with connect() as db:
        try:
            cur=db.execute('INSERT INTO employees(name,email,team,created_at) VALUES(?,?,?,?)',(body.name,body.email,body.team,now()))
        except sqlite3.IntegrityError: raise HTTPException(409,'This email is already registered')
        audit(db,'employee.created',str(cur.lastrowid))
        return {'id':cur.lastrowid,**body.model_dump()}

@app.post('/api/admin/employees/{employee_id}/enrollment')
def enrollment(employee_id: int,user=Depends(admin)):
    if DEMO: raise HTTPException(403,'Device enrollment is disabled in the public demo. Run a private deployment to connect real phones.')
    code=secrets.token_urlsafe(24)
    expiry=iso(datetime.now(timezone.utc)+timedelta(hours=24))
    with connect() as db:
        if not db.execute('SELECT id FROM employees WHERE id=? AND active=1',(employee_id,)).fetchone(): raise HTTPException(404,'Active employee not found')
        db.execute('UPDATE enrollments SET used=1 WHERE employee_id=?',(employee_id,))
        db.execute('INSERT INTO enrollments VALUES(?,?,?,0)',(digest(code),employee_id,expiry))
        audit(db,'enrollment.created',str(employee_id))
    return {'code':code,'expires_at':expiry}

class Active(BaseModel): active: bool

@app.patch('/api/admin/employees/{employee_id}')
def update_employee(employee_id: int,body: Active,user=Depends(admin)):
    with connect() as db:
        if not db.execute('UPDATE employees SET active=? WHERE id=?',(int(body.active),employee_id)).rowcount: raise HTTPException(404,'Employee not found')
        if not body.active:
            db.execute('UPDATE devices SET active=0 WHERE employee_id=?',(employee_id,))
            db.execute('UPDATE enrollments SET used=1 WHERE employee_id=?',(employee_id,))
        audit(db,'employee.active_changed',f'{employee_id}:{body.active}')
    return {'ok':True}

@app.get('/api/admin/devices')
def devices(user=Depends(admin)):
    with connect() as db:
        return [dict(r) for r in db.execute('SELECT d.id,d.employee_id,d.label,d.consent_at,d.consent_version,d.last_sync,d.active,e.name FROM devices d JOIN employees e ON e.id=d.employee_id ORDER BY e.name')]

@app.delete('/api/admin/devices/{device_id}')
def revoke(device_id: str,user=Depends(admin)):
    with connect() as db:
        if not db.execute('UPDATE devices SET active=0 WHERE id=?',(device_id,)).rowcount: raise HTTPException(404,'Device not found')
        audit(db,'device.revoked',device_id)
    return {'ok':True}

class Enroll(BaseModel):
    code: str = Field(min_length=20,max_length=100)
    label: str = Field(min_length=1,max_length=100)
    consent_version: Literal['1.0','1.1']
    consent: Literal[True]

@app.post('/api/device/enroll')
def enroll(body: Enroll,request: Request):
    rate_limit(request,'enrollment',30)
    if DEMO: raise HTTPException(403,'Real devices cannot enroll in the public demo')
    token=secrets.token_urlsafe(48); device_id=str(uuid.uuid4()); at=now()
    with connect() as db:
        # Serialize check-and-consume so the one-time code cannot race.
        db.execute('BEGIN IMMEDIATE')
        row=db.execute('SELECT x.employee_id,e.name FROM enrollments x JOIN employees e ON e.id=x.employee_id WHERE x.token_hash=? AND x.used=0 AND x.expires_at>? AND e.active=1',(digest(body.code),at)).fetchone()
        if not row: raise HTTPException(401,'Enrollment code expired, already used, or invalid')
        db.execute('UPDATE enrollments SET used=1 WHERE token_hash=?',(digest(body.code),))
        db.execute('INSERT INTO devices(id,employee_id,token_hash,label,consent_at,consent_version) VALUES(?,?,?,?,?,?)',(device_id,row['employee_id'],digest(token),body.label,at,body.consent_version))
        audit(db,'device.enrolled',device_id)
    return {'device_id':device_id,'token':token,'employee_name':row['name'],'collect_from':at}

class Call(BaseModel):
    external_id: str = Field(min_length=1,max_length=80)
    number: str = Field(default='',max_length=64)
    type: str = Field(max_length=24)
    duration: int = Field(ge=0,le=604800)
    started_at: datetime
    sim_account: str = Field(default='',max_length=128)
    sim_component: str = Field(default='',max_length=256)
    @field_validator('type')
    @classmethod
    def call_type(cls,v):
        if v not in TYPES: raise ValueError('Invalid call type')
        return v
    @field_validator('started_at')
    @classmethod
    def aware(cls,v):
        if v.tzinfo is None: raise ValueError('Timestamp must include timezone')
        if v>datetime.now(timezone.utc)+timedelta(minutes=5): raise ValueError('Call timestamp is in the future; check phone clock')
        return v

class Batch(BaseModel):
    calls: list[Call] = Field(max_length=500)
    client_version: str = Field(default='',max_length=20)
    policy_revision: int|None = None

@app.post('/api/device/calls')
def ingest(body: Batch,d=Depends(device)):
    if DEMO: raise HTTPException(403,'Public demo does not accept real call data')
    inserted=0
    with connect() as db:
        db.execute('BEGIN IMMEDIATE')
        # Recheck revocation after acquiring the write lock.
        if not db.execute('SELECT d.id FROM devices d JOIN employees e ON e.id=d.employee_id WHERE d.id=? AND d.active=1 AND e.active=1',(d['id'],)).fetchone(): raise HTTPException(401,'Access revoked')
        from .features import validate_batch_policy
        validate_batch_policy(db,d['id'],body)
        for c in body.calls:
            at=iso(c.started_at)
            if at<d['consent_at']: raise HTTPException(422,'Calls before enrollment/consent are not accepted')
            inserted+=db.execute('''INSERT OR IGNORE INTO calls(device_id,employee_id,external_id,number,normalized_number,type,duration,started_at,sim_account,received_at,sim_component,privacy_version)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?)''',(d['id'],d['employee_id'],c.external_id,c.number,normalize_number(c.number),c.type,c.duration,at,c.sim_account,now(),c.sim_component,'1.1')).rowcount
        db.execute('UPDATE devices SET last_sync=? WHERE id=?',(now(),d['id']))
    return {'success':True,'accepted':len(body.calls),'inserted':inserted,'duplicates':len(body.calls)-inserted}

@app.post('/api/device/disconnect')
def disconnect(d=Depends(device)):
    with connect() as db:
        db.execute('UPDATE devices SET active=0 WHERE id=?',(d['id'],))
        audit(db,'device.self_disconnected',d['id'])
    return {'ok':True}

@app.get('/api/admin/analytics')
def analytics(start: str|None=None,end: str|None=None,employee_id: int|None=None,call_type: str|None=None,search: str='',user=Depends(admin)):
    with connect() as db:
        db.execute('BEGIN')
        return build_report(db,start,end,employee_id,call_type,search)

@app.get('/api/admin/calls')
def calls(start: str|None=None,end: str|None=None,employee_id: int|None=None,call_type: str|None=None,search: str='',page: int=1,page_size: int=25,user=Depends(admin)):
    if page<1 or page_size<1 or page_size>100: raise HTTPException(422,'Invalid pagination')
    with connect() as db:
        db.execute('BEGIN')
        _,_,rows=query_rows(db,start,end,employee_id,call_type,search,limit=page_size,offset=(page-1)*page_size)
        total=count_rows(db,start,end,employee_id,call_type,search)
    return {'items':rows,'total':total,'page':page,'page_size':page_size}

def safe_cell(value):
    # Avoid spreadsheet formula injection from phone numbers and employee-supplied text.
    if isinstance(value,str) and value.startswith(('=','+','-','@','\t','\r')): return "'"+value
    return value

@app.get('/api/admin/export.xlsx')
def export(start: str|None=None,end: str|None=None,employee_id: int|None=None,call_type: str|None=None,search: str='',user=Depends(admin)):
    with connect() as db:
        db.execute('BEGIN IMMEDIATE')
        if count_rows(db,start,end,employee_id,call_type,search)>50000:
            raise HTTPException(422,'This export exceeds 50,000 calls. Choose a shorter date range or a single employee.')
        report=build_report(db,start,end,employee_id,call_type,search)
        _,_,rows=query_rows(db,start,end,employee_id,call_type,search)
        from .features import target_report
        target_rows=target_report(db,start,end,employee_id)['rows']
        audit(db,'report.exported',f"{report['start']}:{report['end']}:{len(rows)}")
    wb=Workbook(); wb.remove(wb.active)
    def sheet(title,headers,data):
        ws=wb.create_sheet(title); ws.append(headers)
        for row in data: ws.append([safe_cell(v) for v in row])
        ws.freeze_panes='A2'; ws.auto_filter.ref=ws.dimensions
        for cell in ws[1]: cell.fill=PatternFill('solid',fgColor='163D35'); cell.font=Font(color='FFFFFF',bold=True); cell.alignment=Alignment(vertical='center')
        ws.row_dimensions[1].height=26
        for col in ws.columns:
            ws.column_dimensions[col[0].column_letter].width=min(38,max(16,max(len(str(c.value or '')) for c in col)+2))
        return ws
    sheet('Overview',['Metric','Value'],[['Start date (inclusive)',report['start']],['End date (inclusive)',report['end']],['Timezone','Asia/Kolkata'],['Average definition','Talk seconds / connected calls'],['Connected definition','Incoming/outgoing with duration > 0'],['Unique definition','Distinct normalized numbers; withheld excluded']]+[[k,v] for k,v in report['summary'].items()])
    keys=['total_calls','unique_numbers','incoming','outgoing','missed','connected','talk_seconds','average_talk_seconds']
    sheet('Daily',['Date (IST)']+keys,[[r['date']]+[r[k] for k in keys] for r in report['daily']])
    sheet('Employees',['Employee','Team']+keys,[[r['name'],r['team']]+[r[k] for k in keys] for r in report['employees']])
    sheet('Call records',['Call time (IST)','Employee','Team','Number','Normalized number','Type','Duration seconds','SIM account','Device ID','External call ID'],
          [[datetime.fromisoformat(r['started_at'].replace('Z','+00:00')).astimezone(TZ).strftime('%Y-%m-%d %H:%M:%S'),r['employee_name'],r['team'],r['number'],r['normalized_number'],r['type'],r['duration'],r['sim_account'],r['device_id'],r['external_id']] for r in rows])
    sheet('Daily targets',['Date (IST)','Employee','Day off','Outgoing target','Outgoing actual','Outgoing remaining','Unique target','Unique actual','Unique remaining','Talk target seconds','Talk actual seconds','Talk remaining seconds'],
          [[r['date'],r['name'],r['day_off']]+[r['progress'][k][f] for k in ['outgoing','unique_numbers','talk_seconds'] for f in ['target','actual','remaining']] for r in target_rows])
    wb['Overview'].append(['Targets sheet scope','Date and employee filters only; call-type/search filters do not change target actuals. Pre-update call history is retained.'])
    out=io.BytesIO(); wb.save(out); out.seek(0)
    return StreamingResponse(out,media_type='application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',headers={'Content-Disposition':f'attachment; filename="CallSync_{report["start"]}_{report["end"]}.xlsx"'})

from .features import register
register(app,admin,device,audit,lambda: DEMO)

@app.get('/')
def index(): return FileResponse(BASE/'static'/'index.html')

app.mount('/static',StaticFiles(directory=BASE/'static'),name='static')

from .attendance import register as register_attendance
register_attendance(app, admin, device, audit, lambda: DEMO)
