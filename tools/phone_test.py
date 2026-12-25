#!/usr/bin/env python3
"""phone_test.py - installs the real APK on a (virtual) Android phone and plays a drive.

    python3 tools/phone_test.py app-debug.apk        needs adb and a running emulator with Google apps

It turns the switches on, presses Start, drives with invented GPS, opens Maps and Messages, looks at the report, locks the
phone, takes a permission back, and checks after every step that the app is alive. Screenshots go to the folder shots/.
"""
import os, re, subprocess, sys, threading, time
import xml.etree.ElementTree as ET

APP = "com.smartfleet.driver"
failed = []
os.makedirs("shots", exist_ok=True)


def adb(*args, timeout=60):
    return subprocess.run(["adb", *args], capture_output=True, timeout=timeout).stdout


def sh(command):
    return adb("shell", command).decode("utf-8", "ignore")


def check(name, ok, info=""):
    print(("ok    " if ok else "FAIL  ") + name + ("" if ok else "   [%s]" % str(info)[:8000]), flush=True)
    if not ok:
        failed.append(name)


def shot(name):
    with open("shots/%s.png" % name, "wb") as f:
        f.write(adb("exec-out", "screencap", "-p"))


def screen():
    """[(text, (x1, y1, x2, y2))] of everything on the screen."""
    for _ in range(4):
        sh("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml")
        raw = adb("exec-out", "cat", "/sdcard/ui.xml").decode("utf-8", "ignore")
        if "<hierarchy" in raw:
            nodes = []
            for n in ET.fromstring(raw[raw.index("<?xml"):] if "<?xml" in raw else raw).iter("node"):
                label = n.get("text") or n.get("content-desc")
                if label:
                    nodes.append((label, tuple(int(v) for v in re.findall(r"\d+", n.get("bounds")))))
            return nodes
        time.sleep(1)
    return []


def swipe(up=True):
    a, b = (1500, 700) if up else (700, 1500)
    sh("input swipe 500 %d 500 %d 400" % (a, b))
    time.sleep(0.7)


