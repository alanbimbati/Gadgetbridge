#!/usr/bin/env python3
"""Prove complete nell'emulatore AOSP, un telefono alla volta e solo con dati finti.

Uso: prova.py FASE VECCHIO.apk NUOVO.apk
  a1   telefono A: versione vecchia con dati, aggiornamento, sincronizzazione, copia, riavvio, schermate
  b    telefono B: dati suoi, unione con la cartella di A, file guasti, ripristino della copia di A
  a2   telefono A: unione con la cartella di B, stato con Syncthing vero (serve ORTIX_ST con cluster.py e scenario.py)
La cartella passa da un telefono all'altro attraverso il computer, come farebbe Syncthing.
"""
import glob, hashlib, os, re, shutil, socket, sqlite3, subprocess, sys, time, traceback
from pathlib import Path
QUI = Path(__file__).resolve().parent; sys.path.insert(0, str(QUI)); sys.dont_write_bytecode = True
import emulatore as e
from emulatore import adb, sh, tocca, aspetta, foto, avvia, schermata, prendi_db, metti_db, ferma, testi, nodi, PKG, NS, SERIALE, ADB

FASE, VECCHIO, NUOVO = sys.argv[1:4]
LAVORO = Path(os.environ.get("ORTIX_PROVE", "/tmp/ortix-sw-prove")); LAVORO.mkdir(exist_ok=True)
CARTELLA, REMOTA = LAVORO / "cartella", "/storage/emulated/0/Documents/Orologio"
PREFS = f"/data/data/{PKG}/shared_prefs"; MAC = "02:00:00:00:00:01"; CHIAVE = "CHIAVEFINTA0123456789abcdef"; PASSWORD = "provafinta123"
SDK = Path.home() / "Android/Sdk"; SYNC = "it.ortix.smartwatch.ui.SincronizzazioneActivity"
esiti = []

def esito(nome, ok, extra=""):
    esiti.append(bool(ok)); print(("OK    " if ok else "NO    ") + nome + (f"  [{extra}]" if extra != "" else ""), flush=True)

def passo(f):
    """Un passo che fallisce lascia le prove e non ferma gli altri."""
    t = time.time(); verifica_mio()
    try: f()
    except Exception:
        esito(f.__name__, False); traceback.print_exc()
        try: subprocess.run(f"{ADB} -s {SERIALE} exec-out screencap -p > {LAVORO}/errore-{FASE}-{f.__name__}.png", shell=True, timeout=30)
        except Exception: pass
    print(f"      {f.__name__}: {time.time() - t:.0f} s", flush=True)

# ---------- emulatore ----------
def verifica_mio():
    """Il seriale dice solo la porta: qui si controlla che dietro ci sia il mio emulatore, non quello di un altro."""
    r = subprocess.run([ADB, "-s", SERIALE, "emu", "avd", "name"], capture_output=True, text=True, timeout=20).stdout.split()
    if not r or r[0] != MIO: raise SystemExit(f"su {SERIALE} c'è {r[:1]}, non {MIO}: mi fermo senza toccarlo")

def accendi(avd):
    global MIO
    MIO = avd; porta = int(SERIALE.split("-")[1])
    for q in (porta, porta + 1):
        with socket.socket() as k:
            if k.connect_ex(("127.0.0.1", q)) == 0: raise SystemExit(f"la porta {q} è già usata da un altro emulatore: non parto")
    d = Path.home() / f".android/avd/{avd}.avd"
    if not d.exists():
        d.mkdir(); (d.parent / f"{avd}.ini").write_text(f"avd.ini.encoding=UTF-8\npath={d}\npath.rel=avd/{avd}.avd\ntarget=android-35\n")
        (d / "config.ini").write_text("AvdId=%s\nPlayStore.enabled=no\nabi.type=x86_64\ndisk.dataPartition.size=3G\nhw.cpu.arch=x86_64\nhw.cpu.ncore=4\nhw.keyboard=yes\nhw.lcd.density=420\nhw.lcd.height=2400\nhw.lcd.width=1080\nhw.ramSize=2048M\nhw.camera.back=none\nhw.camera.front=none\nhw.audioInput=no\nimage.sysdir.1=system-images/android-35/default/x86_64/\ntag.id=default\n" % avd)
    p = subprocess.Popen([str(SDK / "emulator/emulator"), "-avd", avd, "-port", SERIALE.split("-")[1], "-no-window", "-no-audio", "-no-boot-anim", "-no-snapshot", "-gpu", "swiftshader_indirect", "-cores", "4"], stdout=open(LAVORO / "emulatore.log", "w"), stderr=subprocess.STDOUT)
    global emu; emu = p; pronto(); return p

