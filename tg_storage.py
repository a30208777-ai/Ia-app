#!/usr/bin/env python3
"""Telegram como armazenamento: divide o arquivo em partes de 1 GB e envia p/ "Mensagens Salvas".

Uso:
  export TG_API_ID=123 TG_API_HASH=abc   # de https://my.telegram.org
  python tg_storage.py up   arquivo.zip
  python tg_storage.py ls
  python tg_storage.py down arquivo.zip [destino]
  python tg_storage.py rm   arquivo.zip

Requer: pip install telethon. Precisa de ~1 GB livre em disco (parte temporária).
Usa conta de usuário (MTProto): o Bot API não aceita arquivos > 50 MB.
"""
import asyncio, os, sys, tempfile
from telethon import TelegramClient

PART = 1024**3  # shortcut: limite do Telegram é 2 GB (4 GB Premium); 1 GB é o pedido
client = TelegramClient("tgstore", int(os.environ["TG_API_ID"]), os.environ["TG_API_HASH"])


def tag(name, i, n):
    return f"{name}|{i}|{n}"


def parse(caption):
    try:
        name, i, n = (caption or "").rsplit("|", 2)
        return name, int(i), int(n)
    except ValueError:
        return None


async def find(name=None):
    """{nome: {indice: mensagem}} e total de partes esperado por nome."""
    files, totals = {}, {}
    async for m in client.iter_messages("me", search=name or None):
        p = m.document and parse(m.message)
        if p and (name is None or p[0] == name):
            files.setdefault(p[0], {})[p[1]] = m
            totals[p[0]] = p[2]
    return files, totals


async def up(path):
    name, size = os.path.basename(path), os.path.getsize(path)
    n = max(1, -(-size // PART))
    files, _ = await find(name)
    if name in files:
        sys.exit(f"'{name}' já existe; rode 'rm' antes.")
    with open(path, "rb") as f:
        for i in range(1, n + 1):
            with tempfile.NamedTemporaryFile(suffix=".part") as t:
                left = PART
                while left and (b := f.read(min(left, 64 << 20))):
                    t.write(b)
                    left -= len(b)
                t.flush()
                await client.send_file("me", t.name, caption=tag(name, i, n), force_document=True,
                                       progress_callback=lambda a, b, i=i: print(f"\rparte {i}/{n}: {a*100//b}%", end=""))
                print()


async def down(name, dest):
    files, totals = await find(name)
    if name not in files:
        sys.exit("não encontrado")
    n = totals[name]
    if sorted(files[name]) != list(range(1, n + 1)):
        sys.exit(f"faltam partes ({len(files[name])}/{n})")
    with open(dest, "wb") as out:
        for i in range(1, n + 1):
            with tempfile.NamedTemporaryFile(suffix=".part") as t:
                await client.download_media(files[name][i], file=t.name)
                t.seek(0)
                while b := t.read(64 << 20):
                    out.write(b)
            print(f"parte {i}/{n} ok")


async def main(a):
    cmd = a[0] if a else ""
    async with client:
        if cmd == "up" and len(a) == 2:
            await up(a[1])
        elif cmd == "ls":
            files, totals = await find()
            for k, v in sorted(files.items()):
                print(f"{k}  ({len(v)}/{totals[k]} partes)")
        elif cmd == "down" and len(a) in (2, 3):
            await down(a[1], a[2] if len(a) == 3 else a[1])
        elif cmd == "rm" and len(a) == 2:
            files, _ = await find(a[1])
            await client.delete_messages("me", [m.id for m in files.get(a[1], {}).values()])
        else:
            sys.exit(__doc__)


if __name__ == "__main__":
    asyncio.run(main(sys.argv[1:]))