def tap(label):
    """Scrolls until the text is there and taps it."""
    for step in range(16):
        for text, (x1, y1, x2, y2) in screen():
            if text == label and y2 - y1 > 20 and y1 > 80 and y2 < 2250:
                sh("input tap %d %d" % ((x1 + x2) // 2, (y1 + y2) // 2))
                time.sleep(1)
                return True
        swipe(up=step < 8)
    check("found on the screen: " + label, False, [t for t, _ in screen()])
    return False


def top():
    for _ in range(6):
        swipe(up=False)


def texts():
    return "\n".join(t for t, _ in screen())


def log():
    return sh("run-as %s cat files/driving_log.txt files/driving_log_open.txt 2>/dev/null" % APP)


def open_app(package):
    sh("monkey -p %s -c android.intent.category.LAUNCHER 1" % package)


def alive():
    return "isForeground=true" in sh("dumpsys activity services " + APP)


def gps_source():
    """Android's own test GPS. If this Android refuses it: the GPS of the emulator."""
    sh("logcat -G 8M")
    for root in (False, True):
        if root:
            print(adb("root").decode()); time.sleep(4); adb("wait-for-device")
        print(sh("appops set com.android.shell android:mock_location allow 2>&1; appops set --uid %d android:mock_location allow 2>&1;"
                 "cmd location providers add-test-provider gps 2>&1; cmd location providers set-test-provider-enabled gps true 2>&1;"
                 "cmd location providers set-test-provider-location gps --location 30.0105,30.9867 --accuracy 5 2>&1"
                 % (0 if root else 2000))[-900:])
        seen = [line.strip() for line in sh("dumpsys location").splitlines() if "30.0105" in line]
        print("gps:", "root" if root else "shell", seen[:2])
        if seen:
            return "test"
    return "emulator"


class Car(threading.Thread):
    """Invented GPS: one position per second, 54 km/h to the north, or standing. It sends no speed: the app has to find it."""
    def __init__(self, source):
        super().__init__(daemon=True)
        self.kmh, self.lat, self.source, self.sent = 0.0, 30.0105, source, 0

    def run(self):
        last = time.time()
        while True:
            now = time.time()
            self.lat += self.kmh / 3.6 * (now - last) / 111195.0
            last = now
            if self.source == "test":
                answer = sh("cmd location providers set-test-provider-location gps --location %.6f,30.986700 --accuracy 5 2>&1" % self.lat)
            else:
                answer = adb("emu", "geo", "fix", "30.986700", "%.6f" % self.lat).decode()
            self.sent += 1
            if self.sent == 1 or (answer.strip() not in ("", "OK") and self.sent % 20 == 0):
                print("gps answer:", answer.strip()[:300], flush=True)
            time.sleep(max(0.0, 1.0 - (time.time() - now)))


print(adb("install", "-r", "-g", sys.argv[1], timeout=240).decode())
sh("appops set %s GET_USAGE_STATS allow" % APP)
sh("settings put secure location_mode 3; svc bluetooth enable; svc power stayon true; input keyevent 82")
system = sh("pidof system_server").strip()
car = Car(gps_source()); car.start()
adb("logcat", "-c")

print("-- start")
open_app(APP); time.sleep(5)
first = texts()
check("the app opens and does not say Connected", "Not connected" in first and "SMART FLEET" in first, first)
shot("1_first_start")
for name in ("Share GPS location", "Share app usage", "Share OpenStreetMap road speed-limit context"):
    tap(name)
shot("2_switches")
tap("Start sharing"); time.sleep(4)
check("the service runs in the foreground", alive(), sh("dumpsys activity services " + APP)[:600])
time.sleep(10); top(); shot("3_parked")
print(texts())
check("standing car: not driving", "Not driving" in texts(), texts())

print("-- drive")
car.kmh = 54.0; time.sleep(12)
now = texts(); shot("4_driving")
check("speed is shown", re.search(r"[456]\d km/h", now) is not None, now)
check("driving is noticed", "Driving, phone use is OK" in now, now)
installed = sh("pm list packages")
chat = "com.google.android.apps.messaging" if "com.google.android.apps.messaging" in installed else "com.android.messaging"
print("maps installed:", "com.google.android.apps.maps" in installed, " chat app:", chat)
open_app("com.google.android.apps.maps"); time.sleep(9); shot("5_maps")
notes = sh("dumpsys notification --noredact")
check("Maps: no warning", "Put the phone away" not in notes)
open_app(chat); time.sleep(6); shot("6_chat_warning")
notes = sh("dumpsys notification --noredact")
check("Messages: the warning is there", "Put the phone away" in notes, notes[-600:])
time.sleep(6)
sh("input keyevent 3"); time.sleep(4)
lines = log(); print(lines)
check("Messages is in the log as chat", re.search(r"^use\t.*messaging\t.*\tCHAT\t", lines, re.M) is not None, lines)
if "com.google.android.apps.maps" in installed:
    check("Maps is in the log as maps", re.search(r"^use\t.*maps\t.*\tMAPS\t", lines, re.M) is not None, lines)

print("-- report")
open_app(APP); time.sleep(3); top(); shot("7_main_after")
check("the main screen counts it", "Not allowed today: 1 time" in texts(), texts())
tap("Open the report"); time.sleep(2); shot("8_report")
report = texts(); print(report)
check("the report names it", "not allowed while driving" in report and "(chat)" in report, report)
swipe(); swipe(); shot("9_report_end")
tap("Send the report"); time.sleep(3); shot("10_send")
sh("input keyevent 4"); time.sleep(1); tap("Back"); time.sleep(1); top()
time.sleep(5)
check("the window \"Send\" is not counted as another app", "Not allowed today: 1 time" in texts() and "IntentResolver" not in texts(), texts())
tap("☀ Day"); time.sleep(2); shot("11_day")
tap("☾ Night"); time.sleep(1)

print("-- test mode: warns although the car stands")
car.kmh = 0.0; time.sleep(20); top()
check("standing car: not driving", "Not driving" in texts(), texts())
tap("Test mode (car standing)"); time.sleep(2); top(); shot("13_test_mode")
check("test mode is shown", "TEST:" in texts() and "Test mode is ON" in texts(), texts())
open_app(chat); time.sleep(6)
check("test mode: the warning is there at 0 km/h", "Put the phone away" in sh("dumpsys notification --noredact"))
open_app(APP); time.sleep(3); top(); tap("Test mode is ON: tap to end it"); time.sleep(2)
open_app(chat); time.sleep(6)
check("test mode off: no warning", "Put the phone away" not in sh("dumpsys notification --noredact"))
open_app(APP); time.sleep(3)

print("-- choose the allowed apps")
def switch_chat():
    open_app(APP); time.sleep(3); top(); tap("Open the report"); time.sleep(2)
    tap("Choose the allowed apps"); time.sleep(4)
    found = tap("Allow Messages") if chat_name else False
    shot("14_apps")
    return found


chat_name = "messaging" in chat
check("the list shows the chat app, and the switch can be tapped", switch_chat())
sh("input keyevent 4"); time.sleep(1)
for _ in range(4):
    swipe(up=False)
check("the report names the change", any("Messages (allowed)" in t for t in [texts()] + [(swipe(), texts())[1] for _ in range(4)]), texts())
sh("input keyevent 4"); time.sleep(1); top()
tap("Test mode (car standing)"); open_app(chat); time.sleep(7)
check("allowed by hand: no warning", "Put the phone away" not in sh("dumpsys notification --noredact"))
switch_chat(); sh("input keyevent 4"); time.sleep(1); sh("input keyevent 4"); time.sleep(1)
open_app(chat); time.sleep(7); shot("15_warning_again")
check("switched back: the warning is there again", "Put the phone away" in sh("dumpsys notification --noredact"))
open_app(APP); time.sleep(3); top(); tap("Test mode is ON: tap to end it"); time.sleep(1)

print("-- locked phone")
sh("svc power stayon false; input keyevent 223"); time.sleep(60)
check("still running after a minute with the screen off", alive())
sh("input keyevent 224; input keyevent 82"); time.sleep(2)

print("-- permission taken back (Android ends the app then)")
sh("pm revoke %s android.permission.BLUETOOTH_CONNECT" % APP); time.sleep(4)
open_app(APP); time.sleep(5); shot("12_permission_removed")
check("it opens again and explains", "SMART FLEET" in texts(), texts())
sh("pm grant %s android.permission.BLUETOOTH_CONNECT" % APP)
check("the drive is still in the log", "drive\t" in log(), log())

crash = adb("logcat", "-d", "-b", "crash").decode("utf-8", "ignore")
parts = crash.split("FATAL EXCEPTION")
mine = [part for part in parts if APP in part and "DeadSystemException" not in part]
check("no crash", not mine, "".join(mine)[:3000])
check("Android itself did not restart", system == sh("pidof system_server").strip(),
      "".join(p for p in parts if "SYSTEM PROCESS" in p)[:3000] + "\n".join(
          line for line in adb("logcat", "-d").decode("utf-8", "ignore").splitlines()
          if re.search("watchdog|Killing system|lowmemorykiller|DeadObject", line, re.I))[:5000])
with open("shots/log.txt", "w") as f:
    f.write(log() + "\n\n" + adb("logcat", "-d", "SmartFleet:V", "AndroidRuntime:E", "Watchdog:V", "ActivityManager:W", "*:S").decode("utf-8", "ignore"))
print("\nALL OK" if not failed else "\nFAILED: " + "; ".join(failed))
sys.exit(1 if failed else 0)