def pronto():
    adb("wait-for-device", timeout=180); fine = time.time() + 240
    while sh("getprop sys.boot_completed", check=False).strip() != "1":
        if time.time() > fine: raise TimeoutError("l'emulatore non si avvia")
        time.sleep(2)
    verifica_mio(); adb("root", check=False); time.sleep(3); adb("wait-for-device"); time.sleep(5)
    sh("settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0; settings put system screen_off_timeout 1800000; input keyevent 82; wm dismiss-keyguard; cmd uimode night no", check=False)

def installa(apk):
    r = subprocess.run([ADB, "-s", SERIALE, "install", "-r", "-g", apk], capture_output=True, text=True, timeout=300); return "Success" in r.stdout, (r.stdout + r.stderr).strip()[-200:]
def codice(): return re.search(r"versionCode=(\d+)", sh(f"dumpsys package {PKG}"))[1]
def italiano(): sh(f"cmd locale set-app-locales {PKG} --user 0 --locales it-IT", check=False)

# ---------- dati ----------
def db_locale(nome): return str(LAVORO / f"{nome}.db")
def righe(f):
    """Tutto il contenuto, con gli orologi per indirizzo e senza i numeri interni."""
    c = sqlite3.connect(f); r = {}
    for (t,) in c.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name<>'android_metadata'").fetchall(): r[t] = sorted(map(repr, c.execute(f'SELECT * FROM "{t}"')))
    return r
def misure(f):
    c = sqlite3.connect(f); q = lambda s: dict(((a, b), v) for a, b, v in c.execute(s))
    return {"passi": q("SELECT d.IDENTIFIER,s.TIMESTAMP,s.STEPS FROM AK102_ACTIVITY_SAMPLE s JOIN DEVICE d ON d._id=s.DEVICE_ID"),
            "ossigeno": q("SELECT d.IDENTIFIER,s.TIMESTAMP,s.SPO2 FROM GENERIC_SPO2_SAMPLE s JOIN DEVICE d ON d._id=s.DEVICE_ID"),
            "allenamenti": q("SELECT d.IDENTIFIER,s.START_TIME,s.NAME FROM BASE_ACTIVITY_SUMMARY s JOIN DEVICE d ON d._id=s.DEVICE_ID")}
def conta(m): return {k: len(v) for k, v in m.items()}
def doppioni(f):
    c = sqlite3.connect(f); return c.execute("SELECT COUNT(*) FROM (SELECT 1 FROM BASE_ACTIVITY_SUMMARY GROUP BY DEVICE_ID,START_TIME HAVING COUNT(*)>1)").fetchone()[0] + c.execute("SELECT COUNT(*) FROM (SELECT 1 FROM DEVICE GROUP BY IDENTIFIER HAVING COUNT(*)>1)").fetchone()[0]

def prepara(chi):
    """Primo avvio, poi dati finti, una chiave finta di abbinamento e niente schermate di benvenuto."""
    avvia(); time.sleep(3); f = db_locale(chi); prendi_db(f)
    c = sqlite3.connect(f); c.execute("PRAGMA wal_checkpoint(TRUNCATE)"); c.execute("PRAGMA journal_mode=DELETE"); c.close()
    print(subprocess.run([sys.executable, str(QUI / "dati_finti.py"), f, chi], capture_output=True, text=True, check=True).stdout.strip())
    metti_db(f); proprietario = sh(f"stat -c %u:%g /data/data/{PKG}").strip()
    p = f"{PREFS}/{PKG}_preferences.xml"; t = sh(f"cat {p}", check=False)
    if "</map>" not in t: t = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n</map>\n"
    t = re.sub(r'\s*<boolean name="first_run"[^>]*/>', "", t).replace("</map>", '<boolean name="first_run" value="false" /><string name="prova_token">TOKENFINTO</string></map>')
    (LAVORO / "p.xml").write_text(t); adb("push", str(LAVORO / "p.xml"), p)
    (LAVORO / "d.xml").write_text(f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map><string name=\"authkey\">{CHIAVE}</string></map>\n"); d = f"{PREFS}/devicesettings_{MAC}.xml"; adb("push", str(LAVORO / "d.xml"), d)
    sh(f"chown {proprietario} '{p}' '{d}'; chmod 660 '{p}' '{d}'; restorecon -R {PREFS}")

