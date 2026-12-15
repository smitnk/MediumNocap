"""Drive the installed Studio APK from Android's real picker through export."""
import json
from pathlib import Path
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
import zipfile

PKG = "com.smitnk.easymocap.studio"
out = Path(sys.argv[1]).resolve()


def adb(*args, binary=False):
    return subprocess.check_output(["adb", *map(str, args)], text=not binary, timeout=60)


def dump():
    adb("shell", "uiautomator", "dump", "/sdcard/studio-test.xml")
    return ET.fromstring(adb("shell", "cat", "/sdcard/studio-test.xml"))


def nodes(label, exact=True):
    tree = dump()
    result = []
    for n in tree.iter("node"):
        for key in ("text", "content-desc"):
            value = n.get(key, "").strip().casefold()
            if (value == label.casefold() if exact else label.casefold() in value):
                result.append(n)
                break
    return result


def wait_node(label, attempts=8, exact=True, scroll=False):
    for _ in range(attempts):
        found = nodes(label, exact)
        if found:
            return found[0]
        if scroll:
            swipe("up")
        time.sleep(0.6)
    (out / "last-ui.xml").write_text(ET.tostring(dump(), encoding="unicode"))
    raise AssertionError("No UI element: " + label)


def center(node):
    a, b, c, d = map(int, re.findall(r"\d+", node.attrib["bounds"]))
    return (a + c) // 2, (b + d) // 2


def tap(label, **kwargs):
    n = wait_node(label, **kwargs)
    if n.get("enabled") == "false":
        raise AssertionError("Button disabled: " + label)
    xy = center(n)
    adb("shell", "input", "tap", *xy)
    return xy


def swipe(direction):
    nums = re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))
    w, h = map(int, nums[-1])
    a, b = int(h * .76), int(h * .30)
    if direction == "down":
        a, b = b, a
    # The preview captures orbit gestures. Scroll along the outer card gutter.
    x=w//25
    adb("shell", "input", "swipe", x, a, x, b, 260)
    time.sleep(.4)


def wait_log(marker, timeout=360):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        s = adb("logcat", "-d", "-s", "UpstreamEasyMocap:I")
        (out / "logcat.txt").write_text(s)
        if marker in s:
            return
        if "Task failed" in s or "MP4 export failed" in s:
            raise AssertionError(s[-4500:])
        time.sleep(3)
    raise AssertionError("Missing log result: " + marker)


def exported_video(label):
    wait_log("MOTION_VIDEO_SAVED",timeout=210)
    log = (out/"logcat.txt").read_text()
    name = re.findall(r"MOTION_VIDEO_SAVED (Mallow-[0-9]+\.mp4)",log)[-1]
    path = out/("Mallow-"+label+".mp4")
    adb("pull","/sdcard/Movies/MediumNocap/"+name,path)
    raw=subprocess.check_output(["ffmpeg","-v","error","-i",str(path),"-f","rawvideo","-pix_fmt","gray","-"])
    stride=640*640
    assert len(raw)==30*stride,len(raw)
    assert max(raw[:stride])-min(raw[:stride])>60
    assert any(sum(abs(a-b)>12 for a,b in zip(raw[:stride],raw[j*stride:(j+1)*stride]))>200
               for j in [7,15,22]), "Frozen export"


def clear_log():
    adb("logcat", "-c")


def clear_top():
    for _ in range(6):
        if nodes("Live camera"): return
        swipe("down")


def read_app(path, binary=False):
    return adb("exec-out", "run-as", PKG, "cat", path, binary=binary)


def launch():
    adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")


