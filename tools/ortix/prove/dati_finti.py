#!/usr/bin/env python3
"""Riempie un database di Gadgetbridge con dati inventati. Mai usarlo su dati veri.

Uso: dati_finti.py Gadgetbridge.db telefono-a|telefono-b
Il telefono A ha un orologio EF14 finto con 20 giorni. Il telefono B ha lo stesso orologio con 5 giorni in parte
uguali e in parte suoi, un valore diverso apposta, e un secondo orologio.
"""
import math, random, sqlite3, sys, time

db = sqlite3.connect(sys.argv[1]); chi = sys.argv[2]; c = db.cursor()
oggi = int(time.time()) // 86400 * 86400

def metti(tabella, **v):
    for _, nome, tipo, obbligatoria, _, pk in c.execute(f"PRAGMA table_info({tabella})").fetchall():
        if obbligatoria and not pk: v.setdefault(nome, "" if tipo == "TEXT" else 0)
    c.execute(f"INSERT OR REPLACE INTO {tabella} ({','.join(v)}) VALUES ({','.join('?' * len(v))})", list(v.values()))
    return c.lastrowid

utente = c.execute("SELECT _id FROM USER").fetchone()
utente = utente[0] if utente else metti("USER", NAME="Prova", BIRTHDAY=0, GENDER=2)

def orologio(ind, nome, alias):
    d = metti("DEVICE", NAME=nome, MANUFACTURER="Prova", IDENTIFIER=ind, TYPE=0, TYPE_NAME="AK102", MODEL="finto", ALIAS=alias)
    metti("CONTACT", DEVICE_ID=d, USER_ID=utente, CONTACT_ID="c1", NAME="CONTATTO-FINTO", NUMBER="000")
    return d

def giorni(d, da, a, extra=0):
    for g in range(da, a):
        r = random.Random(g)
        for m in range(0, 1440, 5):
            ts = oggi - g * 86400 + m * 60
            if ts > time.time(): break
            ora = m / 60; sveglio = 6 <= ora < 22
            passi = max(0, int(r.gauss(35, 40) * math.sin((ora - 6) / 16 * math.pi))) if sveglio else 0
            metti("AK102_ACTIVITY_SAMPLE", TIMESTAMP=ts, DEVICE_ID=d, USER_ID=utente, STEPS=passi + extra, DISTANCE_CM=passi * 70, ACTIVE_CALORIES=passi // 25,
                  RAW_KIND=0, HEART_RATE=int((72 if sveglio else 54) + r.gauss(0, 5) + passi / 6))
            if m % 60 == 0: metti("GENERIC_SPO2_SAMPLE", TIMESTAMP=ts * 1000, DEVICE_ID=d, USER_ID=utente, SPO2=r.randint(94, 99))
        if g % 3 == 0:
            t = (oggi - g * 86400 + 64800) * 1000
            if t < time.time() * 1000: metti("BASE_ACTIVITY_SUMMARY", NAME=f"Camminata finta {g}", START_TIME=t, END_TIME=t + 2_400_000, ACTIVITY_KIND=16, DEVICE_ID=d, USER_ID=utente)

EF14 = "02:00:00:00:00:01"
if chi == "telefono-a": giorni(orologio(EF14, "EF14 finto", "Orologio di prova"), 0, 20)
else:
    d = orologio(EF14, "EF14 finto", "Orologio di prova"); giorni(d, 18, 23)
    c.execute("UPDATE AK102_ACTIVITY_SAMPLE SET STEPS=4321 WHERE TIMESTAMP=?", (oggi - 18 * 86400 + 43200,))
    giorni(orologio("02:00:00:00:00:02", "Secondo finto", "Secondo orologio"), 3, 5)
db.commit()
for t in ("DEVICE", "AK102_ACTIVITY_SAMPLE", "GENERIC_SPO2_SAMPLE", "BASE_ACTIVITY_SUMMARY"): print(t, c.execute(f"SELECT COUNT(*) FROM {t}").fetchone()[0])
