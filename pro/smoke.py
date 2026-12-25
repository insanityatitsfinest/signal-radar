"""Exercise the signed APK on an empty emulator without granting privileges."""
import re, subprocess, time, xml.etree.ElementTree as ET

def shell(*args):
    return subprocess.check_output(["adb","shell",*map(str,args)],timeout=25)

def find(text, tap=False):
    labels=[]
    for attempt in range(6):
        time.sleep(1)
        shell("uiautomator","dump","/sdcard/view.xml")
        tree=ET.fromstring(shell("cat","/sdcard/view.xml"))
        labels=[n.get("text","") for n in tree.iter()]
        for n in tree.iter():
            if (text in n.get("text","") if not tap else text == n.get("text","")):
                print("Found",text,flush=True)
                if tap:
                    left,top,right,bottom=map(int,re.findall(r"-?\d+",n.get("bounds")))
                    shell("input","tap",(left+right)//2,(top+bottom)//2)
                return
    raise AssertionError((text,labels))

find("THIS PHONE")
find("Save snapshot",True)
find("Saved to Reports")
find("Dismiss",True)
find("Wi-Fi",True)
find("CURRENT WI-FI")
find("Bluetooth",True)
find("Allow Nearby devices")
find("USB",True)
find("USB HOST")
find("Sections ▾",True)
find("Root",True)
find("Run root check")
print("Smoke test complete")
