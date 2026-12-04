"""Optional end-to-end browser smoke using real FastAPI routes and a disposable test DB.
Run after `pip install playwright && playwright install chromium`.
No production network, credentials or database are used.
"""
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
from datetime import datetime, timedelta
from urllib.parse import urlsplit
from pytest import MonkeyPatch
from playwright.sync_api import sync_playwright
from openpyxl import load_workbook
from server.tests.test_api import client, employee, enroll
from server.tests.test_attendance import auth, correction
from server import attendance


def run():
    output=Path(os.getenv('CALLSYNC_QA_OUTPUT','qa-results/attendance-browser'))
    output.mkdir(parents=True,exist_ok=True)
    fixed=[datetime.fromisoformat('2026-12-03T10:00:00+05:30')]
    monkey=MonkeyPatch(); monkey.setattr(attendance,'clock',lambda:fixed[0])
    with TemporaryDirectory() as tmp:
        fixture=client.__wrapped__(Path(tmp),monkey); c=next(fixture)
        try:
            eid=employee(c); d,_=enroll(c,eid)
            with sync_playwright() as p:
                browser=p.chromium.launch(headless=True,args=['--no-sandbox'])
                context=browser.new_context(viewport={'width':1440,'height':1000},timezone_id='Asia/Kolkata')
                page=context.new_page(); errors=[]
                page.on('pageerror',lambda e:errors.append(str(e)))
                def route(req):
                    parsed=urlsplit(req.request.url)
                    assert parsed.hostname=='callsync.test','Unexpected external request'
                    path=parsed.path+('?' + parsed.query if parsed.query else '')
                    headers={k:v for k,v in req.request.headers.items() if k.lower() in ('content-type','x-requested-with')}
                    r=c.request(req.request.method,path,content=req.request.post_data_buffer,headers=headers)
                    req.fulfill(status=r.status_code,headers=dict(r.headers),body=r.content)
                context.route('**/*',route)
                page.clock.install(time=fixed[0])
                page.goto('https://callsync.test/#attendance')
                page.get_by_role('heading',name='Attendance with accountability.').wait_for()
                page.get_by_text('Attendance not configured',exact=True).wait_for()
                page.locator('#att-policy-add').click()
                dialog=page.locator('#att-dialog')
                dialog.locator('[name=name]').fill('Support day shift')
                dialog.locator('[name=start_time]').fill('10:00')
                dialog.locator('[name=end_time]').fill('19:00')
                dialog.locator('[name=grace_minutes]').fill('15')
                dialog.locator('[name=weekly_off][value="6"]').check()
                dialog.locator('[name=reason]').fill('Initial synthetic browser-test policy')
                dialog.get_by_role('button',name='Save / confirm').click()
                page.locator('#att-policies').get_by_text('Company default',exact=True).wait_for()
                assert c.get('/api/device/attendance',headers=auth(d)).json()['can_check_in']
                r=c.post('/api/device/attendance/punch',headers=auth(d),json={'request_id':'browser-punch-00000001','action':'in'}); assert r.status_code==200,r.text
                fixed[0]+=timedelta(hours=10); page.clock.set_fixed_time(fixed[0])
                page.locator('#refresh').click()
                page.locator('#att-table').get_by_text('Check-out missing',exact=True).wait_for()
                r=correction(c,d); assert r.status_code==200,r.text
                page.locator('#refresh').click()
                page.locator('[data-att-decide][data-approve="true"]').click()
                dialog=page.locator('#att-dialog');dialog.locator('[name=reason]').fill('Supervisor verified synthetic timestamps')
                dialog.get_by_role('button',name='Save / confirm').click()
                page.get_by_text('No pending requests',exact=True).wait_for()
                assert c.get('/api/device/attendance',headers=auth(d)).json()['current']['source']=='admin_approved'
                page.locator('#att-request-status').select_option('approved')
                page.locator('#att-requests').get_by_text('Forgot to record checkout',exact=True).wait_for()
                page.locator('[data-att-history]').last.click()
                page.locator('#att-history-body').get_by_text('Supervisor verified synthetic timestamps',exact=True).wait_for()
                page.locator('#att-close').click()
                page.locator('#att-calendar-add').click()
                dialog=page.locator('#att-dialog')
                dialog.locator('[name=start]').fill('2026-12-04');dialog.locator('[name=end]').fill('2026-12-04')
                dialog.locator('[name=reason]').fill('Synthetic company holiday')
                dialog.get_by_role('button',name='Save / confirm').click()
                page.locator('#att-calendar-add').wait_for()
                # Export is a separate attendance workbook and retains employee/date filtering.
                with page.expect_download() as download:
                    page.locator('#att-export').click()
                export=output/'Attendance-synthetic-test.xlsx';download.value.save_as(export)
                assert load_workbook(export).sheetnames==['Attendance']
                assert any('Test Agent' in str(cell.value) for row in load_workbook(export).active for cell in row)
                page.screenshot(path=str(output/'Attendance-admin-desktop.png'),full_page=True)
                page.set_viewport_size({'width':390,'height':844})
                page.screenshot(path=str(output/'Attendance-admin-mobile.png'),full_page=True)
                assert not errors,errors
                browser.close()
                (output/'browser-result.json').write_text(json.dumps({'passed':True,'javascript_errors':errors,'scope':'real ASGI API + Chromium; disposable synthetic DB; no Android runtime'},indent=2)+'\n')
                print('PASS: admin policy, employee server punch, missing checkout, correction approval/history, calendar, Excel, desktop/mobile; no JavaScript errors')
        finally:
            try: next(fixture)
            except StopIteration: pass
            monkey.undo()

if __name__=='__main__': run()
