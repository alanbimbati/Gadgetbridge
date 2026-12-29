#!/usr/bin/env python3
"""Apre una copia completa di Ortix Smartwatch senza l'app. Ne esce lo zip di Gadgetbridge, in chiaro.

Serve: pip install cryptography
Uso:   python3 apri_copia.py copia-2026-12-26.ortixcopia uscita.zip      (chiede la password)
"""
import getpass, hashlib, hmac, os, struct, sys
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

def apri(password, da, a):
    testa = da.read(60)
    if len(testa) < 60 or testa[:8] != b"ORTIXC1\n": sys.exit("Non è una copia di Ortix Smartwatch.")
    giri, = struct.unpack(">I", testa[8:12])
    k = hashlib.pbkdf2_hmac("sha256", password.encode(), testa[12:28], giri)
    c = AESGCM(hmac.new(k, b"ortix-copia" + testa[28:60], "sha256").digest())
    ora, i = da.read((1 << 20) + 16), 0
    while True:
        dopo = da.read((1 << 20) + 16)
        a.write(c.decrypt(struct.pack(">QI", i, 0 if dopo else 1), ora, testa))
        if not dopo: return
        ora, i = dopo, i + 1

if __name__ == "__main__":
    if len(sys.argv) != 3: sys.exit(__doc__)
    if os.path.exists(sys.argv[2]): sys.exit("Il file di uscita esiste già.")
    temp = sys.argv[2] + ".parziale"
    try:
        with open(sys.argv[1], "rb") as da, open(temp, "wb") as a:
            apri(os.environ.get("ORTIX_PASSWORD") or getpass.getpass("Password: "), da, a)
        os.rename(temp, sys.argv[2])
    except Exception as e:
        os.path.exists(temp) and os.unlink(temp)
        sys.exit(f"Password sbagliata o copia danneggiata ({type(e).__name__}).")