def scegli_cartella():
    sh(f"mkdir -p {REMOTA}"); schermata_sync(); tocca("Ho capito, scegli la cartella", scorri=True); time.sleep(3)
    dentro = False
    for _ in range(10):
        t = testi()
        if dentro: tocca(next(x for x in t if x.lower() in ("use this folder", "usa questa cartella"))); time.sleep(1); tocca(next(x for x in testi() if x.lower() in ("allow", "consenti"))); return
        if "Orologio" in t: tocca("Orologio"); dentro = True
        elif "Documents" in t: tocca("Documents")
        else: tocca("Show roots"); tocca([x for x in testi() if "sdk" in x.lower()][-1])
        time.sleep(1.5)
    raise LookupError(f"cartella non scelta: {testi()}")

def schermata_sync(): avvia(); tocca("Sincronizzazione", scorri=True); time.sleep(2)
def in_cima(): sh("input swipe 540 700 540 2200 200; input swipe 540 700 540 2200 200"); time.sleep(1)
def finito(secondi=240):
    fine = time.time() + secondi
    while time.time() < fine:
        t = testi()
        if not any("in corso…" in x or x.startswith(("Controllo di tutti", "Rilettura")) for x in t) and any("Cartella aggiornata" in x for x in t): return
        if any("Non è riuscita" in x for x in t): raise RuntimeError(t)
        time.sleep(2)
    raise TimeoutError(testi())
def messaggio(): return sh(f"cat {PREFS}/ortix_sync.xml")
def campi(): return [b for _, b, n in tutti_i_campi()]
def tutti_i_campi():
    import xml.etree.ElementTree as ET
    x = sh("uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml")
    return [(n.get("text"), [int(v) for v in re.findall(r"\d+", n.get("bounds"))], n) for n in ET.fromstring(x).iter("node") if n.get("class") == "android.widget.EditText"]
def scrivi(i, testo):
    b = campi()[i]; sh(f"input tap {(b[0] + b[2]) // 2} {(b[1] + b[3]) // 2}"); time.sleep(.7); sh(f"input text {testo}"); time.sleep(.5)
def cartella_giu(): shutil.rmtree(CARTELLA, ignore_errors=True); adb("pull", REMOTA, str(CARTELLA), timeout=300)
def cartella_su(): sh(f"rm -rf {REMOTA}/dati {REMOTA}/copie; mkdir -p {REMOTA}"); [adb("push", str(p), REMOTA + "/", timeout=300) for p in CARTELLA.iterdir() if p.is_dir() and not p.name.startswith(".")]
def impronte(): return {str(p.relative_to(CARTELLA)): hashlib.sha256(p.read_bytes()).hexdigest() for p in CARTELLA.rglob("*") if p.is_file()}

# ---------- fasi ----------
def aggiornamento():
    ok, m = installa(VECCHIO); esito("installa la versione di prima", ok, m if not ok else codice()); prepara("telefono-a"); avvia(); foto("prima-aggiornamento"); f = db_locale("a-prima"); prendi_db(f); prima = righe(f)
    ok, m = installa(NUOVO); esito("si installa sopra senza disinstallare", ok, m if not ok else codice()); italiano(); avvia(); aspetta("Orologio di prova"); time.sleep(3)
    foto("oggi-chiaro"); f = db_locale("a-dopo"); prendi_db(f); dopo = righe(f)
    persi = {t: len(set(r) - set(dopo.get(t, []))) for t, r in prima.items() if set(r) - set(dopo.get(t, []))}
    esito("nessuna riga persa nell'aggiornamento", not persi, persi or sum(map(len, dopo.values())))
    esito("la chiave di abbinamento è rimasta", CHIAVE in sh(f"cat '{PREFS}/devicesettings_{MAC}.xml'"))
    esito("sincronizzazione spenta dopo l'aggiornamento", 'name="accesa" value="true"' not in sh(f"cat {PREFS}/ortix_sync.xml", check=False))
