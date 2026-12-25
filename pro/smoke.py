"""Exercise the signed APK on an empty emulator without granting privileges."""
import re, subprocess, time, xml.etree.ElementTree as ET

def shell(*args):
    return subprocess.check_output(["adb","shell",*map(str,args)],timeout=25)

def find(text, tap=False):
    labels=[]
    for attempt in range(9):
        time.sleep(1)
        try:
            shell("uiautomator","dump","/sdcard/view.xml")
            tree=ET.fromstring(shell("cat","/sdcard/view.xml"))
        except (subprocess.SubprocessError,ET.ParseError):
            continue
        labels=[n.get("text","") for n in tree.iter()]
        if any("isn't responding" in s and "SignalRadar" not in s for s in labels):
            for node in tree.iter():
                if node.get("text")=="Wait":
                    x,y,r,b=map(int,re.findall(r"-?\d+",node.get("bounds")))
                    shell("input","tap",(x+r)//2,(y+b)//2)
                    break
            continue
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
for tab,heading in [("Network","DEVICE TRAFFIC"),("Firewall","LOCAL FIREWALL"),("Hardware","PROCESSOR"),("Security","PATCH ADVISORIES"),("Automation","WHILE PRO IS OPEN"),("AI","OFFLINE CHECKS"),("Reports","LOCAL HISTORY")]:
    find("Sections ▾",True)
    find(tab,True)
    find(heading)
for tab,heading in [("Station","STATION  /"),("Radios","RADIO HARDWARE"),("Privacy","PRIVACY WATCH"),("Lab","HOMELAB  /")]:
    find("Home",True)
    find(tab,True)
    find(heading)
print("Smoke test complete")
