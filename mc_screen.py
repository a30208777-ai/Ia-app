#!/usr/bin/env python3
"""Ping UDP (RakNet) no servidor Bedrock + tela ao vivo no HTML enviando só os blocos que mudaram.
Uso: pip install pillow (Termux: pkg install python-pillow) && python mc_screen.py  -> abra http://localhost:8000
"""
import base64, io, json, os, queue, shutil, socket, struct, subprocess, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from PIL import Image, ImageGrab

HOST = os.environ.get("MC_HOST", "survival-word-2f16f9.bedrock.shulkerboxes.com")
PORT = int(os.environ.get("MC_PORT", "19132"))
USER = os.environ.get("MC_USER", "arthurdev.adm")
# no Termux não há display: captura via adb (precisa de "adb pair" + "adb connect" antes); sobrescreva com MC_CAP
CAP = os.environ.get("MC_CAP") or (
    ("rish -c 'screencap -p'" if shutil.which("rish") else "adb exec-out screencap -p")
    if "com.termux" in os.environ.get("PREFIX", "") else "")
WEB_PORT, TILE, FPS = 8000, 64, 5
MAGIC = bytes.fromhex("00ffff00fefefefefdfdfdfd12345678")  # RakNet offline message id


def parse_pong(data):
    if data[:1] != b"\x1c" or len(data) < 35:
        return {"online": False, "erro": "resposta inválida"}
    n = struct.unpack(">H", data[33:35])[0]
    f = data[35:35 + n].decode(errors="replace").split(";")
    if len(f) < 6:
        return {"online": False, "erro": "pong incompleto"}
    return {"online": True, "motd": f[1], "versao": f[3], "jogadores": f"{f[4]}/{f[5]}"}


def ping(host=HOST, port=PORT, timeout=3):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(timeout)
    try:
        s.sendto(b"\x01" + struct.pack(">q", int(time.time() * 1000)) + MAGIC + os.urandom(8), (host, port))
        return parse_pong(s.recvfrom(2048)[0])
    except OSError as e:
        return {"online": False, "erro": str(e)}
    finally:
        s.close()


lock = threading.Lock()
clients, cur, size, srv = [], {}, (0, 0), {"online": False}


def snapshot():  # chamar com lock
    return json.dumps({"w": size[0], "h": size[1], "srv": srv, "tiles": [[x, y, d] for (x, y), d in cur.items()]})


def broadcast(msg):  # chamar com lock
    for q in clients:
        try:
            q.put_nowait(msg)
        except queue.Full:  # cliente lento: descarta o atraso e manda o estado completo
            q.queue.clear()
            q.put_nowait(snapshot())


def status_loop():
    global srv
    while True:
        s = ping()
        with lock:
            srv = s
            broadcast(json.dumps({"srv": s}))
        time.sleep(10)


def tile_jpeg(img, x, y):
    buf = io.BytesIO()
    img.crop((x, y, x + TILE, y + TILE)).save(buf, "JPEG", quality=70)
    return base64.b64encode(buf.getvalue()).decode()


def grab():
    if CAP:
        return Image.open(io.BytesIO(subprocess.check_output(CAP, shell=True))).convert("RGB")
    return ImageGrab.grab().convert("RGB")


def screen_loop():
    global size
    prev = {}
    while True:
        t0 = time.time()
        try:
            img = grab()
        except Exception as e:  # não deixa a thread morrer; mostra o motivo e tenta de novo
            print("falha na captura:", e, "(rode: adb devices)")
            time.sleep(3)
            continue
        w, h = img.size
        changed = []
        for y in range(0, h, TILE):
            for x in range(0, w, TILE):
                b = img.crop((x, y, x + TILE, y + TILE)).tobytes()
                if prev.get((x, y)) != b:
                    prev[(x, y)] = b
                    changed.append([x, y, tile_jpeg(img, x, y)])
        if changed or (w, h) != size:
            with lock:
                size = (w, h)
                for x, y, d in changed:
                    cur[(x, y)] = d
                broadcast(json.dumps({"w": w, "h": h, "tiles": changed}))
        time.sleep(max(0, 1 / FPS - (time.time() - t0)))


PAGE = """<!doctype html><meta charset=utf-8><title>Minecraft ao vivo</title>
<body style="margin:0;background:#111;color:#eee;font:14px sans-serif">
<div id=st style="padding:6px">conectando...</div><canvas id=c style="max-width:100%"></canvas>
<script>
const U='__USER__',c=document.getElementById('c'),g=c.getContext('2d'),st=document.getElementById('st');
const es=new EventSource('/stream');  // o servidor empurra; o navegador nunca pede frame
es.onmessage=e=>{const m=JSON.parse(e.data);
 if(m.w&&(c.width!=m.w||c.height!=m.h)){c.width=m.w;c.height=m.h}
 (m.tiles||[]).forEach(([x,y,d])=>{const i=new Image();i.onload=()=>g.drawImage(i,x,y);i.src='data:image/jpeg;base64,'+d});
 if(m.srv){const s=m.srv;st.textContent=U+' · '+(s.online?`ONLINE · ${s.motd} · ${s.versao} · ${s.jogadores}`:`OFFLINE · ${s.erro||''}`)}};
</script>"""


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        if self.path == "/stream":
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Cache-Control", "no-cache")
            self.end_headers()
            q = queue.Queue(maxsize=100)
            with lock:
                q.put(snapshot())
                clients.append(q)
            try:
                while True:
                    try:
                        msg = q.get(timeout=15)
                    except queue.Empty:
                        msg = None
                    self.wfile.write(b": ka\n\n" if msg is None else f"data: {msg}\n\n".encode())
                    self.wfile.flush()
            except OSError:
                pass
            finally:
                with lock:
                    clients.remove(q)
        else:
            body = PAGE.replace('__USER__', USER).encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)


if __name__ == "__main__":
    # autoteste do parser (pong de exemplo)
    txt = b"MCPE;Meu Server;712;1.21.50;3;20;123;Mundo;Survival;1;19132;19133"
    pong = b"\x1c" + bytes(8) + bytes(8) + MAGIC + struct.pack(">H", len(txt)) + txt
    assert parse_pong(pong) == {"online": True, "motd": "Meu Server", "versao": "1.21.50", "jogadores": "3/20"}
    threading.Thread(target=status_loop, daemon=True).start()
    threading.Thread(target=screen_loop, daemon=True).start()
    print(f"http://localhost:{WEB_PORT}")
    ThreadingHTTPServer(("0.0.0.0", WEB_PORT), H).serve_forever()