def prima_sincronizzazione():
    schermata_sync(); foto("sincronizzazione-spenta"); scegli_cartella(); finito(); in_cima(); foto("sincronizzazione-accesa"); cartella_giu()
    giorni = list(CARTELLA.glob("dati/*/*/*/*.jsonl")); esito("un file al giorno", len(giorni) >= 20, len(giorni))
    tutto = b"".join(p.read_bytes() for p in (CARTELLA / "dati").rglob("*") if p.is_file())
    trovati = [s for s in (CHIAVE, "TOKENFINTO", "CONTATTO-FINTO") if s.encode() in tutto]; esito("nei file aperti né chiavi né token né contatti", not trovati, trovati)
    esito("nessun database nella cartella", b"SQLite format 3" not in tutto); esito("nessun file temporaneo rimasto", not [p for p in CARTELLA.rglob("*") if "tmp" in p.name])
    prima = impronte(); avvia(); schermata_sync(); tocca("Sincronizza ora", scorri=True); finito(); cartella_giu(); esito("un secondo giro non cambia nessun file", impronte() == prima)
def copia_completa():
    schermata_sync(); tocca("Scegli una password", scorri=True); scrivi(0, "corta"); tocca("Usa questa"); esito("password corta rifiutata", any("almeno 10" in x.lower() for x in testi()))
    b = campi()[0]; sh(f"input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}; input keyevent 67 67 67 67 67"); scrivi(0, PASSWORD); scrivi(1, PASSWORD); tocca("Usa questa")
    for _ in range(90):
        time.sleep(2)
        if "ultima_copia" in messaggio(): break
    cartella_giu(); c = list(CARTELLA.glob("copie/*/*.ortixcopia")); esito("copia cifrata scritta", len(c) == 1, [p.stat().st_size for p in c])
    b = c[0].read_bytes(); esito("la copia non è leggibile", CHIAVE.encode() not in b and b[:2] != b"PK"); z = LAVORO / "aperta.zip"; z.unlink(missing_ok=True)
    r = subprocess.run([os.environ.get("ORTIX_PY", sys.executable), str(QUI.parent / "apri_copia.py"), str(c[0]), str(z)], capture_output=True, text=True, env={**os.environ, "ORTIX_PASSWORD": PASSWORD}); import zipfile
    esito("la copia si apre anche senza l'app", z.exists() and "database/Gadgetbridge" in zipfile.ZipFile(z).namelist(), r.stderr[-200:])
    esito("nessuna copia in chiaro rimasta", "zip" not in sh(f"ls -R /data/data/{PKG}/cache/ortix-copie", check=False))
def finestra_chiave():
    """La finestra della chiave di Syncthing si apre e si chiude (su Android 7 i suoi campi facevano cadere l'app)."""
    schermata_sync(); tocca("Inserisci la chiave", scorri=True); aspetta("Chiave API", 15); esito("la finestra della chiave si apre", len(campi()) == 2, len(campi()))
    tocca("Annulla"); time.sleep(1); esito("e si chiude senza arresti", PKG not in e.errori())
def senza_ortix():
    """Contratto 2 senza Ortix installato: l'app lo dice, non offre la sua cartella e il resto va come prima."""
    schermata_sync(); t = set(testi())
    for _ in range(3): sh("input swipe 540 1800 540 900 300"); time.sleep(1); t |= set(testi())
    foto("sincronizzazione-senza-ortix")
    esito("senza Ortix: dice che serve l'app Ortix", "Per tenere questi dati uguali sui tuoi dispositivi serve l'app Ortix." in t, sorted(x for x in t if "Ortix" in x)[:6])
    esito("senza Ortix: nessun tasto di Ortix", not t & {"Usa la cartella di Ortix", "Apri Ortix", "Condividi", "Smetti di condividere"})
    esito("senza Ortix: la lettura da Syncthing resta", "Syncthing" in t)
    esito("senza Ortix: nessun arresto", PKG not in e.errori())
