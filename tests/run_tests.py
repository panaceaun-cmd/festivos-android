"""Automatic checks of the app page (app/src/main/assets/index.html) in a real browser.
Run:  pip install playwright && playwright install chromium && python3 tests/run_tests.py
Exit code 1 when any check fails (the GitHub workflow "Tests" uses it)."""
import asyncio, json, os, re, subprocess, sys, time, urllib.request
from playwright.async_api import async_playwright

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'app', 'src', 'main', 'assets')
PORT = 8799
FAILS = []

def check(name, ok, info=''):
    print(('PASS ' if ok else 'FAIL ') + name + ((' — ' + str(info)) if info and not ok else ''))
    if not ok: FAILS.append(name)

async def new_page(p, prefs=None, init=''):
    b = await p.chromium.launch(); pg = await b.new_page(viewport={'width': 400, 'height': 820}); pg.errs = []
    pg.on('pageerror', lambda e: pg.errs.append(str(e)))
    await pg.route('**/*', lambda r: r.continue_() if 'localhost' in r.request.url else r.abort())   # no internet in tests
    pr = {'__lang': 'ru', '__region': 'madrid', '__city': 'Madrid'}; pr.update(prefs or {})
    await pg.add_init_script("localStorage.getItem('festivosPrefs')||localStorage.setItem('festivosPrefs'," + json.dumps(json.dumps(pr)) + ");" + init)
    await pg.goto('http://localhost:%d/index.html' % PORT); await pg.wait_for_timeout(1500)
    return b, pg

async def main():
    srv = subprocess.Popen([sys.executable, '-m', 'http.server', str(PORT)], cwd=ROOT, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    time.sleep(1.5)
    try:
        urllib.request.urlopen('http://localhost:%d/index.html' % PORT, timeout=5)
        async with async_playwright() as p:
            # 1. loads without errors, in several languages
            for lang in ['ru', 'es', 'en', 'ar', 'zh']:
                b, pg = await new_page(p, {'__lang': lang}); check('loads without errors [%s]' % lang, not pg.errs, pg.errs); await b.close()
            # 2. translations: every key used by the code exists in all 50 languages, placeholders match English
            src = open(os.path.join(ROOT, 'index.html'), encoding='utf-8').read()
            used = set(re.findall(r"\bt\(\s*'([a-zA-Z0-9_]+)'", src)) | set(re.findall(r'data-i18n="([a-zA-Z0-9_]+)"', src))
            b, pg = await new_page(p); d = await pg.evaluate('JSON.parse(JSON.stringify(I18N))'); await b.close()
            check('50 languages', len(d) == 50, len(d))
            en = d['en']; miss = []; ph = []
            for l, tb in d.items():
                for k in used:
                    if k not in en: continue
                    v = tb.get(k)
                    if not v: miss.append(l + ':' + k); continue
                    if sorted(re.findall(r'\{\w+\}', str(en[k]))) != sorted(re.findall(r'\{\w+\}', str(v))): ph.append(l + ':' + k)
            check('no missing/empty translations', not miss, miss[:8]); check('placeholders match English', not ph, ph[:8])
            # 3. reminder form: new reminder, "Once more" chain, every N days, past-time warning
            b, pg = await new_page(p)
            await pg.evaluate('openReminderForm(null,null)'); await pg.wait_for_timeout(300)
            await pg.fill('#fTitle', 'Test'); await pg.evaluate("document.getElementById('fDate').value='2026-01-05'")
            await pg.evaluate("document.getElementById('saveReminderBtn').click()"); await pg.wait_for_timeout(300)
            check('past time asks first', await pg.evaluate("!!document.getElementById('pastKeep')") and await pg.evaluate('reminders.length') == 0)
            await pg.evaluate("document.getElementById('pastEdit').click()")
            await pg.evaluate("document.getElementById('fDate').value='2099-03-01'; const s=document.getElementById('fRecurrence'); s.value='again'; s.dispatchEvent(new Event('change'))")
            for i in range(3):
                await pg.evaluate("document.getElementById('saveReminderBtn').click()"); await pg.wait_for_timeout(250)
            check('"Once more" x3 saves 3 and keeps a form open', await pg.evaluate('reminders.length') == 3 and await pg.evaluate("!!document.getElementById('fTitle')"))
            await pg.evaluate("document.getElementById('fRecurrence').value='ndays'; document.getElementById('fRecurrence').dispatchEvent(new Event('change')); document.getElementById('fEvery').value=4")
            await pg.evaluate("document.getElementById('saveReminderBtn').click()"); await pg.wait_for_timeout(250)
            check('every N days is saved', await pg.evaluate("reminders.some(r=>r.recurrence==='ndays' && r.every===4)"))
            fire = await pg.evaluate("remNextFire({date:'2020-01-01',time:'09:00',recurrence:'ndays',every:5,advances:['d0']})")
            check('every N days finds a future occurrence', isinstance(fire, (int, float)) and fire > time.time() * 1000)
            check('no errors in reminder flow', not pg.errs, pg.errs); await b.close()
            # 4. birthday prefix + hint
            b, pg = await new_page(p)
            await pg.evaluate('openReminderForm(null,null)'); await pg.wait_for_timeout(300)
            await pg.evaluate("document.querySelector('#typeRow [data-t=cumpleanos]').click()")
            v = await pg.input_value('#fTitle'); check('birthday type writes the prefix', v.strip().endswith(':') and len(v) > 3, v)
            check('grey hint is shown', await pg.evaluate("document.getElementById('fTitleHint').style.display") != 'none')
            await pg.focus('#fTitle'); await pg.keyboard.type('Ivanov')
            check('hint disappears when typing', await pg.evaluate("document.getElementById('fTitleHint').style.display") == 'none'); await b.close()
            # 5. "New planning": bridges template + advice under the note
            b, pg = await new_page(p)
            await pg.evaluate("openPlanForm(null,{start:'2027-03-01',end:'2027-03-02'})"); await pg.wait_for_timeout(300)
            check('planning advice shows working days', await pg.evaluate("document.getElementById('plAdvice').innerText.length") > 20)
            await pg.select_option('#plTpl', 'bridge'); await pg.wait_for_timeout(200)
            check('bridges template fills the plan dates', await pg.evaluate("document.getElementById('plTitle').value.length") > 0)
            check('no errors in planning', not pg.errs, pg.errs); await b.close()
            b, pg = await new_page(p, {'__theme': 'dark'})
            check('dark theme darkens the picture', await pg.evaluate("document.getElementById('bgStyle').textContent.includes('rgba(0,0,0,')"))
            check('default picture is set', await pg.evaluate("document.getElementById('bgStyle').textContent.includes('data:image/jpeg')")); await b.close()
    finally:
        srv.terminate()
    print('\n%d check(s) failed' % len(FAILS) if FAILS else '\nAll checks passed'); sys.exit(1 if FAILS else 0)

asyncio.run(main())
