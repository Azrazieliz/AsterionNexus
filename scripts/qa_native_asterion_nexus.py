"""Exercise the actual shared native document workspace in the Nexus emulator."""
import re
import subprocess
import time
from pathlib import Path
from xml.etree import ElementTree
PACKAGE="com.asterion.nexus"
ACTIVITY=PACKAGE+"/com.asterion.nexus.NexusAsterionActivity"
OUT=Path("build/asterion-nexus-qa")
OUT.mkdir(parents=True,exist_ok=True)
def adb(*args):return subprocess.check_output(["adb",*args],timeout=45)
def shell(*args):return adb("shell",*args)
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
    if not any(n.get("text")=="Acoustics.astk" for n in screen("picker")):
        tap("roots","Show roots")
        tap("downloads","Downloads")
    tap("pick-knowledge","Acoustics.astk")
    tap("inspect","Inspect package")
    tap("nested","Open Echo")
    tap("operator","sampleTime")
    node("operator-input","Named inputs as JSON")
    capture("native-embedded-operator")
    shell("am","force-stop",PACKAGE)
if __name__=="__main__":
    try:main()
    finally:(OUT/"logcat.txt").write_bytes(adb("logcat","-d","-s","AndroidRuntime:E"))