def riavvio():
    adb("reboot"); time.sleep(15); pronto(); senza_aprire(); avvia(); time.sleep(3); esito("dopo il riavvio dati e scelta ci sono", 'name="accesa" value="true"' in messaggio() and any("passi oggi" in x for x in testi()))
    schermata_sync(); tocca("Sincronizza ora", scorri=True); finito(); esito("dopo il riavvio la cartella si scrive ancora", 'name="errore"' not in messaggio())
def numeri(): return re.findall(rf"JOB (?:#|\S+?:)\S+?/(\d+): .*{PKG}/androidx\.work", sh("dumpsys jobscheduler", check=False))
def senza_aprire():
    """Dopo il riavvio, senza aprire l'app: il lavoro periodico deve esserci e, se parte, scrivere."""
    t = time.time(); lavori = []
    while time.time() - t < 150 and not lavori: time.sleep(5); lavori = numeri()
    esito("lavoro periodico ancora previsto dopo il riavvio", lavori, f"dopo {time.time() - t:.0f} s: {lavori}")
    if not lavori: (LAVORO / "lavori.txt").write_text(sh("dumpsys jobscheduler", check=False)); (LAVORO / "avvio.txt").write_text(sh("logcat -d", check=False)); return
    ultima = lambda: re.search(r'name="ultima" value="(\d+)"', messaggio())[1]
    prima = ultima()
    # WorkManager rifiuta un lavoro periodico prima della sua ora: si porta avanti l'orologio dell'emulatore.
    # Se una fase prima ha già portato avanti l'orologio, 7 ore non bastano: si ritenta con due giorni.
    for salto in (25200, 172800):
        sh(f"logcat -c; settings put global auto_time 0; date -s @$(( $(date +%s) + {salto} ))", check=False); time.sleep(3)
        [print("     ", sh(f"cmd jobscheduler run -f {PKG} {n}; cmd jobscheduler run -f -n androidx.work.systemjobscheduler {PKG} {n}", check=False).strip()) for n in numeri()]; t = time.time()
        while time.time() - t < 60 and ultima() == prima: time.sleep(3)
        if ultima() != prima: break
        print(f"      con {salto} s non parte:", sh("logcat -d | grep -m3 'before schedule'", check=False).strip()[-300:])
    esito("il lavoro in sottofondo aggiorna la cartella ad app chiusa", ultima() != prima)
def riavvio_di_nuovo(): adb("reboot"); time.sleep(15); pronto(); senza_aprire()
def schermate():
    for tema, notte in (("chiaro", "no"), ("scuro", "yes")):
        sh(f"cmd uimode night {notte}"); ferma(); avvia(); foto(f"oggi-{tema}"); schermata_sync(); foto(f"sincronizzazione-{tema}"); sh("input swipe 540 1800 540 700 300"); time.sleep(1); foto(f"sincronizzazione-sotto-{tema}")
        sh("input keyevent 4"); time.sleep(1); tocca("Basata su Gadgetbridge, software libero AGPL-3.0", scorri=True); time.sleep(2); foto(f"informazioni-{tema}")
        avvia(); sh("input keyevent 4", check=False); avvia()
        try: tocca("Quadranti", scorri=True); time.sleep(4); foto(f"quadranti-{tema}")
        except LookupError as x: print("quadranti:", str(x)[:200])
    sh("cmd uimode night no; settings put system font_scale 1.5"); ferma(); avvia(); foto("oggi-testo-grande"); sh("settings put system font_scale 1.0")
def fine():
    x = e.errori(); esito("nessun arresto anomalo", PKG not in x, x[:1500] if PKG in x else "")
    l = sh(f"logcat -d | grep -E 'Failed to acquire database|Riepilogo non riuscito|Sincronizzazione non riuscita' | head -5", check=False); esito("nessun blocco del database", not l.strip(), l[:600])

