"""Run with ASSET_DIR and a BODY25 track. Exercise real WebGL frame readback."""
import base64, json, os, sys
from pathlib import Path
from playwright.sync_api import sync_playwright
import cv2
import numpy as np

def run():
    root=Path(sys.argv[1]).resolve()
    frames=json.loads(Path(sys.argv[2]).read_text())['frames']
    with sync_playwright() as pw:
        browser=pw.chromium.launch(executable_path=os.getenv('CHROMIUM'),args=['--enable-unsafe-swiftshader','--no-sandbox'])
        page=browser.new_page(viewport={'width':380,'height':280})
        page.route('**/*',lambda route:route.fulfill(path=root/route.request.url.split('/')[-1]))
        page.goto('https://studio.invalid/index.html')
        page.evaluate("selectRig('Mallow')")
        assert page.title()=='Ready',page.title()
        for half in [False,True]:
            page.evaluate('v=>setHalf(v)',half)
            images=[]
            for i,f in enumerate(frames):
                joints=f['joints']
                if half:
                    for k in range(8,15): joints[k]=[0,0,0,0]
                raw=page.evaluate('p=>exportFrame(p,false)',joints)
                image=cv2.imdecode(np.frombuffer(base64.b64decode(raw),np.uint8),1)
                assert image.shape==(640,640,3)
                y,x=np.where(abs(image.astype(float)-image[0,0]).max(axis=2)>35)
                assert len(y)>10000 and y.min()>0,(i,len(y),y.min())
                if not half: assert y.max()<639
                else: assert y.max()==639 and y.min()<140
                images.append(image)
                if os.getenv('FRAMES'):
                    cv2.imwrite(f"{os.environ['FRAMES']}/{int(half)}-{i:03d}.jpg",image)
            delta=max(cv2.absdiff(im,images[0]).mean() for im in images)
            assert delta>.1,delta
            print('half' if half else 'full',len(images),delta,flush=True)
        browser.close()
if __name__=='__main__': run()
