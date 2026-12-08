#!/usr/bin/env python3
"""Bot Minecraft Bedrock (UDP/RakNet) -> página HTML que mostra a visão do bot e só recebe o que mudou.
Precisa de: python + pillow, node + `npm i bedrock-protocol prismarine-registry --ignore-scripts` (na mesma pasta).
Uso: python mc_screen.py -> abra http://localhost:8000
"""
import base64, io, json, os, queue, socket, struct, subprocess, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from PIL import Image

HOST = os.environ.get("MC_HOST", "survival-word-2f16f9.bedrock.shulkerboxes.com")
PORT = int(os.environ.get("MC_PORT", "19132"))
USER = os.environ.get("MC_USER", "arthurdev.adm")
BIND = os.environ.get("MC_BIND", "127.0.0.1")  # a página controla o bot: só local por padrão
W, H, TW, TH, WEB_PORT = 320, 180, 32, 36, 8000
HERE = os.path.dirname(os.path.abspath(__file__))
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
clients, cur, srv, logs = [], {}, {"online": False}, []
bot = None


def snapshot():  # chamar com lock
    return json.dumps({"w": W, "h": H, "srv": srv, "log": logs[-20:], "tiles": [[x, y, d] for (x, y), d in cur.items()]})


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


def log(text):
    print(text, flush=True)
    with lock:
        logs.append(text)
        broadcast(json.dumps({"log": [text]}))


def read_exact(f, n):
    b = b""
    while len(b) < n:
        c = f.read(n - len(b))
        if not c:
            raise EOFError
        b += c
    return b


