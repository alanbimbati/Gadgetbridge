#!/usr/bin/env python3
"""Colori comuni Ortix (~/Documenti/LeMieApp/stile-ortix/colori.json) nelle risorse del sapore astro, con misura dei contrasti.

Uso: colori.py colori.json
"""
import json, pathlib, sys
c = json.load(open(sys.argv[1])); L, D = c["chiaro"], c["scuro"]
def lum(h):
    v = [int(h[i:i + 2], 16) / 255 for i in (1, 3, 5)]
    v = [x / 12.92 if x <= .03928 else ((x + .055) / 1.055) ** 2.4 for x in v]
    return .2126 * v[0] + .7152 * v[1] + .0722 * v[2]
def contrasto(a, b): a, b = sorted((lum(a), lum(b))); return (b + .05) / (a + .05)
# I gradini delle superfici non sono in colori.json: stanno fra surface e surfaceVariant.
colori = {"primary_light": L["primary"], "primarydark_light": L["primary"], "primary_dark": L["primary"], "primarydark_dark": D["primary"], "accent": L["primary"],
  "subtab_pill_light": L["primaryContainer"], "subtab_pill_dark": D["primaryContainer"], "subtab_pill_on_dark": D["onPrimaryContainer"],
  "primarytext_light": L["onSurface"], "primarytext_dark": D["onSurface"], "window_background_light": L["background"], "window_background_dark": D["background"],
  "surface_container_lowest_light": L["surface"], "surface_container_low_light": "#F3F7EF", "surface_container_light": "#F0F5EC", "surface_container_high_light": "#EDF2E9", "surface_container_highest_light": "#EDF2E9",
  "on_surface_variant_light": L["onSurfaceVariant"], "outline_light": L["outline"], "outline_variant_light": "#C3C9BD",
  "surface_container_lowest_dark": "#0C0C0E", "surface_container_low_dark": D["surface"], "surface_container_dark": "#1F2021", "surface_container_high_dark": D["surfaceVariant"], "surface_container_highest_dark": "#353836",
  "on_surface_variant_dark": D["onSurfaceVariant"], "outline_dark": D["outline"], "outline_variant_dark": "#3A3D3A"}
def stile(n, t):
    v = {"tab_pill": t["primary"], "tab_pill_on": t["onPrimary"], "subtab_pill": t["primaryContainer"], "subtab_pill_on": t["onPrimaryContainer"], "colorSurface": t["surface"],
         "colorSecondary": t["secondary"], "colorOnSecondary": t["onSecondary"], "colorSecondaryContainer": t["secondaryContainer"], "colorOnSecondaryContainer": t["onSecondaryContainer"],
         "colorTertiary": t["secondary"], "colorOnTertiary": t["onSecondary"], "colorTertiaryContainer": t["secondaryContainer"], "colorOnTertiaryContainer": t["onSecondaryContainer"],
         "colorError": t["error"], "colorOnError": t["onError"], "checkmarkColor": t["primary"], "deviceIconPrimary": t["primary"], "deviceIconOnPrimary": t["onPrimary"], "deviceIconLight": t["primary"], "deviceIconDark": t["primary"]}
    return f'    <style name="ThemeOverlay.App.Accent.Green.{n}" parent="">\n' + "".join(f'        <item name="{k}">{x}</item>\n' for k, x in v.items()) + "    </style>\n"
qui = pathlib.Path(__file__).resolve().parents[2] / "app/src/astro/res/values/ortix_colori.xml"
qui.write_text('<?xml version="1.0" encoding="utf-8"?>\n<!-- Generato da tools/ortix/colori.py: non modificare a mano -->\n<resources>\n' + "".join(f'    <color name="{k}">{v}</color>\n' for k, v in colori.items()) + stile("Light", L) + stile("Dark", D) + "</resources>\n")
male = 0
for nome, t, s in (("chiaro", L, "light"), ("scuro", D, "dark")):
    fondi = [t["background"], t["surface"]] + [colori[f"surface_container{x}_{s}"] for x in ("_low", "", "_high", "_highest")]
    prove = [(x, f, 4.5) for x in (t["primary"], t["onSurface"], t["onSurfaceVariant"], t["error"]) for f in fondi] + [(t["outline"], f, 3) for f in fondi[:4]]
    prove += [(t["on" + k[0].upper() + k[1:]], t[k], 4.5) for k in ("primary", "primaryContainer", "secondary", "secondaryContainer", "error")]
    for a, b, m in prove:
        if contrasto(a, b) < m: male += 1; print(f"{nome}: {a} su {b} = {contrasto(a, b):.2f} (serve {m})")
if contrasto("#FFFFFF", colori["accent"]) < 4.5: male += 1; print("widget: bianco su accent")
print("contrasti sotto soglia:", male)
