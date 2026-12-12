"""Run with python tests/preview_browser.py ASSET_DIR [preview.json]."""
from pathlib import Path
import base64, json, sys, os
from playwright.sync_api import sync_playwright

root = Path(sys.argv[1]).resolve()
assert (root / 'index.html').is_file(), 'Missing Studio character viewer'
with sync_playwright() as pw:
    browser = pw.chromium.launch(executable_path=os.getenv("CHROMIUM"),
        args=['--enable-unsafe-swiftshader', '--no-sandbox'])
    page = browser.new_page(viewport={'width':400,'height':360})
    errors = []
    page.on('pageerror', lambda exc: errors.append(str(exc)))
    page.route('**/*', lambda route: route.fulfill(path=root / route.request.url.split('/')[-1]))
    page.goto('https://studio.invalid/index.html')
    for index,name in enumerate(['Sky_Pilot','elf_character','Sky_Pilot']):
        page.evaluate('name=>selectRig(name)',name)
        page.wait_for_function("document.title==='Ready'")
        assert page.locator('canvas').is_visible()
        page.evaluate('setPose(null)')
        assert 'No' in page.locator('#status').inner_text()
        if len(sys.argv)>2 and index<2:
            frames=json.loads(Path(sys.argv[2]).read_text())['frames']
            for i, frame in enumerate(frames):
                png=page.evaluate('''j=>{
                    setPose(j);
                    return document.querySelector("canvas").toDataURL().split(",")[1];
                }''',frame['joints'])
                if os.getenv('FRAMES'):
                    Path(os.environ['FRAMES'],f'{name}-{i:03}.png').write_bytes(base64.b64decode(png))
                assert bool(page.locator('#status').inner_text()) == (frame['joints'] is None), i
                if i in [12,72,114]:
                    page.screenshot(path=f'/tmp/{name}-{i}.png')
            assert Path(f'/tmp/{name}-12.png').read_bytes()!=Path(f'/tmp/{name}-72.png').read_bytes()
        page.evaluate('turn()')
        assert not errors,errors
        print(name, 'passed',flush=True)
    browser.close()