def bot_loop():  # lê frames do bot e manda só os blocos (tiles) que mudaram
    global bot
    env = dict(os.environ, MC_HOST=HOST, MC_PORT=str(PORT), MC_USER=USER, MC_W=str(W), MC_H=str(H))
    try:
        bot = subprocess.Popen(["node", os.path.join(HERE, "mc_bot.js")], cwd=HERE, env=env,
                               stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    except FileNotFoundError:
        return log("node não encontrado: instale com 'pkg install nodejs' (Termux)")
    prev = {}
    try:
        while True:
            t, n = struct.unpack("<BI", read_exact(bot.stdout, 5))
            data = read_exact(bot.stdout, n)
            if t == 1:
                m = json.loads(data)
                log(("[chat] " if m.get("chat") else "") + m["text"])
                continue
            img = Image.frombytes("RGB", (W, H), data)
            changed = []
            for y in range(0, H, TH):
                for x in range(0, W, TW):
                    tile = img.crop((x, y, x + TW, y + TH))
                    b = tile.tobytes()
                    if prev.get((x, y)) != b:
                        prev[(x, y)] = b
                        buf = io.BytesIO()
                        tile.save(buf, "JPEG", quality=86)
                        changed.append([x, y, base64.b64encode(buf.getvalue()).decode()])
            if changed:
                with lock:
                    for x, y, d in changed:
                        cur[(x, y)] = d
                    broadcast(json.dumps({"w": W, "h": H, "tiles": changed}))
    except EOFError:
        log("o bot terminou (veja o erro acima; se faltar módulo: npm i bedrock-protocol prismarine-registry --ignore-scripts)")


def valid_cmd(d):  # whitelist: só estes comandos chegam ao bot
    t = d.get("t")
    if t == "move":
        return d.get("dir") in ("f", "b", "l", "r") and isinstance(d.get("on"), bool)
    if t == "look":
        return all(isinstance(d.get(k), (int, float)) and abs(d[k]) <= 180 for k in ("dyaw", "dpitch"))
    if t == "chat":
        s = d.get("text")
        return isinstance(s, str) and 0 < len(s) <= 200 and s.isprintable()
    return t in ("jump", "click")


PAGE = """<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1"><title>Minecraft bot</title>
<style>
*{box-sizing:border-box}body{margin:0;background:#0d1117;color:#e6edf3;font:15px system-ui,sans-serif}
header{display:flex;gap:10px;align-items:center;flex-wrap:wrap;padding:12px 16px;background:#161b22;border-bottom:1px solid #30363d}
h1{font-size:17px;margin:0;margin-right:auto}.pill{padding:4px 11px;border-radius:99px;background:#21262d;font-size:13px}
#dot{display:inline-block;width:9px;height:9px;border-radius:50%;background:#8b949e;margin-right:6px}#dot.on{background:#3fb950}#dot.off{background:#f85149}
main{max-width:980px;margin:14px auto;padding:0 12px}
#c{width:100%;aspect-ratio:16/9;display:block;background:#000;border-radius:12px;box-shadow:0 8px 30px #0009;touch-action:none;cursor:crosshair}
.panel{display:flex;gap:18px;flex-wrap:wrap;align-items:center;justify-content:center;margin-top:14px;padding:14px;background:#161b22;border:1px solid #30363d;border-radius:12px}
.pad{display:grid;grid-template-columns:repeat(3,58px);grid-template-rows:repeat(3,58px);gap:6px}
button{background:#238636;color:#fff;border:0;border-radius:10px;font-size:15px;padding:10px 14px;cursor:pointer;touch-action:manipulation;user-select:none}
button:active{filter:brightness(1.3);transform:scale(.96)}button.s{background:#30363d}button.k{background:#1f6feb}
.pad button{padding:0;font-size:20px;background:#30363d}.col{display:flex;flex-direction:column;gap:8px}
.row{display:flex;gap:8px;flex-wrap:wrap}.chat{display:flex;gap:8px;width:100%}
input{flex:1;padding:11px;border-radius:10px;border:1px solid #30363d;background:#0d1117;color:#e6edf3;font-size:15px}
#lg{margin:12px 0 0;max-height:150px;overflow:auto;padding:10px 12px;background:#010409;border:1px solid #30363d;border-radius:12px;color:#7ee787;font:12.5px ui-monospace,monospace;white-space:pre-wrap}
small{color:#8b949e}
</style>
<header><h1>⛏ Minecraft Bot</h1><span class=pill id=usr></span><span class=pill><i id=dot></i><span id=st>conectando...</span></span></header>
<main>
<canvas id=c></canvas>
<div class=panel>
 <div class=pad>
  <span></span><button data-k=f>▲</button><span></span>
  <button data-k=l>◀</button><button id=jump class=k>⤒</button><button data-k=r>▶</button>
  <span></span><button data-k=b>▼</button><span></span>
 </div>
 <div class=col>
  <div class=row><button id=click class=k>⛏ Clicar</button><button id=jump2 class=k>Pular</button></div>
  <div class=row><button class=s onclick="look(-25,0)">⟲ Girar</button><button class=s onclick="look(25,0)">Girar ⟳</button>
  <button class=s onclick="look(0,-15)">Olhar ↑</button><button class=s onclick="look(0,15)">Olhar ↓</button></div>
 </div>
 <div class=chat><input id=cmd placeholder="mensagem ou /comando (ex.: /gamemode creative)"><button id=go>Enviar</button></div>
 <small>Teclado: W A S D andar · espaço pular · arraste na imagem para olhar · toque rápido na imagem = clicar</small>
</div>
<pre id=lg></pre>
</main>
<script>
usr.textContent='__USER__';const U='__USER__',c=document.getElementById('c'),g=c.getContext('2d'),st=document.getElementById('st'),lg=document.getElementById('lg');
const es=new EventSource('/stream');  // o servidor empurra; o navegador nunca pede frame
es.onmessage=e=>{const m=JSON.parse(e.data);
 if(m.w&&(c.width!=m.w||c.height!=m.h)){c.width=m.w;c.height=m.h}
 (m.tiles||[]).forEach(([x,y,d])=>{const i=new Image();i.onload=()=>g.drawImage(i,x,y);i.src='data:image/jpeg;base64,'+d});
 if(m.log){lg.textContent+=m.log.join('\\n')+'\\n';lg.scrollTop=lg.scrollHeight}
 if(m.srv){const s=m.srv;dot.className=s.online?'on':'off';st.textContent=(s.online?`${s.motd} · ${s.versao} · ${s.jogadores} jogadores`:`servidor offline · ${s.erro||''}`)}};
const send=d=>fetch('/input',{method:'POST',body:JSON.stringify(d)});
const move=(dir,on)=>send({t:'move',dir,on}), look=(dyaw,dpitch)=>send({t:'look',dyaw,dpitch});
document.querySelectorAll('[data-k]').forEach(b=>{const k=b.dataset.k;
 b.onpointerdown=()=>move(k,true);['pointerup','pointerleave','pointercancel'].forEach(ev=>b.addEventListener(ev,()=>move(k,false)))});
jump.onclick=jump2.onclick=()=>send({t:'jump'});click.onclick=()=>send({t:'click'});
go.onclick=()=>{if(cmd.value){send({t:'chat',text:cmd.value});cmd.value=''}};
cmd.onkeydown=e=>{e.stopPropagation();if(e.key=='Enter')go.onclick()};
const K={w:'f',s:'b',a:'l',d:'r'},down=new Set();
onkeydown=e=>{if(e.key==' '){send({t:'jump'});e.preventDefault()}const k=K[e.key.toLowerCase()];if(k&&!down.has(k)){down.add(k);move(k,true)}};
onkeyup=e=>{const k=K[e.key.toLowerCase()];if(k){down.delete(k);move(k,false)}};
let p0;c.onpointerdown=e=>{p0=[e.clientX,e.clientY,e.clientX,e.clientY]};
c.onpointermove=e=>{if(!p0)return;look((e.clientX-p0[2])*0.4,(e.clientY-p0[3])*0.4);p0[2]=e.clientX;p0[3]=e.clientY};
c.onpointerup=e=>{if(p0&&Math.hypot(e.clientX-p0[0],e.clientY-p0[1])<6)send({t:'click'});p0=null};
</script>"""


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_POST(self):
        try:
            d = json.loads(self.rfile.read(min(int(self.headers.get("Content-Length", 0)), 1024)))
            if self.path != "/input" or not isinstance(d, dict) or not valid_cmd(d) or not bot or bot.poll() is not None:
                raise ValueError("comando recusado")
            bot.stdin.write((json.dumps(d) + "\n").encode())
            bot.stdin.flush()
            self.send_response(204)
            self.end_headers()
        except (ValueError, OSError):
            self.send_response(400)
            self.end_headers()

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
            body = PAGE.replace("__USER__", USER).encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)


if __name__ == "__main__":
    # autoteste: parser do pong e whitelist de comandos
    txt = b"MCPE;Meu Server;712;1.21.50;3;20;123;Mundo;Survival;1;19132;19133"
    pong = b"\x1c" + bytes(16) + MAGIC + struct.pack(">H", len(txt)) + txt
    assert parse_pong(pong) == {"online": True, "motd": "Meu Server", "versao": "1.21.50", "jogadores": "3/20"}
    assert valid_cmd({"t": "move", "dir": "f", "on": True}) and not valid_cmd({"t": "shell", "x": "rm"})
    assert not valid_cmd({"t": "chat", "text": "a\nb"}) and not valid_cmd({"t": "move", "dir": "x", "on": True})
    threading.Thread(target=status_loop, daemon=True).start()
    threading.Thread(target=bot_loop, daemon=True).start()
    print(f"http://localhost:{WEB_PORT}")
    try:
        ThreadingHTTPServer((BIND, WEB_PORT), Handler).serve_forever()
    except KeyboardInterrupt:
        if bot:
            bot.terminate()
