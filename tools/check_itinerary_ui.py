"""Optional browser checks for the desktop trip planner. Requires Playwright and a local browser."""
import argparse
import os
from playwright.sync_api import sync_playwright
from pathlib import Path
cli=argparse.ArgumentParser(description=__doc__)
cli.add_argument('--port',type=int,default=8765)
cli.add_argument('--channel',default='msedge' if os.name=='nt' else 'chromium')
args=cli.parse_args()
root=f'http://127.0.0.1:{args.port}/'
folder=Path(__file__).resolve().parents[1]/'.runtime'
folder.mkdir(exist_ok=True)
def capture(p,key):
    p.screenshot(path=str(folder/('layout-'+key+'.png')),full_page=True)
    assert p.evaluate('document.documentElement.scrollWidth <= innerWidth + 1')
def ready(p):
    p.locator('#travel-nav').wait_for(timeout=12000)
    p.wait_for_function('document.querySelector("#availability").innerText.length>0')
def assert_dates(p):
    actual=p.locator('input:is([type=date],[type=time],[type=datetime-local])').evaluate_all("""els=>els.map(e=>[e.id||e.name||e.dataset.ticket||e.dataset.visit,e.value,e.parentElement.querySelector('.date-text')?.value,e.parentElement.querySelector('.date-text')?.placeholder,getComputedStyle(e).opacity])""")
    for key,iso,txt,ph,alpha in actual:
        assert txt is not None and ph and alpha=='0' and iso.replace('T',' ')==txt, (key,iso,txt,ph,alpha)
with sync_playwright() as pw:
    b=pw.chromium.launch(channel=args.channel,headless=True)
    try:
        for w,h in [(1280,688),(1490,940),(916,760),(390,844),(340,695)]:
            p=b.new_page(viewport={'width':w,'height':h},locale='zh-CN',timezone_id='Asia/Shanghai')
            errors=[]
            p.on('pageerror',lambda e:(print('PAGE ERROR',e,flush=True),errors.append(str(e))))
            p.on('dialog',lambda d:d.accept())
            p.set_default_timeout(11000)
            p.route('**/*',lambda r:r.continue_() if r.request.url.startswith((root,'blob:','data:')) else r.abort())
            try:
                p.goto(root,wait_until='domcontentloaded')
                ready(p)
                assert p.locator('input[value=live]').is_checked()
                p.locator('[data-view=edit]').click()
                assert p.locator('#trip-beta').inner_text()=='测试版'
                assert p.locator('#trip-guide .trip-line').count()==0
                assert p.locator('#trip-guide li').count()==3
                assert p.locator('#trip-report .trip-hero').count()==0
                assert p.locator('#trip-sample').bounding_box()['height']<(70 if w<551 else 56)
                assert not p.locator('#trip-sample .sample-route').evaluate('e=>e.scrollWidth>e.clientWidth+2')
                assert p.locator('#trip-start').locator('..').locator('.date-text').get_attribute('placeholder')=='留空自动倒推'
                assert p.locator('#trip-start').input_value()==''
                assert_dates(p)
                capture(p,'draft-'+str(w))
                print('DRAFT',w,'sample',p.locator('#trip-sample').bounding_box()['height'],'guide',p.locator('#trip-guide').bounding_box()['height'],flush=True)
                if w in (1280,390):
                    display=p.locator('#trip-start').locator('..').locator('.date-text')
                    assert display.evaluate('e=>e.labels[0].textContent.includes("出发时间")')
                    display.fill('2026年12月14日 15:44')
                    display.press('Tab')
                    assert p.locator('#trip-start').input_value()=='2026-12-14T15:44'
                    display.fill('2026-02-30 15:45')
                    assert not display.evaluate('e=>e.checkValidity()')
                    display.fill('');display.press('Tab')
                    assert p.locator('#trip-start').input_value()==''
                    p.locator('#edit-ticket').click()
                    p.locator('#add-visit').click()
                    capture(p,'details-'+str(w))
                    assert_dates(p)
                    for typ,value in (('date','2026-12-14'),('departure','16:45'),('arrival','2026-12-14T17:35')):
                        field=p.locator('[data-ticket='+typ+']')
                        field.fill(value)
                        assert field.input_value()==value
                    p.locator('[data-visit=at]').fill('2026-12-14T18:15')
                    assert_dates(p)
                    p.locator('#trip-new').click()
                p.locator('#trip-sample').click()
                p.locator('#trip-report .trip-outcome.conflict').wait_for(timeout=30000)
                assert p.locator('[data-ticket=number]').input_value()=='C3868'
                assert_dates(p)
                assert '1 分 58 秒' in p.locator('#trip-report').inner_text()
                if w in (1280,390): capture(p,'result-'+str(w))
                p.get_by_role('button',name='用这个时间重新规划').click()
                p.locator('#trip-report .trip-outcome').wait_for(timeout=30000)
                assert p.locator('#trip-start').input_value().startswith('2026-12-14T15:51')
                assert_dates(p)
                p.locator('#trip-leave-example').click()
                assert_dates(p)
                p.locator('[data-view=saved]').click()
                assert p.locator('#trip-beta').is_hidden()
                p.locator('[data-view=route]').click()
                p.locator('#journey-limits').evaluate('e=>e.open=true')
                assert_dates(p)
                assert p.locator('[name=arriveBy]').locator('..').locator('.date-text').is_visible()
                # Prevent remote live lookups. Check both the visible editor and serialized values.
                p.route(root+'api/routes**',lambda r:r.abort())
                last=p.locator('[name=arriveBy]').locator('..').locator('.date-text')
                last.fill('2027-01-23 09:22:31')
                last.press('Tab')
                assert p.locator('[name=arriveBy]').input_value()=='2027-01-23T09:22:31'
                last.fill('')
                last.press('Tab')
                p.locator('.modes label').filter(has_text='指定时间预测').click()
                depart=p.locator('[name=departure]').locator('..').locator('.date-text')
                depart.fill('2027/01/23 08:00')
                depart.press('Tab')
                assert p.locator('[name=departure]').input_value()=='2027-01-23T08:00'
                assert_dates(p)
                p.locator('.modes label').filter(has_text='实时查询').click()
                assert p.locator('#depart-control').is_hidden()
                assert not errors
                print('PASS',w,flush=True)
            except Exception:
                p.screenshot(path=str(folder/'layout-error.png'),full_page=True)
                raise
            finally:p.close()
    finally:b.close()
