#!/usr/bin/env python3
"""Riscrive «Gadgetbridge» in «Ortix Smartwatch» nei testi del sapore astro, in tutte le lingue.

Uso, dalla radice del progetto e dopo ogni unione con Gadgetbridge:  python3 tools/ortix/nomi.py
Legge app/src/main/res/values*/strings.xml, scrive app/src/astro/res/values*/ortix_nomi.xml.
"""
import re, sys
from pathlib import Path

MAIN, ASTRO = Path("app/src/main/res"), Path("app/src/astro/res")
# Testi che parlano del progetto originale, dei suoi autori o dei suoi servizi: il nome resta.
RESTANO = {"miband_firmware_suggest_whitelist", "open_fw_installer_info_text", "pref_title_weather_summary",
           "internet_helper_permission_summary", "homepage_url", "codeberg_url", "fdroid_url", "first_start_open_source_text"}
ALTRI_SAPORI = re.compile(r"_(banglejs|main)_|_(generic)$")
# In app/src/astro/res/values*/ortix.xml, scritti a mano.
STRINGA = re.compile(r'<(string|plurals|string-array)\s+([^>]*?)>(.*?)</\1>', re.S)
NOME = re.compile(r"(?:(?<=\\n)|(?<![A-Za-z0-9_./@]))gadget[ -]?bridge(?![_/]|\.[a-z])", re.I)

def main():
    tot = 0
    for f in sorted(MAIN.glob("values*/*.xml")):
        if f.name != "strings.xml": continue
        testo, righe = re.sub(r"<!--.*?-->", "", f.read_text(), flags=re.S), []
        for tag, attr, corpo in STRINGA.findall(testo):
            nome = re.search(r'name\s*=\s*["\']([^"\']+)', attr)[1]
            if nome in RESTANO or ALTRI_SAPORI.search(nome) or not NOME.search(corpo): continue
            if 'translatable="false"' in attr: continue
            righe.append(f"    <{tag} {attr}>{NOME.sub('Ortix Smartwatch', corpo)}</{tag}>")
        d = ASTRO / f.parent.name / "ortix_nomi.xml"
        if righe:
            d.parent.mkdir(parents=True, exist_ok=True)
            d.write_text('<?xml version="1.0" encoding="utf-8"?>\n<!-- Generato da tools/ortix/nomi.py: non modificare a mano. -->\n'
                         '<resources xmlns:tools="http://schemas.android.com/tools" xmlns:xliff="urn:oasis:names:tc:xliff:document:1.2">\n' + "\n".join(righe) + "\n</resources>\n")
        elif d.exists(): d.unlink()
        tot += len(righe)
    print(f"{tot} testi riscritti")

if __name__ == "__main__": sys.exit(main())