def telefono_b():
    ok, m = installa(NUOVO); esito("installazione da zero", ok, m if not ok else codice()); italiano(); prepara("telefono-b"); avvia(); f = db_locale("b-prima"); prendi_db(f); global B0; B0 = misure(f); cartella_su()
    scegli_cartella(); finito(); in_cima(); foto("unione-secondo-telefono"); f = db_locale("b-unito"); prendi_db(f); u = misure(f); a = misure(db_locale("a-dopo"))
    for k in B0:
        atteso = {**a[k], **B0[k]}; esito(f"unione di {k}: tutto, senza doppioni, vince ciò che c'era", u[k] == atteso, f"{len(a[k])} e {len(B0[k])} danno {len(u[k])}, attesi {len(atteso)}")
    esito("nessun doppione", doppioni(f) == 0); schermata_sync(); tocca("Sincronizza ora", scorri=True); finito(); f2 = db_locale("b-ancora"); prendi_db(f2); esito("rileggere non cambia nulla", misure(f2) == u)
    miei = {p.name for p in CARTELLA.glob("dati/*")}; prima = impronte(); cartella_giu(); esito("la cartella di A non è stata toccata", {k: v for k, v in impronte().items() if k in prima} == prima); esito("B scrive in una cartella sua", len({p.name for p in CARTELLA.glob("dati/*")} - miei) == 1)
