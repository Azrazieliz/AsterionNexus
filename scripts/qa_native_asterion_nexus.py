"""Exercise the actual shared native document workspace in the Nexus emulator."""
import re
import subprocess
import shlex
import time
from pathlib import Path
from xml.etree import ElementTree
PACKAGE="com.asterion.nexus"
ACTIVITY=PACKAGE+"/com.asterion.nexus.NexusAsterionActivity"
OUT=Path("build/asterion-nexus-qa")
OUT.mkdir(parents=True,exist_ok=True)
def adb(*args):return subprocess.check_output(["adb",*args],timeout=45)
def shell(*args):return adb("shell",shlex.join(args))
def screen(label):
    for attempt in range(5):
        dump=adb("exec-out","uiautomator","dump","/dev/tty")
        found=re.search(rb"<hierarchy\b.*?</hierarchy>",dump,re.S)
        if found:
            (OUT/(label+".xml")).write_bytes(found[0])
            return list(ElementTree.fromstring(found[0]).iter("node"))
        time.sleep(1)
    raise RuntimeError("UI hierarchy unavailable")
def node(label,expected):
    for _ in range(8):
        nodes=screen(label)
        for n in nodes:
            if expected in (n.get("text"),n.get("content-desc")):return n
        time.sleep(.5)
    (OUT/(label+"-missing.png")).write_bytes(adb("exec-out","screencap","-p"))
    raise AssertionError((expected,[(n.get("text"),n.get("content-desc")) for n in nodes]))
def tap(label,expected):
    n=node(label,expected)
    l,t,r,b=map(int,re.findall(r"\d+",n.get("bounds","")))
    shell("input","tap",str((l+r)//2),str((t+b)//2))
def capture(label):(OUT/(label+".png")).write_bytes(adb("exec-out","screencap","-p"))
def main():
    sample=Path("vendor/asterion-format/samples/packages/Acoustics.astk")
    assert sample.is_file(),sample
    adb("push",str(sample),"/sdcard/Download/Acoustics.astk")
    shell("am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE","-d","file:///sdcard/Download/Acoustics.astk")
    shell("am","start","-W","-n",ACTIVITY)
    tap("workspace","Open Asterion package")
    # Recent items may be indexed before their provider can actually open them.
    # Select through the concrete Downloads provider instead of the Recent facade.
    tap("roots","Show roots")
    tap("downloads","Downloads")
    time.sleep(2)
    for attempt in range(3):
        nodes=screen(f"download-list-{attempt}")
        target=next((x for x in nodes if x.get("text")=="Acoustics.astk"),None)
        if target is None:
            raise AssertionError("Fixture not present in Downloads")
        root=ElementTree.fromstring((OUT/f"download-list-{attempt}.xml").read_bytes())
        parents={child:parent for parent in root.iter() for child in parent}
        item=next(x for x in root.iter("node") if x.get("text")=="Acoustics.astk")
        while item in parents and not item.get("resource-id","").endswith("/item_root"):
            item=parents[item]
        l,t,r,b=map(int,re.findall(r"\d+",item.get("bounds","")))
        shell("input","tap",str(l+(r-l)//3),str((t+b)//2))
        time.sleep(2)
        if any(x.get("text")=="Inspect package" or x.get("content-desc")=="Inspect package" for x in screen(f"opened-{attempt}")):
            break
    else:
        capture("picker-failed")
        raise AssertionError("System picker did not return selected fixture")
    tap("inspect","Inspect package")
    tap("nested","Open Echo")
    tap("operator","sampleTime")
    tap("operator-input","Named inputs as JSON")
    shell("input","keyevent","KEYCODE_MOVE_END","KEYCODE_DPAD_LEFT","KEYCODE_DEL","KEYCODE_2")
    shell("input","keyevent","KEYCODE_BACK")
    tap("operator-execute","Execute operator")
    for attempt in range(8):
        if any('"result": 16000' in x.get("text","") for x in screen("operator-receipt")):
            break
        time.sleep(1)
    else:raise AssertionError("Embedded sampleTime result not 16000")
    capture("native-embedded-operator")
    shell("am","force-stop",PACKAGE)
if __name__=="__main__":
    try:main()
    finally:(OUT/"logcat.txt").write_bytes(adb("logcat","-d","-s","AndroidRuntime:E"))
