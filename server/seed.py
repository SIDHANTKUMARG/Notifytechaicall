"""Synthetic demonstration data only. Never runs unless CALLSYNC_DEMO=1."""
import random
from datetime import datetime, timedelta, time
from .db import connect
from .analytics import TZ, iso, now, normalize_number


def seed():
    with connect() as db:
        if db.execute('SELECT id FROM employees LIMIT 1').fetchone(): return
        rng=random.Random(42)
        people=[('Aarav Sharma','Enterprise Sales'),('Priya Verma','Inside Sales'),('Rohan Mehta','Enterprise Sales'),('Ananya Singh','Customer Success'),('Vikram Patel','Inside Sales'),('Neha Gupta','Customer Success'),('Arjun Kapoor','Enterprise Sales'),('Ishita Rao','Inside Sales')]
        today=datetime.now(TZ).date()
        for i,(name,team) in enumerate(people,1):
            db.execute('INSERT INTO employees(id,name,email,team,created_at) VALUES(?,?,?,?,?)',(i,name,name.lower().replace(' ','.')+'@example.com',team,now()))
            did=f'demo-device-{i}'
            db.execute('INSERT INTO devices(id,employee_id,token_hash,label,consent_at,consent_version,last_sync) VALUES(?,?,?,?,?,?,?)',(did,i,f'demo-not-a-token-{i}','Samsung Galaxy A35' if i%2 else 'Pixel 8',iso(datetime.combine(today-timedelta(days=35),time(9),TZ)),'1.0',iso(datetime.now(TZ)-timedelta(minutes=i*2))))
            for day in range(30):
                d=today-timedelta(days=day)
                for j in range(rng.randint(12,35)):
                    at=datetime.combine(d,time(9),TZ)+timedelta(seconds=rng.randint(0,8*3600))
                    if at>datetime.now(TZ): continue
                    typ=rng.choices(['OUTGOING','INCOMING','MISSED','REJECTED'],[65,24,9,2])[0]
                    duration=rng.randint(12,530) if typ in ('OUTGOING','INCOMING') and rng.random()>.16 else 0
                    number=f'+9190000{rng.randint(10000,10080)}'
                    db.execute('INSERT INTO calls(device_id,employee_id,external_id,number,normalized_number,type,duration,started_at,sim_account,received_at) VALUES(?,?,?,?,?,?,?,?,?,?)',(did,i,f'{day}-{j}',number,normalize_number(number),typ,duration,iso(at),'SIM 1',now()))
