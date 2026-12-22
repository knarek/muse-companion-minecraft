#!/usr/bin/env python3
"""Command-line client for the Muse Companion bridge.

Usage:
  muse_mc.py status
  muse_mc.py spawn <player>
  muse_mc.py follow <player>
  muse_mc.py stop
  muse_mc.py say <text...>
  muse_mc.py despawn
  muse_mc.py inventory     list items, armor and hands (JSON)
  muse_mc.py equip <slot-or-item>   wear armor/clothing or hold an item
  muse_mc.py unequip <helmet|chest|legs|feet|mainhand|offhand>
  muse_mc.py drop <slot-or-item> [count]
  muse_mc.py chat [--all]   new in-game chat messages (remembers the last
                            id in ~/.muse-mc-chat-state; --all shows the
                            last 100 without filtering)

Configuration (environment variables):
  MUSE_MC_URL    default http://127.0.0.1:25580
  MUSE_MC_TOKEN  token from config/musecompanion.properties on the server
                 (or a ~/.config/muse-mc-token file, or a copy of the
                 server config at ~/.musecompanion.properties)

The bridge only listens on 127.0.0.1, so run this on the server machine
(e.g. over SSH) or through a tunnel:
  ssh -L 25580:127.0.0.1:25580 you@your-server
"""
import json
import os
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path


def token() -> str:
    t = os.environ.get("MUSE_MC_TOKEN", "").strip()
    if t:
        return t
    f = Path.home() / ".config" / "muse-mc-token"
    if f.exists():
        return f.read_text().strip()
    # Copy of the server config (properties file with a token= line), e.g.:
    # sudo install -o "$USER" -m 600 \
    #   /path/to/server/config/musecompanion.properties \
    #   ~/.musecompanion.properties
    p = Path.home() / ".musecompanion.properties"
    if p.exists():
        for line in p.read_text().splitlines():
            line = line.strip()
            if line.startswith("token="):
                return line[len("token="):].strip()
    sys.exit("error: set MUSE_MC_TOKEN, or create ~/.config/muse-mc-token "
             "or ~/.musecompanion.properties")


def call(path: str, body: bytes | None = None) -> str:
    url = os.environ.get("MUSE_MC_URL", "http://127.0.0.1:25580").rstrip("/") + path
    req = urllib.request.Request(url, data=body,
                                 method="POST" if body is not None else "GET")
    req.add_header("X-Muse-Token", token())
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            return resp.read().decode().strip()
    except urllib.error.HTTPError as e:
        return e.read().decode().strip()
    except OSError as e:
        sys.exit(f"error: could not reach the bridge ({e})")


CHAT_STATE = Path.home() / ".muse-mc-chat-state"


def cmd_chat(show_all: bool) -> None:
    since = 0
    if not show_all and CHAT_STATE.exists():
        try:
            since = int(CHAT_STATE.read_text().strip() or 0)
        except ValueError:
            since = 0
    data = json.loads(call(f"/chat?since={since}"))
    for m in data.get("messages", []):
        hora = time.strftime("%H:%M:%S", time.localtime(m["ts"] / 1000))
        print(f"[{m['id']}] {hora} {m['player']}: {m['text']}")
    latest = data.get("latest", since)
    # Server restarted: ids start over from 1; if latest < since, realign.
    CHAT_STATE.write_text(str(latest) + "\n")


def main() -> None:
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    cmd, args = sys.argv[1], sys.argv[2:]
    if cmd == "status":
        print(call("/status"))
    elif cmd in ("spawn", "follow"):
        if not args:
            sys.exit(f"usage: muse_mc.py {cmd} <player>")
        print(call(f"/{cmd}?player={urllib.parse.quote(args[0])}", b""))
    elif cmd == "say":
        if not args:
            sys.exit("usage: muse_mc.py say <text...>")
        print(call("/say", " ".join(args).encode()))
    elif cmd in ("stop", "despawn"):
        print(call(f"/{cmd}", b""))
    elif cmd == "inventory":
        print(call("/inventory"))
    elif cmd == "equip":
        if not args:
            sys.exit("usage: muse_mc.py equip <slot-or-item>")
        print(call(f"/equip?item={urllib.parse.quote(args[0])}", b""))
    elif cmd == "unequip":
        if not args:
            sys.exit("usage: muse_mc.py unequip <part>")
        print(call(f"/unequip?part={urllib.parse.quote(args[0])}", b""))
    elif cmd == "drop":
        if not args:
            sys.exit("usage: muse_mc.py drop <slot-or-item> [count]")
        q = f"/drop?item={urllib.parse.quote(args[0])}"
        if len(args) > 1:
            q += f"&count={urllib.parse.quote(args[1])}"
        print(call(q, b""))
    elif cmd == "chat":
        cmd_chat("--all" in args)
    else:
        sys.exit(f"unknown command: {cmd}\n{__doc__}")


if __name__ == "__main__":
    main()
