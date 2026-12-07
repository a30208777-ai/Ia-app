#!/usr/bin/env python3
"""Limpador de dados: acha (e apaga) arquivos inúteis. Padrão = só lista (simulação).
Uso: python limpador.py [PASTA] [--apagar] [--dias N] [--incluir-node-modules]
"""
import argparse, os, shutil, sys, tempfile, time

JUNK_EXT = {".tmp", ".temp", ".bak", ".old", ".swp", ".swo", ".log", ".crdownload", ".part", ".pyc"}
JUNK_NAME = {".ds_store", "thumbs.db", "desktop.ini", ".nomedia_tmp"}
JUNK_DIR = {"__pycache__", ".cache", ".thumbnails", ".pytest_cache", ".gradle_tmp", "lost+found"}


def achar(raiz, dias, node_modules):
    """Gera (caminho, tamanho) do que é lixo. Não segue symlinks."""
    limite = time.time() - dias * 86400
    dirs_lixo = JUNK_DIR | ({"node_modules"} if node_modules else set())
    for atual, subs, arqs in os.walk(raiz):
        for d in list(subs):
            p = os.path.join(atual, d)
            if os.path.islink(p):
                subs.remove(d)
            elif d in dirs_lixo:
                subs.remove(d)
                yield p, tamanho_dir(p)
        for a in arqs:
            p = os.path.join(atual, a)
            try:
                st = os.lstat(p)
            except OSError:
                continue
            ext = os.path.splitext(a)[1].lower()
            velho = st.st_mtime < limite
            if a.lower() in JUNK_NAME or (ext in JUNK_EXT and velho) or (st.st_size == 0 and velho):
                yield p, st.st_size


def tamanho_dir(p):
    return sum(os.lstat(os.path.join(a, f)).st_size for a, _, fs in os.walk(p) for f in fs
               if os.path.lexists(os.path.join(a, f)))


def fmt(n):
    for u in "B KB MB GB".split():
        if n < 1024 or u == "GB":
            return f"{n:.1f} {u}"
        n /= 1024


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("pasta", nargs="?", default=".")
    ap.add_argument("--apagar", action="store_true", help="apaga de verdade (sem isso só lista)")
    ap.add_argument("--dias", type=int, default=7, help="só mexe em .log/.bak/vazios mais velhos que N dias")
    ap.add_argument("--incluir-node-modules", action="store_true")
    a = ap.parse_args(argv)
    raiz = os.path.realpath(a.pasta)
    if raiz in ("/", os.path.expanduser("~")):
        sys.exit("Recuso limpar a raiz ou a HOME inteira; escolha uma subpasta.")
    total = n = 0
    for p, t in achar(raiz, a.dias, a.incluir_node_modules):
        print(("APAGANDO " if a.apagar else "lixo     ") + f"{fmt(t):>10}  {p}")
        if a.apagar:
            try:
                shutil.rmtree(p) if os.path.isdir(p) else os.remove(p)
            except OSError as e:
                print(f"  falhou: {e}", file=sys.stderr)
                continue
        total += t; n += 1
    print(f"\n{n} itens, {fmt(total)} {'liberados' if a.apagar else 'liberáveis (use --apagar)'}")


def _teste():
    with tempfile.TemporaryDirectory() as d:
        open(f"{d}/ok.txt", "w").write("x")
        open(f"{d}/Thumbs.db", "w").write("x")
        os.makedirs(f"{d}/__pycache__"); open(f"{d}/__pycache__/a.pyc", "w").write("x")
        old = time.time() - 30 * 86400
        open(f"{d}/velho.log", "w").write("x"); os.utime(f"{d}/velho.log", (old, old))
        open(f"{d}/novo.log", "w").write("x")
        achados = {os.path.basename(p) for p, _ in achar(d, 7, False)}
        assert achados == {"Thumbs.db", "__pycache__", "velho.log"}, achados
        main([d, "--apagar"])
        assert sorted(os.listdir(d)) == ["novo.log", "ok.txt"]
    print("teste OK")


if __name__ == "__main__":
    _teste() if sys.argv[1:] == ["--teste"] else main()
