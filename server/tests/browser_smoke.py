"""Optional browser smoke test against a running synthetic demo.
Run: pip install playwright && playwright install chromium
     python -m server.tests.browser_smoke
"""
import io
from pathlib import Path
from openpyxl import load_workbook
from playwright.sync_api import sync_playwright


def main():
    with sync_playwright() as p:
        browser=p.chromium.launch(args=['--no-sandbox'])
        page=browser.new_page(viewport={'width':1440,'height':1050},accept_downloads=True)
        errors=[]
        page.on('pageerror',lambda e:errors.append(str(e)))
        page.goto('http://127.0.0.1:8000')
        page.locator('#fill-demo').click()
        page.locator('#login-form button').click()
        page.locator('#metrics .metric').first.wait_for()
        page.locator('[data-period="30"]').click()
        page.wait_for_timeout(300)
        page.locator('#employee-filter').select_option('1')
        page.wait_for_timeout(300)
        assert page.locator('#metrics .metric-value').first.inner_text()
        page.locator('#employee-filter').select_option('')
        page.locator('[data-view="calls"]').click()
        page.locator('#calls-table tbody tr').first.wait_for()
        page.locator('#type-filter').select_option('MISSED')
        page.wait_for_timeout(300)
        assert all('MISSED' in t for t in page.locator('#calls-table .badge').all_text_contents())
        page.locator('#call-search').fill('not-an-agent')
        page.wait_for_timeout(500)
        assert page.locator('#calls-table').inner_text().startswith('No matching calls')
        page.locator('#call-search').fill('')
        page.locator('#type-filter').select_option('')
        page.wait_for_timeout(500)
        page.locator('[data-view="employees"]').click()
        page.locator('#employee-table tbody tr').first.wait_for()
        page.locator('[data-enroll]').first.click()
        page.wait_for_timeout(250)
        assert 'disabled in the public demo' in page.locator('#toast').inner_text()
        page.locator('[data-view="reports"]').click()
        page.locator('#daily-table tbody tr').first.wait_for()
        with page.expect_download() as download:
            page.locator('#reports-view .export-btn').click()
        wb=load_workbook(io.BytesIO(Path(download.value.path()).read_bytes()))
        assert wb.sheetnames==['Overview','Daily','Employees','Call records','Daily targets']
        print('Excel download verified:',wb['Call records'].max_row-1,'records')
        page.locator('[data-view="employees"]').click()
        page.locator('[data-target]').first.wait_for()
        page.locator('[data-target]').first.click()
        page.locator('#target-dialog').wait_for(state='visible')
        page.locator('#target-form input[name="outgoing"]').fill('80')
        page.locator('#target-form input[name="unique_numbers"]').fill('40')
        page.locator('#target-form input[name="talk_minutes"]').fill('45')
        page.locator('#target-form .primary').click()
        page.locator('#target-dialog').wait_for(state='hidden')
        page.locator('[data-view="targets"]').click()
        page.locator('#target-table tbody tr').first.wait_for()
        page.locator('[data-period="today"]').click()
        page.wait_for_timeout(300)
        assert 'Goals assigned' in page.locator('#target-table').inner_text()
        page.screenshot(path='docs/screenshots/targets-v03.png',full_page=True)
        page.locator('[data-view="devices"]').click()
        page.locator('#device-table tbody tr').first.wait_for()
        assert page.locator('#device-table tbody tr').count()>=8
        page.locator('#sharing-table tbody tr').first.wait_for()
        page.locator('[data-view="settings"]').click()
        assert page.locator('.settings-panel').is_visible()
        page.locator('[data-view="overview"]').click()
        page.locator('[data-period="7"]').click()
        page.wait_for_timeout(300)
        Path('docs/screenshots').mkdir(parents=True,exist_ok=True)
        page.screenshot(path='docs/screenshots/dashboard.png',full_page=True)
        page.set_viewport_size({'width':390,'height':844})
        page.screenshot(path='docs/screenshots/mobile.png',full_page=True)
        assert page.evaluate('document.documentElement.scrollWidth <= window.innerWidth')
        page.set_viewport_size({'width':1440,'height':1050})
        page.locator('#logout').click()
        page.locator('#login').wait_for(state='visible')
        assert not errors,errors
        print('Browser smoke passed: login, presets, employee filter, call type/search, demo enrollment block, Excel, target assignment/progress, device sharing status, settings, mobile layout, logout. No JavaScript errors.')
        browser.close()

if __name__=='__main__': main()
