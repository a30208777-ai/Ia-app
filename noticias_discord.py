#!/usr/bin/env python3
"""Busca notícias de tecnologia em feeds RSS e posta no Discord.

Quanto mais recente a notícia, mais "urgente" o canal:
  < 6h  -> 🔔┃alertas-tech
  < 24h -> 📢┃alertas-gerais
  < 72h -> 🆕┃novidades-tech
  mais velha que isso é ignorada.
Cada notícia é postada uma única vez (controle em noticias_vistas.json).

Uso:  DISCORD_TOKEN=... python3 noticias_discord.py [--dry] [--once]
Sem dependências além da biblioteca padrão.
"""
import json, os, sys, time, urllib.request, urllib.error
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime

FEEDS = [
    "https://tecnoblog.net/feed/",
    "https://canaltech.com.br/rss/",
    "https://olhardigital.com.br/feed/",
    "https://feeds.arstechnica.com/arstechnica/technology-lab",
]
# (idade máxima em horas, ID do canal)
FAIXAS = [
    (6, "1579800522523942952"),    # 🔔┃alertas-tech
    (24, "1579800587070078976"),   # 📢┃alertas-gerais
    (72, "1579799933559504996"),   # 🆕┃novidades-tech
]
# Cole seu token aqui (entre as aspas). NÃO faça commit/push do arquivo com o token preenchido.
DISCORD_TOKEN = ""
# Só passa notícia cujo título/categoria tenha alguma dessas palavras (tecnologia de verdade).
TEMAS = ("tecnologia", "tech", "software", "hardware", "smartphone", "celular", "iphone", "android", "ios",
         "samsung", "xiaomi", "apple", "google", "microsoft", "meta", "openai", "nvidia", "amd", "intel",
         "chip", "processador", "gpu", "placa de vídeo", "notebook", "pc", "windows", "linux", "app", "aplicativo",
         "inteligência artificial", " ia ", "ia:", "chatgpt", "gemini", "claude", "robô", "cibersegurança",
         "hacker", "vazamento", "malware", "golpe digital", "internet", "wi-fi", "5g", "nuvem", "cloud",
         "programação", "código", "startup", "semicondutor", "tablet", "smartwatch", "console", "playstation",
         "xbox", "nintendo", "games", "gamer", "streaming", "redes sociais", "whatsapp", "instagram", "tiktok",
         "x (twitter)", "starlink", "drone", "eletrônico", "carro elétrico", "bateria", "tela", "câmera")
BLOQUEIO = ("horóscopo", "lua hoje", "fase da lua", "previsão do tempo", "loteria", "mega-sena", "futebol", "receita")
INTERVALO = 15 * 60       # segundos entre buscas
MAX_POR_CICLO = 5         # evita inundar o canal
VISTAS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "noticias_vistas.json")
UA = "DiscordBot (noticias-tech, 1.0)"


def eh_tech(texto):
    t = f" {texto.lower()} "
    return not any(b in t for b in BLOQUEIO) and any(k in t for k in TEMAS)


def canal_para(idade_h):
    for limite, canal in FAIXAS:
        if idade_h < limite:
            return canal
    return None


def buscar(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=20) as r:
        raiz = ET.fromstring(r.read())
    for it in raiz.iter("item"):
        titulo, link, data = (it.findtext(k) for k in ("title", "link", "pubDate"))
        cats = " ".join(c.text or "" for c in it.findall("category"))
        if titulo and link and data and eh_tech(f"{titulo} {cats}"):
            try:
                yield titulo.strip(), link.strip(), parsedate_to_datetime(data)
            except (TypeError, ValueError):
                pass


def postar(token, canal, texto):
    req = urllib.request.Request(
        f"https://discord.com/api/v10/channels/{canal}/messages",
        data=json.dumps({"content": texto}).encode(),
        headers={"Authorization": f"Bot {token}", "Content-Type": "application/json", "User-Agent": UA},
    )
    for _ in range(3):
        try:
            urllib.request.urlopen(req, timeout=20).read()
            return True
        except urllib.error.HTTPError as e:
            if e.code != 429:
                print("erro Discord", e.code, e.read()[:200])
                return False
            time.sleep(float(json.loads(e.read()).get("retry_after", 2)) + 0.5)
    return False


def ciclo(token, dry):
    vistas = set(json.load(open(VISTAS))) if os.path.exists(VISTAS) else set()
    agora = datetime.now(timezone.utc)
    novas = []
    for feed in FEEDS:
        try:
            for titulo, link, data in buscar(feed):
                if link in vistas:
                    continue
                if data.tzinfo is None:
                    data = data.replace(tzinfo=timezone.utc)
                canal = canal_para((agora - data).total_seconds() / 3600)
                if canal:
                    novas.append((data, titulo, link, canal))
        except Exception as e:  # um feed fora do ar não derruba os outros
            print("feed falhou:", feed, e)
    novas.sort(reverse=True)
    for data, titulo, link, canal in novas[:MAX_POR_CICLO]:
        print(("[dry] " if dry else "") + f"{canal} {titulo}")
        if dry or postar(token, canal, f"**{titulo}**\n{link}"):
            vistas.add(link)
            time.sleep(1)
    if not dry:
        json.dump(sorted(vistas), open(VISTAS, "w"))


if __name__ == "__main__":
    # autoteste mínimo da regra de faixas
    assert eh_tech("Xiaomi 18 terá tela nova") and not eh_tech("Lua hoje: fase da Lua")
    assert canal_para(1) == FAIXAS[0][1] and canal_para(10) == FAIXAS[1][1] and canal_para(100) is None
    dry = "--dry" in sys.argv
    token = DISCORD_TOKEN or os.environ.get("DISCORD_TOKEN")
    if not token and not dry:
        sys.exit("Cole o token em DISCORD_TOKEN no topo do arquivo ou defina a variável de ambiente.")
    while True:
        try:
            ciclo(token, dry)
        except Exception as e:  # rede caiu etc.: segue no próximo ciclo em vez de morrer
            print("ciclo falhou:", e)
        if dry or "--once" in sys.argv:
            break
        time.sleep(INTERVALO)
