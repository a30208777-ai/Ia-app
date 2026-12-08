#!/usr/bin/env python3
"""Ping UDP (RakNet) no servidor Bedrock + tela ao vivo no HTML enviando só os blocos que mudaram.
Uso: pip install pillow (Termux: pkg install python-pillow) && python mc_screen.py  -> abra http://localhost:8000
"""
import base64, io, json, os, queue, re, shlex, shutil, socket, struct, subprocess, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from PIL import Image, ImageGrab

HOST = os.environ.get("MC_HOST", "survival-word-2f16f9.bedrock.shulkerboxes.com")
PORT = int(os.environ.get("MC_PORT", "19132"))
USER = os.environ.get("MC_USER", "arthurdev.adm")
# no Termux não há display: captura via adb (precisa de "adb pair" + "adb connect" antes); sobrescreva com MC_CAP
CAP = os.environ.get("MC_CAP") or (
    ("rish -c 'screencap -p'" if shutil.which("rish") else "adb exec-out screencap -p")
    if "com.termux" in os.environ.get("PREFIX", "") else "")
# shell que executa 'input ...' no aparelho (Shizuku/adb); vazio fora do Termux = sem controle
SHELL = (["rish", "-c"] if shutil.which("rish") else ["adb", "shell"]) if "com.termux" in os.environ.get("PREFIX", "") else []
KEYS = {"back": 4, "home": 3, "enter": 66, "del": 67}
BIND = os.environ.get("MC_BIND", "127.0.0.1")  # só local: a página controla o aparelho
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


def input_cmd(d):  # whitelist: nunca repassa texto livre ao shell
    t = d["t"]
    if t == "tap":
        return f"input tap {int(d['x'])} {int(d['y'])}"
    if t == "swipe":
        return f"input swipe {int(d['x'])} {int(d['y'])} {int(d['x2'])} {int(d['y2'])} {min(max(int(d.get('ms', 300)), 50), 3000)}"
    if t == "key":
        return f"input keyevent {KEYS[d['k']]}"
    if t == "text":
        if not re.fullmatch(r"[\w ./:@#,-]{1,100}", d["text"], re.ASCII):
            raise ValueError("texto inválido")
        return "input text " + shlex.quote(d["text"].replace(" ", "%s"))
    raise ValueError("tipo inválido")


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


PAGE = """<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1"><title>Minecraft ao vivo</title>
<body style="margin:0;background:#111;color:#eee;font:14px sans-serif">
<div id=st style="padding:6px">conectando...</div>
<canvas id=c style="width:100%;touch-action:pan-y;display:block"></canvas>
<div style="padding:10px">
<input id=cmd placeholder="texto ou /comando" style="width:60%;padding:8px">
<button onclick="txt(1)">Enviar + Enter</button> <button onclick="txt(0)">Só texto</button><br><br>
<button onclick="key('back')">Voltar</button> <button onclick="key('home')">Home</button>
<button onclick="key('enter')">Enter</button> <button onclick="key('del')">Apagar</button>
<span id=msg style="color:#f66;margin-left:8px"></span></div>
<script>
const U='__USER__',c=document.getElementById('c'),g=c.getContext('2d'),st=document.getElementById('st');
const es=new EventSource('/stream');  // o servidor empurra; o navegador nunca pede frame
es.onmessage=e=>{const m=JSON.parse(e.data);
 if(m.w&&(c.width!=m.w||c.height!=m.h)){c.width=m.w;c.height=m.h}
 (m.tiles||[]).forEach(([x,y,d])=>{const i=new Image();i.onload=()=>g.drawImage(i,x,y);i.src='data:image/jpeg;base64,'+d});
 if(m.srv){const s=m.srv;st.textContent=U+' · '+(s.online?`ONLINE · ${s.motd} · ${s.versao} · ${s.jogadores}`:`OFFLINE · ${s.erro||''}`)}};
const send=d=>fetch('/input',{method:'POST',body:JSON.stringify(d)}).then(r=>r.ok?'':r.text()).then(t=>msg.textContent=t);
const pt=e=>{const r=c.getBoundingClientRect();return[Math.round((e.clientX-r.left)*c.width/r.width),Math.round((e.clientY-r.top)*c.height/r.height)]};
let p0;
c.onpointerdown=e=>{p0=[...pt(e),Date.now()]};
c.onpointerup=e=>{if(!p0)return;const[x,y]=pt(e),[x0,y0,t0]=p0;p0=null;
 Math.hypot(x-x0,y-y0)<15?send({t:'tap',x,y}):send({t:'swipe',x:x0,y:y0,x2:x,y2:y,ms:Date.now()-t0})};
const key=k=>send({t:'key',k});
const txt=async en=>{await send({t:'text',text:cmd.value});if(en)await send({t:'key',k:'enter'});cmd.value=''};
</script>"""


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_POST(self):
        try:
            if self.path != "/input" or not SHELL:
                raise ValueError("controle indisponível (só no Termux)")
            d = json.loads(self.rfile.read(min(int(self.headers.get("Content-Length", 0)), 1024)))
            subprocess.run(SHELL + [input_cmd(d)], timeout=5, check=True, capture_output=True)
            self.send_response(204)
            self.end_headers()
        except (ValueError, KeyError, TypeError, subprocess.SubprocessError) as e:
            body = str(e).encode()
            self.send_response(400)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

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
    assert input_cmd({"t": "text", "text": "/gamemode creative"}) == "input text /gamemode%screative"
    assert input_cmd({"t": "tap", "x": 1.0, "y": 2}) == "input tap 1 2"
    try:
        input_cmd({"t": "text", "text": "a;rm -rf x"})
        raise SystemExit("injeção aceita")
    except ValueError:
        pass
    threading.Thread(target=status_loop, daemon=True).start()
    threading.Thread(target=screen_loop, daemon=True).start()
    print(f"http://localhost:{WEB_PORT}")
    ThreadingHTTPServer((BIND, WEB_PORT), H).serve_forever()