def file_guasti():
    """Un file di A tagliato a metà e una copia in conflitto: il primo si salta, la seconda si legge."""
    a = sorted(p for p in CARTELLA.glob("dati/*/*/*/*.jsonl") if p.stat().st_size > 3000)[0]; r = f"{REMOTA}/{a.relative_to(CARTELLA)}"
    (LAVORO / "tagliato").write_bytes(a.read_bytes()[: a.stat().st_size // 2]); adb("push", str(LAVORO / "tagliato"), r); adb("push", str(a), r.replace(".jsonl", ".sync-conflict-20261226-101112-ABCDEFG.jsonl"))
    schermata_sync(); tocca("Sincronizza ora", scorri=True); finito(); m = messaggio(); esito("file tagliato segnalato e non usato", "File incompleti o modificati" in m); foto("file-incompleto")
    f = db_locale("b-guasti"); prendi_db(f); esito("i dati restano quelli", misure(f) == misure(db_locale("b-unito"))); adb("push", str(a), r); sh(f"rm -f {REMOTA}/dati/*/*/*/*sync-conflict*")
def ripristino():
    # Su B una chiave diversa: così si vede se quella di A arriva davvero dalla copia.
    ferma(); d = f"{PREFS}/devicesettings_{MAC}.xml"; sh(f"sed -i 's/{CHIAVE}/CHIAVEDIB/' '{d}'"); esito("prima del ripristino la chiave di A non c'è", CHIAVE not in sh(f"cat '{d}'"))
    schermata_sync(); tocca("Ripristina da una copia", scorri=True); time.sleep(2); tocca("copia-", intero=False); time.sleep(1); scrivi(0, "passwordsbagliata"); tocca("Sostituisci tutto"); time.sleep(8); esito("password sbagliata rifiutata", bool(campi()))
    b = campi()[0]; sh(f"input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}; input keyevent 123 " + "67 " * 40); scrivi(0, PASSWORD); tocca("Sostituisci tutto"); time.sleep(30); foto("ripristino"); print(testi())
    f = db_locale("b-ripristinato"); prendi_db(f); esito("il ripristino riporta i dati di A", misure(f) == misure(db_locale("a-dopo")), conta(misure(f))); esito("e la chiave di abbinamento", CHIAVE in sh(f"cat '{PREFS}/devicesettings_{MAC}.xml'", check=False))
    avvia(); time.sleep(5); esito("l'app riparte dopo il ripristino", any("Orologio di prova" in x for x in testi()))

def ritorno_su_a():
    cartella_su_unita(); schermata_sync(); tocca("Sincronizza ora", scorri=True); finito(); f = db_locale("a-unito"); prendi_db(f); u, a, b = misure(f), misure(db_locale("a-dopo")), misure(db_locale("b-unito"))
    for k in a: esito(f"A riceve {k} da B e tiene i suoi", u[k] == {**b[k], **a[k]}, f"{len(a[k])} diventano {len(u[k])}")
    esito("nessun doppione su A", doppioni(f) == 0); schermata_sync(); in_cima(); foto("unione-primo-telefono")
def cartella_su_unita(): [adb("push", str(p), f"{REMOTA}/dati/", timeout=300) for p in CARTELLA.glob("dati/*")]
def cattura(nome):
    """Dal lato dell'emulatore: screencap di Android esce nero dopo una finestra protetta."""
    d = LAVORO / "console"; shutil.rmtree(d, ignore_errors=True); d.mkdir(); verifica_mio(); adb("emu", "screenrecord", "screenshot", str(d))
    time.sleep(1); shutil.copy(next(d.glob("*.png")), Path(e.SCHERMATE) / f"{nome}.png")
def syncthing_vero():
    st = os.environ.get("ORTIX_ST")
    if not st: print("Syncthing vero: saltato, ORTIX_ST non c'è"); return
    os.environ["ORTIX_PROVE"] = str(LAVORO / "st"); os.environ["ORTIX_SERIALE"] = SERIALE; shutil.rmtree(LAVORO / "st", ignore_errors=True); (LAVORO / "st").mkdir(); sys.path.insert(0, st)
    mio = sys.modules.pop("emulatore"); import scenario, cluster, emulatore as loro; sys.modules["emulatore"] = mio
    assert loro.SERIAL == SERIALE and str(cluster.ROOT) == str(LAVORO / "st")  # mai l'emulatore o le istanze di altri
    tel = loro.Phone(); pc = cluster.Node("pc")
    try:
        sh(f"rm -rf {loro.REMOTE}"); sh("settings put global auto_time 1; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard", check=False); tel.install(); tel.start(); pc.start(); ids = loro.link_all(tel, [pc]); loro.share_with(tel, [pc], "orologio", "Documents/Orologio", ids)
        schermata_sync()
        try: tocca("Dimentica la chiave", scorri=True); tocca("Dimentica"); in_cima()  # rimasta da un giro precedente
        except LookupError: in_cima()
        tocca("Inserisci la chiave", scorri=True); scrivi(0, "chiavesbagliata"); tocca("Collega"); time.sleep(4); esito("chiave sbagliata rifiutata", bool(campi()))
        b = campi()[0]; sh(f"input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}; input keyevent 123 " + "67 " * 40); scrivi(0, cluster.key("telefono")); tocca("Collega"); time.sleep(5)
        tel.scan("orologio"); fine = time.time() + 100
        while time.time() < fine and not any("Aggiornata su" in x for x in testi()): time.sleep(4)
        t = testi(); esito("«Aggiornata su» solo quando Syncthing lo conferma", any("Aggiornata su" in x for x in t), [x for x in t if len(x) < 120][:14]); n = len(list((pc.data / "orologio/dati").rglob("*.jsonl"))); esito("i file sono davvero sul computer", n > 20, n)
        schermata_sync(); aspetta("Aggiornata su", 60); in_cima(); cattura("syncthing-aggiornata")
        stato = lambda: sh("dumpsys power | grep -m1 mWakefulness=; pidof syncthing; dumpsys activity activities | grep -m1 ResumedActivity", check=False).split()
        print("      prima di spegnere:", stato()); tel.stop(); fine = time.time() + 40
        while time.time() < fine and not any("spento" in x.lower() for x in testi()): time.sleep(3)
        t = testi(); print("      dopo:", stato(), [x for x in t if len(x) < 80]); esito("Syncthing spento: non dice più aggiornata", not any("Aggiornata su" in x for x in t) and any("spento" in x.lower() for x in t)); cattura("syncthing-spento")
    finally:
        for n in (tel, pc):
            try: n.stop()
            except Exception as x: print("arresto Syncthing:", x)

FASI = {"a1": ("ortix_smartwatch_a", [aggiornamento, prima_sincronizzazione, senza_ortix, copia_completa, finestra_chiave, riavvio, schermate, fine]), "b": ("ortix_smartwatch_b", [telefono_b, file_guasti, ripristino, fine]), "a2": ("ortix_smartwatch_a", [ritorno_su_a, syncthing_vero, riavvio_di_nuovo, fine])}
if __name__ == "__main__":
    import signal; signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))  # così l'emulatore si spegne anche se la prova viene fermata
    avd, passi = FASI[FASE]; solo = sys.argv[4:]; emu = None
    try:
        emu = accendi(avd); sh("logcat -c; logcat -b crash -c", check=False)
        for f in passi:
            if not solo or f.__name__ in solo: passo(f)
    finally:
        if emu:
            # Solo il processo avviato da qui, mai «emu kill» sulla porta: potrebbe rispondere un altro.
            emu.terminate()
            try: emu.wait(60)
            except subprocess.TimeoutExpired: emu.kill()
        print(f"{sum(esiti)} su {len(esiti)} riuscite"); sys.exit(0 if esiti and all(esiti) else 1)
