#!/usr/bin/env python3
"""PNG del sapore astro: icona per Android 7, intestazione del menu, notifiche, avvio. Dopo genera.py."""
import re, io
from pathlib import Path
import cairosvg
from PIL import Image, ImageDraw
import genera as g

RES = g.QUI.parents[2] / "app/src/astro/res"
forme, mono = g.orologio() + g.GERMOGLIO, g.dati(g.unisci(g.orologio() + g.GERMOGLIO_MONO))
DPI = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}

def salva(im, p): p.parent.mkdir(parents=True, exist_ok=True); im.save(p, optimize=True)

def notifica(lato, spento):
    k = lato * 8
    s = f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="24 22.5 60 60"><path d="{mono}" fill="#fff"/></svg>'
    im = Image.open(io.BytesIO(cairosvg.svg2png(bytestring=s.encode(), output_width=k, output_height=k))).convert("RGBA")
    if spento:      # barra diagonale con margine vuoto
        for sp, c in ((.2, (0, 0, 0, 0)), (.075, (255, 255, 255, 255))):
            ImageDraw.Draw(im).line((k*.08, k*.92, k*.92, k*.08), fill=c, width=int(k*sp))
    return im.resize((lato, lato), Image.LANCZOS)

for d, f in DPI.items():
    salva(g.carica(forme, int(48*f), "quadrato"), RES / f"mipmap-{d}/ic_launcher.png")
    salva(g.carica(forme, int(48*f), "cerchio"), RES / f"mipmap-{d}/ic_launcher_round.png")
    if d == "xxxhdpi": continue
    salva(g.carica(forme, int(72*f), "quadrato"), RES / f"drawable-{d}/ic_launcher.png")
    salva(notifica(int(24*f), False), RES / f"drawable-{d}/ic_notification.png")
    salva(notifica(int(24*f), True), RES / f"drawable-{d}/ic_notification_disconnected.png")
g.scrivi(RES / "drawable/splash_icon.xml", g.vd(g.vd_forme(forme), "Avvio e benvenuto"))
sfondo = g.vd(f'    <path android:pathData="{mono}" android:fillColor="#FF6FCB55" />', "Sfondo delle pagine vuote")
g.scrivi(RES / "drawable/gadgetbridge_img.xml", sfondo.replace('width="108dp" android:height="108dp"', 'width="260dp" android:height="260dp"'))
