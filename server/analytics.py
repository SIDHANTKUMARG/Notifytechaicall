from datetime import date, datetime, time, timedelta, timezone
from zoneinfo import ZoneInfo
from fastapi import HTTPException

TZ = ZoneInfo('Asia/Kolkata')
UTC = timezone.utc
TYPES = ('INCOMING', 'OUTGOING', 'MISSED', 'REJECTED', 'BLOCKED', 'VOICEMAIL', 'ANSWERED_EXTERNALLY', 'UNKNOWN')

def iso(dt):
    return dt.astimezone(UTC).isoformat(timespec='milliseconds').replace('+00:00', 'Z')

def now():
    return iso(datetime.now(UTC))

def bounds(start, end):
    try:
        start = date.fromisoformat(start) if start else datetime.now(TZ).date() - timedelta(days=6)
        end = date.fromisoformat(end) if end else datetime.now(TZ).date()
    except ValueError:
        raise HTTPException(422, 'Dates must use YYYY-MM-DD')
    if end < start or (end-start).days > 365:
        raise HTTPException(422, 'Select a date range of up to 366 days, with end on or after start')
    return start, end, iso(datetime.combine(start, time.min, TZ)), iso(datetime.combine(end+timedelta(days=1), time.min, TZ))

def normalize_number(raw):
    # Default region: India. Do not count withheld numbers or rewrite short codes as +91.
    s = ''.join(c for c in raw if c.isdigit())
    if len(s) == 12 and s.startswith('91'): return '+' + s
    if len(s) == 11 and s.startswith('0'): s = s[1:]
    if len(s) == 10: return '+91' + s
    if raw.startswith('00') and len(s) > 4: return '+' + s[2:]
    if raw.startswith('+') and s: return '+' + s
    return s

JOIN=' FROM calls c JOIN employees e ON e.id=c.employee_id '
AGGREGATES='''COUNT(*) AS total_calls,
 COUNT(DISTINCT NULLIF(c.normalized_number,'')) AS unique_numbers,
 COALESCE(SUM(c.type='INCOMING'),0) AS incoming,
 COALESCE(SUM(c.type='OUTGOING'),0) AS outgoing,
 COALESCE(SUM(c.type='MISSED'),0) AS missed,
 COALESCE(SUM(c.type IN ('INCOMING','OUTGOING') AND c.duration>0),0) AS connected,
 COALESCE(SUM(c.type='OUTGOING' AND c.duration=0),0) AS unanswered_outgoing,
 COALESCE(SUM(c.type NOT IN ('INCOMING','OUTGOING','MISSED')),0) AS other,
 COALESCE(SUM(CASE WHEN c.type IN ('INCOMING','OUTGOING') AND c.duration>0 THEN c.duration ELSE 0 END),0) AS talk_seconds'''

def derived(row):
    r=dict(row)
    r['average_talk_seconds']=round(r['talk_seconds']/r['connected'],1) if r['connected'] else 0
    denominator=r['incoming']+r['outgoing']
    r['connection_rate']=round(r['connected']/denominator*100,1) if denominator else 0
    return r

def selection(start=None,end=None,employee_id=None,call_type=None,search=''):
    a,b,lo,hi=bounds(start,end)
    where=' WHERE c.started_at >= ? AND c.started_at < ?'
    args=[lo,hi]
    if employee_id:
        where+=' AND c.employee_id=?';args.append(employee_id)
    if call_type:
        if call_type not in TYPES: raise HTTPException(422,'Invalid call type')
        where+=' AND c.type=?';args.append(call_type)
    if search:
        if len(search)>180: raise HTTPException(422,'Search is too long')
        where+=' AND (instr(lower(e.name),lower(?))>0 OR instr(c.number,?)>0)';args.extend([search,search])
    return a,b,where,args

def count_rows(db,start=None,end=None,employee_id=None,call_type=None,search=''):
    _,_,where,args=selection(start,end,employee_id,call_type,search)
    return db.execute('SELECT COUNT(*)'+JOIN+where,args).fetchone()[0]

def query_rows(db,start=None,end=None,employee_id=None,call_type=None,search='',limit=None,offset=0):
    a,b,where,args=selection(start,end,employee_id,call_type,search)
    sql='SELECT c.*,e.name AS employee_name,e.team'+JOIN+where+' ORDER BY c.started_at DESC,c.id DESC'
    if limit is not None: sql+=' LIMIT ? OFFSET ?';args.extend([limit,offset])
    return a,b,[dict(r) for r in db.execute(sql,args)]

def build_report(db,start=None,end=None,employee_id=None,call_type=None,search=''):
    a,b,where,args=selection(start,end,employee_id,call_type,search)
    # Aggregate in SQLite: dashboard memory stays bounded as call history grows.
    summary=derived(db.execute('SELECT '+AGGREGATES+JOIN+where,args).fetchone())
    days={r['date']:derived(r) for r in db.execute("SELECT date(c.started_at,'+330 minutes') AS date,"+AGGREGATES+JOIN+where+' GROUP BY 1 ORDER BY 1',args)}
    groups={r['employee_id']:derived(r) for r in db.execute('SELECT c.employee_id,'+AGGREGATES+JOIN+where+' GROUP BY c.employee_id',args)}
    zero=derived({k:0 for k in ['total_calls','unique_numbers','incoming','outgoing','missed','connected','unanswered_outgoing','other','talk_seconds']})
    daily=[];d=a
    while d<=b:
        key=d.isoformat();daily.append(days.get(key,dict(date=key,**zero)));d+=timedelta(days=1)
    employees=[]
    for e in db.execute('SELECT id,name,team,active FROM employees ORDER BY name'):
        if employee_id and e['id']!=employee_id: continue
        employees.append(dict(e)|groups.get(e['id'],zero))
    employees.sort(key=lambda e:e['total_calls'],reverse=True)
    return dict(start=a.isoformat(),end=b.isoformat(),timezone='Asia/Kolkata',summary=summary,daily=daily,employees=employees)
