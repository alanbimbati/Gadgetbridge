#!/usr/bin/env python3
"""Confronta i formati possibili per i dati sincronizzati. Dati finti: un anno, un campione al minuto.

Per ogni formato: spazio di un anno e byte che Syncthing rimanda in un giorno con un salvataggio
ogni 6 ore (blocchi da 128 KiB, si rimandano solo quelli cambiati).
"""
import csv, hashlib, io, json, os, random, sqlite3, tempfile

GIORNI, INIZIO, BLOCCO = 365, 1766707200, 128 * 1024
COL = ["TIMESTAMP", "STEPS", "DISTANCE_CM", "ACTIVE_CALORIES", "RAW_KIND", "HEART_RATE"]
random.seed(1)
def riga(g, m):
    attivo = 480 < m < 1320 and random.random() < .3
    p = random.randint(5, 120) if attivo else 0
    return [INIZIO + g*86400 + m*60, p, p*70, p//25, 1 if attivo else 0, random.randint(55, 140)]
anno = [[riga(g, m) for m in range(1440)] for g in range(GIORNI)]

def oggetti(rr): return "".join(json.dumps(dict(zip(COL, r)), separators=(",", ":"))+"\n" for r in rr).encode()
def vettori(rr): return (json.dumps({"tabella": "X", "colonne": COL})+"\n"+"".join(json.dumps(r, separators=(",", ":"))+"\n" for r in rr)).encode()
def tab(rr):
    s = io.StringIO(); w = csv.writer(s); w.writerow(COL); w.writerows(rr); return s.getvalue().encode()
def db(rr):
    f = tempfile.mktemp(); c = sqlite3.connect(f)
    c.execute("CREATE TABLE X(TIMESTAMP INTEGER,DEVICE_ID INTEGER,STEPS INTEGER,DISTANCE_CM INTEGER,ACTIVE_CALORIES INTEGER,RAW_KIND INTEGER,HEART_RATE INTEGER,PRIMARY KEY(TIMESTAMP,DEVICE_ID)) WITHOUT ROWID")
    c.executemany("INSERT INTO X VALUES(?,1,?,?,?,?,?)", rr); c.commit(); c.close()
    b = open(f, "rb").read(); os.remove(f); return b
def blocchi(b): return {hashlib.sha256(b[i:i+BLOCCO]).digest(): len(b[i:i+BLOCCO]) for i in range(0, len(b), BLOCCO)}
def nuovi(prima, dopo):
    a = blocchi(prima); return sum(n for h, n in blocchi(dopo).items() if h not in a)
piatto = lambda gg: [r for g in gg for r in g]

print(f"{'formato e periodo':34}{'MB/anno':>9}{'file/anno':>11}{'KB rimandati/giorno':>21}")
for nome, f in (("JSON, un oggetto per riga", oggetti), ("JSON, intestazione e vettori", vettori), ("CSV", tab), ("SQLite", db)):
    for periodo, gg in (("giorno", 1), ("mese", 30), ("anno", 365)):
        if nome == "SQLite" and gg != 365: continue
        pezzi = [anno[i:i+gg] for i in range(0, GIORNI, gg)]
        tot = sum(len(f(piatto(p))) for p in pezzi)
        base = piatto(anno[GIORNI-gg:GIORNI-1]) if gg > 1 else []
        prima, inviati = f(base), 0
        for q in (360, 720, 1080, 1440):
            dopo = f(base + anno[-1][:q]); inviati += nuovi(prima, dopo); prima = dopo
        print(f"{nome+', '+periodo:34}{tot/1e6:9.1f}{len(pezzi):11}{inviati/1024:21.0f}")
