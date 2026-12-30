#!/usr/bin/env python3
"""Aiuti per le prove nell'emulatore AOSP. Tocca solo l'emulatore indicato da ORTIX_SERIALE."""
import os, re, subprocess, sys, time
import xml.etree.ElementTree as ET

SERIALE = os.environ.get("ORTIX_SERIALE", "emulator-5596"); ADB = os.path.expanduser("~/Android/Sdk/platform-tools/adb")
PKG = "it.astrobridge.app"; NS = "nodomain.freeyourgadget.gadgetbridge"; DB = f"/data/data/{PKG}/databases/Gadgetbridge"
QUI = os.path.dirname(os.path.abspath(__file__)); SCHERMATE = os.environ.get("ORTIX_SCHERMATE") or os.path.join(QUI, "../../../docs/ortix/schermate")

def adb(*a, check=True, timeout=120): return subprocess.run([ADB, "-s", SERIALE, *a], check=check, capture_output=True, text=True, timeout=timeout).stdout
def sh(c, check=True, timeout=120): return adb("shell", c, check=check, timeout=timeout)

def nodi():
    for _ in range(6):
        x = sh("rm -f /data/local/tmp/ui.xml; uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml", check=False)
        if x.startswith("<?xml"):
            return [(n.get("text") or n.get("content-desc"), [int(v) for v in re.findall(r"\d+", n.get("bounds"))], n) for n in ET.fromstring(x).iter("node") if n.get("text") or n.get("content-desc")]
        time.sleep(.5)
    raise RuntimeError("interfaccia non leggibile")
def testi(): return [t for t, _, _ in nodi()]
def tocca(t, intero=True, scorri=False, tenuto=0):
    for _ in range(8 if scorri else 1):
        f = [b for x, b, _ in nodi() if (x == t if intero else t in x)]
        if f:
            x, y = (f[-1][0] + f[-1][2]) // 2, (f[-1][1] + f[-1][3]) // 2
            sh(f"input swipe {x} {y} {x} {y} {tenuto}" if tenuto else f"input tap {x} {y}"); time.sleep(1); return
        if scorri: sh("input swipe 540 1600 540 900 300"); time.sleep(.7)
    raise LookupError(f"«{t}» non c'è: {testi()}")
def aspetta(t, secondi=40):
    fine = time.time() + secondi
    while time.time() < fine:
        if any(t in x for x in testi()): return
        time.sleep(1)
    raise TimeoutError(f"«{t}» non compare: {testi()}")
def foto(nome):
    os.makedirs(SCHERMATE, exist_ok=True)
    with open(os.path.join(SCHERMATE, nome + ".png"), "wb") as f: subprocess.run([ADB, "-s", SERIALE, "exec-out", "screencap", "-p"], stdout=f, check=True, timeout=30)
def ferma(): sh(f"am force-stop {PKG}")
def avvia(): sh(f"am start -W -n {PKG}/{NS}.activities.ControlCenterv2"); time.sleep(4)
def schermata(classe): sh(f"am start -W -n {PKG}/{classe}"); time.sleep(3)
def prendi_db(dove):
    ferma()
    for s in ("", "-wal", "-shm"): subprocess.run([ADB, "-s", SERIALE, "pull", DB + s, dove + s], capture_output=True)
def metti_db(da):
    ferma(); u = sh(f"stat -c %u:%g /data/data/{PKG}").strip()
    adb("push", da, DB); sh(f"rm -f {DB}-wal {DB}-shm {DB}-journal; chown {u} {DB}; chmod 660 {DB}; restorecon {DB}")
def errori(): return sh("logcat -d -b crash", check=False).strip()
