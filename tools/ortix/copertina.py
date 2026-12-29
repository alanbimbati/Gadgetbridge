#!/usr/bin/env python3
"""Copertina 1280x720 per il canale. Uso: copertina.py versione schermata1.png schermata2.png uscita.png"""
import base64, pathlib, subprocess, sys, tempfile
v, a, b, uscita = sys.argv[1:]
qui = pathlib.Path(__file__).parent
d = lambda p: "data:image/png;base64," + base64.b64encode(pathlib.Path(p).read_bytes()).decode()
html = f"""<meta charset=utf-8><style>
*{{box-sizing:border-box;margin:0}}body{{width:1280px;height:720px;overflow:hidden;font-family:Montserrat;color:#fff;background:radial-gradient(circle at 78% 12%,#24401c 0,#1b2618 38%,#18181b 75%)}}
.s{{position:absolute;left:72px;top:90px;width:600px}}.i{{width:172px;border-radius:38px;border:2px solid #2c2f2b;display:block}}
h1{{font-size:62px;font-weight:800;color:#a3ec82;margin:34px 0 18px;letter-spacing:-1px;white-space:nowrap}}h2{{font-size:33px;font-weight:700;line-height:1.28}}
.p{{margin-top:26px;display:flex;flex-wrap:wrap;gap:10px}}.p span{{background:#2b5a22;color:#d8f7c8;font-weight:700;font-size:20px;padding:9px 18px;border-radius:22px}}
.f{{position:absolute;left:72px;bottom:34px;font-weight:700;font-size:18px;letter-spacing:1.5px;color:#9fb097}}
.t{{position:absolute;border:8px solid #000;border-radius:36px;overflow:hidden;width:290px;height:612px;box-shadow:0 18px 40px #0009;background:#000}}.t img{{width:100%;display:block}}
</style><div class=s><img class=i src="{d(qui / 'loghi/smartwatch/icona-512.png')}"><h1>Ortix Smartwatch</h1><h2>I dati del tuo orologio,<br>sui tuoi dispositivi</h2>
<div class=p><span>Passi, battito, sonno</span><span>Syncthing</span><span>Niente cloud</span></div></div>
<div class=f>LE MIE APP · ANDROID · V{v.upper()}</div>
<div class=t style="left:968px;top:80px;transform:rotate(6deg)"><img src="{d(b)}"></div><div class=t style="left:692px;top:38px"><img src="{d(a)}"></div>"""
with tempfile.TemporaryDirectory() as t:
    p = pathlib.Path(t, "c.html"); p.write_text(html)
    subprocess.run(["google-chrome", "--headless=new", f"--user-data-dir={t}/p", "--hide-scrollbars", "--window-size=1280,720", "--allow-file-access-from-files", f"--screenshot={pathlib.Path(uscita).resolve()}", p.as_uri()], check=True, capture_output=True, timeout=60)