def run():
    launch()
    tap("Run demo")
    wait_log("STUDIO_PREVIEW_READY")
    demo = json.loads(read_app("files/work/preview.json"))
    assert demo["demo"] is True and demo["detectedFrames"] > 5 and demo["mode"] == "landmarks"
    clip = out / "Studio-Test.mp4"
    # Public NASA test input only. Turn the image upside down and re-encode;
    # no rotation metadata or private user footage enters CI.
    public_demo = out / "Public-Demo.mp4"
    public_demo.write_bytes(read_app("files/guest-studio-v2/opt/studio-assets/demo.mp4", binary=True))
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", str(public_demo),
                    "-vf", "hflip,vflip", "-an", "-c:v", "libx264",
                    "-pix_fmt", "yuv420p", str(clip)], check=True, timeout=60)
    adb("shell", "mkdir", "-p", "/sdcard/Download")
    adb("push", clip, "/sdcard/Download/Studio-Test.mp4")
    clear_top()
    tap("Import MP4")
    if not nodes("Studio-Test.mp4"):
        # Some DocumentsUI releases ignore the initial URI; select Downloads.
        try:
            tap("Show roots", attempts=2)
        except AssertionError:
            tap("Open from", attempts=2)
        tap("Downloads")
    tap("Studio-Test.mp4")
    clear_log()
    tap("Process offline")
    wait_log("STUDIO_PREVIEW_READY")
    report = json.loads(read_app("files/work/preview.json"))
    assert report["demo"] is False and report["mode"] == "landmarks"
    assert report["detectedFrames"] >= 5 and report["frames"][0]["joints"] != report["frames"][-1]["joints"]
    inverted = sum(1 for frame in report["frames"]
                   if (j := frame["joints"]) and min(j[1][3],j[8][3]) >= .3 and j[1][1] < j[8][1] - .10)
    assert inverted >= .75 * report["totalFrames"], (inverted, report["totalFrames"])
    (out / "inverted-import-evidence.json").write_text(json.dumps(
        {"fixture": "180-degree rotation of bundled NASA photo demo",
         "inverted_frames": inverted, "sampled_frames": report["totalFrames"]}, indent=2))
    wait_node("Detected landmarks (not SMPL)", exact=False, scroll=True)
    for label, rig in [("Mallow","Mallow"), ("Sky Pilot","Sky_Pilot"), ("Elf","elf_character")]:
        tap(label, scroll=True)
        wait_log("CHARACTER_Ready " + rig, timeout=90)
        # UIAutomator waits for idle before dumping. The timeline updates
        # continuously during playback, so reuse the same button coordinates.
        xy = tap("Play", scroll=True)
        time.sleep(1.2)
        adb("shell", "input", "tap", *xy)
        wait_node("Play")
        tap("Rotate view")
        time.sleep(2)
        (out / (rig + ".png")).write_bytes(adb("exec-out", "screencap", "-p", binary=True))
        if label=="Mallow":
            clear_log()
            tap("Export character MP4",scroll=True)
            exported_video("import")
            time.sleep(1)
    tap("Skeleton")
    xy = tap("Play", scroll=True)
    time.sleep(.55)
    adb("shell", "input", "tap", *xy)
    wait_node("Play")
    tap("Rotate view")
    (out / "studio-preview.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))
    tap("Export motion ZIP", scroll=True)
    tap("Save")
    wait_log("STUDIO_EXPORT_SAVED")
    saved = out / "exported-from-android.zip"
    adb("pull", "/sdcard/Download/MediumNocap-motion.zip", saved)
    with zipfile.ZipFile(saved) as z:
        assert z.testzip() is None
        data = json.loads(z.read("session.json"))
        assert data["demo"] is False and data["mode"] == "landmarks" and data["detectedFrames"] >= 5
        assert any(name.startswith("keypoints3d/") for name in z.namelist())
        assert "motion.bvh" not in z.namelist()
        (out / "video-evidence.json").write_text(json.dumps(data, indent=2))
    tap("Advanced tools", scroll=True)
    clear_log()
    tap("Verify video and upstream fitting", scroll=True)
    wait_log("STUDIO_FIT_VERIFIED")
    fitting = json.loads(read_app("files/work/studio-fit-evidence.json"))
    assert fitting["fit_function"] == "easymocap.pipeline.basic.smpl_from_keypoints3d"
    assert fitting["fitted_frames"] == fitting["bvh_frames"] >= 5
    (out / "fit-evidence.json").write_text(json.dumps(fitting, indent=2))
    clear_top()
    clear_log()
    adb("shell","pm","grant",PKG,"android.permission.CAMERA")
    # The emulator cameras show a checkerboard. Seed a separate known take
    # for the encoder test without modifying the camera stream or detector.
    subprocess.run(["adb","shell","run-as",PKG,"sh","-c","'cat > files/last-take.json'"],
                   input=Path(__file__).with_name("walk.json").read_bytes(),check=True)
    tap("Live camera")
    wait_log("LIVE_FRAME front",timeout=90)
    wait_log("CHARACTER_Ready Mallow",timeout=60)
    (out/"live-mallow.png").write_bytes(adb("exec-out","screencap","-p",binary=True))
    # Stop the renderer mid-take. No destination should have been created.
    before=adb("shell","ls","/sdcard/Movies/MediumNocap")
    tap("Export MP4")
    time.sleep(.25)
    adb("shell","am","force-stop",PKG)
    assert adb("shell","ls","/sdcard/Movies/MediumNocap")==before
    assert json.loads(read_app("files/last-take.json"))["duration"]==2000
    clear_log()
    launch()
    tap("Live camera")
    wait_log("LIVE_FRAME front",timeout=90)
    wait_log("CHARACTER_Ready Mallow",timeout=60)
    for mode in ["full","half"]:
        if mode=="half":
            tap("Full view")
            wait_node("Half view")
        clear_log()
        tap("Export MP4")
        exported_video(mode)
        wait_log("LIVE_FRAME front",timeout=90)
    tap("Sky Pilot")
    wait_log("CHARACTER_Ready Sky_Pilot",timeout=60)
    (out / "live-pilot.png").write_bytes(adb("exec-out","screencap","-p",binary=True))
    tap("Elf")
    wait_log("CHARACTER_Ready elf_character",timeout=60)
    tap("Flip camera")
    wait_log("LIVE_FRAME back",timeout=90)
    tap("Rotate")
    time.sleep(1)
    (out / "live-elf.png").write_bytes(adb("exec-out","screencap","-p",binary=True))
    tap("Stop camera")
    wait_node("Live camera")
    assert json.loads(read_app("files/work/preview.json")) == report
    print(json.dumps({"video": data, "fit": fitting}, indent=2))


try:
    run()
except Exception:
    (out / "failure.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))
    (out / "failure-logcat.txt").write_text(adb("logcat", "-d", "-s", "UpstreamEasyMocap:I"))
    raise
