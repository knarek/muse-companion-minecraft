#!/usr/bin/env python3
"""Command-line client for the Muse Companion bridge.

Exit codes: 0 ok, 1 the bridge rejected the command (the "error: ..." text is
printed), 2 the bridge is unreachable. So scripts need not parse the text.

Usage:
  muse_mc.py status [--json]  one line (key=value pairs), or JSON with --json
  muse_mc.py spawn <player>
  muse_mc.py follow <player>
  muse_mc.py attack <player|entity-type|nearest-hostile>   (see README: actions)
  muse_mc.py shoot <player|entity-type|nearest-hostile>   draw the bow and fire one arrow
  muse_mc.py use           right click with the item in the main hand (eat, drink, throw)
  muse_mc.py stop
  muse_mc.py say <text...>
  muse_mc.py despawn
  muse_mc.py mine <x> <y> <z>       mine a reachable block
  muse_mc.py place <x> <y> <z> <item>  place from inventory
  muse_mc.py interact|block <x> <y> <z>
  muse_mc.py scan [radius] | scan x y z [radius]  terrain layers
  muse_mc.py look                  what the companion sees
  muse_mc.py container <x> <y> <z>  list a chest or barrel
  muse_mc.py container take|put <x> <y> <z> <slot-or-item> [count]
  muse_mc.py goto <x> <y> <z>  walk to a position
  muse_mc.py stay|sit|stand  position modes
  muse_mc.py inventory     list items, armor and hands (JSON)
  muse_mc.py nearby [category]  tracked entities (JSON)
  muse_mc.py equip <slot-or-item>   wear armor/clothing or hold an item
  muse_mc.py unequip <helmet|chest|legs|feet|mainhand|offhand>
  muse_mc.py drop <slot-or-item> [count]
  muse_mc.py chat [--all]   new in-game chat messages (remembers the last
                            id in ~/.muse-mc-chat-state; --all shows the
                            last 100 without filtering)
  muse_mc.py events [options]  live stream of chat/join/leave/
                            companion_spawn/companion_despawn as JSON lines
                            (one object per line on stdout). Options:
                              --state FILE   remember the cursor (session +
                                             last id) in FILE and resume from
                                             it, across restarts of this
                                             command AND of the server
                              --since N      start after event id N
                              --all          start with the last 200 events
                              --once         wait for events, print the ones
                                             that arrive, exit (needs --state;
                                             built for hooks that run a
                                             script per wake-up)
                              --timeout S    with --once: give up after S
                                             seconds without events (30)
                              --hello        with --once: also print the
                                             hello line (who is online)
                              --heartbeat    print {"type":"ping"} on every
                                             server ping, so a dead pipe (a
                                             dropped ssh session) is noticed
                                             within ~15s
                            Default start is "now" (only new events). The
                            first line of a stream is {"type":"hello",
                            "online":[...], "resync":false, ...}; resync
                            true means the server restarted and the history
                            of the new run is being replayed from its start.
                            --once exit codes: 0 ok (with or without events),
                            2 bridge unreachable.

Configuration (environment variables):
  MUSE_MC_URL    default http://127.0.0.1:25580
  MUSE_MC_TOKEN  token from config/musecompanion.properties on the server
                 (or a ~/.config/muse-mc-token file, or a copy of the
                 server config at ~/.musecompanion.properties)

The bridge only listens on 127.0.0.1, so run this on the server machine
(e.g. over SSH) or through a tunnel:
  ssh -L 25580:127.0.0.1:25580 you@your-server
"""
import http.client
import json
import os
import socket
import sys
import time
import urllib.error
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


EXIT_REJECTED = 1     # the bridge answered "error: ..." (command rejected)
EXIT_UNREACHABLE = 2  # the bridge did not answer at all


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
        print(f"error: could not reach the bridge ({e})", file=sys.stderr)
        raise SystemExit(EXIT_UNREACHABLE)


def show(result: str) -> None:
    """Print the bridge's answer; exit 1 if it was a rejection ("error: ...")."""
    print(result)
    if result.startswith("error"):
        raise SystemExit(EXIT_REJECTED)


CHAT_STATE = Path.home() / ".muse-mc-chat-state"


def cmd_chat(show_all: bool) -> None:
    since = 0
    if not show_all and CHAT_STATE.exists():
        try:
            since = int(CHAT_STATE.read_text().strip() or 0)
        except ValueError:
            since = 0
    raw = call(f"/chat?since={since}")
    if raw.startswith("error"):
        show(raw)  # prints it and exits 1; never parse an error as chat JSON
    data = json.loads(raw)
    for m in data.get("messages", []):
        hora = time.strftime("%H:%M:%S", time.localtime(m["ts"] / 1000))
        print(f"[{m['id']}] {hora} {m['player']}: {m['text']}")
    latest = data.get("latest", since)
    # Server restarted: ids start over from 1; if latest < since, realign.
    CHAT_STATE.write_text(str(latest) + "\n")


def _flag(args: list[str], name: str, default: str | None = None) -> str | None:
    if name in args:
        i = args.index(name)
        if i + 1 >= len(args):
            sys.exit(f"error: {name} needs a value")
        return args[i + 1]
    return default


def _emit(obj: dict) -> None:
    try:
        print(json.dumps(obj, ensure_ascii=False), flush=True)
    except BrokenPipeError:
        # Whoever reads our stdout (ssh, a script) is gone: stop for good
        # instead of reconnecting forever as an orphan.
        try:
            sys.stdout = open(os.devnull, "w")
        except OSError:
            pass
        raise SystemExit(0)


def _load_cursor(path: str | None) -> dict | None:
    if not path:
        return None
    try:
        data = json.loads(Path(path).read_text())
        return {"session": str(data["session"]), "id": int(data["id"])}
    except (OSError, ValueError, KeyError, TypeError):
        return None


def _save_cursor(path: str | None, cursor: dict | None) -> None:
    if not path or not cursor:
        return
    tmp = Path(path + ".tmp")
    tmp.write_text(json.dumps(cursor) + "\n")
    os.replace(tmp, path)


def _sse(resp):
    """Yield (kind, data) per SSE event; ("ping", None) per comment line."""
    kind, data = "", None
    while True:
        raw = resp.readline()
        if not raw:
            return
        line = raw.decode("utf-8").rstrip("\r\n")
        if line.startswith(":"):
            yield "ping", None
        elif line.startswith("event: "):
            kind = line[7:]
        elif line.startswith("data: "):
            data = line[6:]
        elif line == "":
            if data is not None:
                yield (kind or "message"), json.loads(data)
            kind, data = "", None


def cmd_events(args: list[str]) -> None:
    """Follow GET /events (Server-Sent Events), one JSON object per line.

    The cursor is the pair (session, id): ids restart at 1 on every server
    boot, the session tells boots apart, so a restart is detected exactly
    (the server answers hello.resync=true and replays the new run). With
    --state the cursor survives restarts of this command too.
    """
    once = "--once" in args
    state_path = _flag(args, "--state")
    since_arg = _flag(args, "--since")
    timeout = float(_flag(args, "--timeout", "30"))
    if once and not state_path:
        sys.exit("error: --once needs --state FILE (it must remember where it stopped)")

    cursor = _load_cursor(state_path)
    first_run = cursor is None
    base = urllib.parse.urlparse(os.environ.get("MUSE_MC_URL", "http://127.0.0.1:25580"))
    conn_cls = http.client.HTTPSConnection if base.scheme == "https" else http.client.HTTPConnection

    while True:
        if cursor:
            query = {"since": cursor["id"], "session": cursor["session"]}
        elif since_arg is not None:
            query = {"since": since_arg}
        elif "--all" in args:
            query = {"since": 0}
        else:
            query = {"since": "now"}
        path = base.path.rstrip("/") + "/events?" + urllib.parse.urlencode(query)
        deadline = time.monotonic() + timeout
        got_event = False
        conn = conn_cls(base.hostname, base.port, timeout=60)
        try:
            conn.request("GET", path, headers={"X-Muse-Token": token()})
            resp = conn.getresponse()
            if resp.status != 200:
                msg = resp.read().decode(errors="replace").strip()
                if resp.status == 429 and not once:
                    print(f"warning: {msg}; retrying", file=sys.stderr)
                    time.sleep(5)
                    continue
                sys.exit(f"error: {msg}")
            for kind, data in _sse_with_deadline(resp, conn, once, deadline, lambda: got_event):
                if kind == "ping":
                    if "--heartbeat" in args:
                        _emit({"type": "ping"})
                    continue
                if kind == "hello":
                    resync = bool(data.get("resync"))
                    if cursor is None:
                        start = query["since"]
                        cursor = {"session": data["session"],
                                  "id": data["latest"] if start == "now" else int(start)}
                    elif cursor["session"] != data["session"]:
                        cursor = {"session": data["session"], "id": 0}
                    _save_cursor(state_path, cursor)
                    if not once or "--hello" in args or first_run or resync:
                        _emit({**data, "type": "hello"})
                    first_run = False
                    continue
                _emit(data)
                got_event = True
                if cursor is not None:
                    cursor["id"] = max(cursor["id"], data["id"])
                    _save_cursor(state_path, cursor)
        except (OSError, ValueError, http.client.HTTPException) as e:
            if once:
                print(f"error: could not reach the bridge ({e})", file=sys.stderr)
                sys.exit(2)
        finally:
            conn.close()
        if once:
            return
        time.sleep(3)


def _sse_with_deadline(resp, conn, once: bool, deadline: float, got_event):
    """_sse(), but in --once mode stop at the deadline when nothing arrived,
    and shortly after the first event (a replayed backlog arrives as one
    burst; this lets it finish before we exit)."""
    gen = _sse(resp)
    while True:
        if once:
            remaining = 0.5 if got_event() else deadline - time.monotonic()
            if remaining <= 0:
                return
            conn.sock.settimeout(max(remaining, 0.05))
        try:
            item = next(gen)
        except StopIteration:
            return
        except (TimeoutError, socket.timeout):
            if once:
                return
            raise
        yield item


def main() -> None:
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    cmd, args = sys.argv[1], sys.argv[2:]
    if cmd == "status":
        show(call("/status?format=json" if "--json" in args else "/status"))
    elif cmd == "scan":
        if len(args) in (0, 1):
            query = {"radius": args[0]} if args else {}
        elif len(args) in (3, 4):
            query = dict(zip(("x", "y", "z"), args[:3]))
            if len(args) == 4:
                query["radius"] = args[3]
        else:
            sys.exit("usage: muse_mc.py scan [radius] | scan x y z [radius]")
        show(call("/scan?" + urllib.parse.urlencode(query)))
    elif cmd in ("mine", "place", "interact", "block"):
        expected = 4 if cmd == "place" else 3
        if len(args) != expected:
            sys.exit(f"usage: muse_mc.py {cmd} <x> <y> <z>" + (" <item>" if cmd == "place" else ""))
        query = dict(zip(("x", "y", "z"), args[:3]))
        if cmd == "place":
            query["item"] = args[3]
        show(call("/" + cmd + "?" + urllib.parse.urlencode(query), None if cmd == "block" else b""))
    elif cmd == "look":
        show(call("/look"))
    elif cmd == "container":
        if len(args) == 3:
            query = dict(zip(("x", "y", "z"), args))
            show(call("/container?" + urllib.parse.urlencode(query)))
        elif len(args) in (5, 6) and args[0] in ("take", "put"):
            query = dict(zip(("x", "y", "z"), args[1:4]))
            query["slot" if args[0] == "take" else "item"] = args[4]
            if len(args) == 6:
                query["count"] = args[5]
            show(call("/container/" + args[0] + "?" + urllib.parse.urlencode(query), b""))
        else:
            sys.exit("usage: muse_mc.py container [take|put] <x> <y> <z> [slot-or-item] [count]")
    elif cmd == "goto":
        if len(args) != 3:
            sys.exit("usage: muse_mc.py goto <x> <y> <z>")
        query = urllib.parse.urlencode(dict(zip(("x", "y", "z"), args)))
        show(call("/goto?" + query, b""))
    elif cmd in ("stay", "sit", "stand"):
        show(call("/" + cmd, b""))
    elif cmd in ("spawn", "follow"):
        if not args:
            sys.exit(f"usage: muse_mc.py {cmd} <player>")
        show(call(f"/{cmd}?player={urllib.parse.quote(args[0])}", b""))
    elif cmd == "shoot":
        if not args:
            sys.exit("usage: muse_mc.py shoot <player|entity-type|nearest-hostile>")
        show(call(f"/shoot?target={urllib.parse.quote(args[0])}", b""))
    elif cmd == "use":
        show(call("/use", b""))
    elif cmd == "attack":
        if not args:
            sys.exit("usage: muse_mc.py attack <player|entity-type|nearest-hostile>")
        show(call(f"/attack?target={urllib.parse.quote(args[0])}", b""))
    elif cmd == "say":
        if not args:
            sys.exit("usage: muse_mc.py say <text...>")
        show(call("/say", " ".join(args).encode()))
    elif cmd in ("stop", "despawn"):
        show(call(f"/{cmd}", b""))
    elif cmd == "nearby":
        query = "?category=" + urllib.parse.quote(args[0], safe="") if args else ""
        show(call("/nearby" + query))
    elif cmd == "inventory":
        show(call("/inventory"))
    elif cmd == "equip":
        if not args:
            sys.exit("usage: muse_mc.py equip <slot-or-item>")
        show(call(f"/equip?item={urllib.parse.quote(args[0])}", b""))
    elif cmd == "unequip":
        if not args:
            sys.exit("usage: muse_mc.py unequip <part>")
        show(call(f"/unequip?part={urllib.parse.quote(args[0])}", b""))
    elif cmd == "drop":
        if not args:
            sys.exit("usage: muse_mc.py drop <slot-or-item> [count]")
        q = f"/drop?item={urllib.parse.quote(args[0])}"
        if len(args) > 1:
            q += f"&count={urllib.parse.quote(args[1])}"
        show(call(q, b""))
    elif cmd == "chat":
        cmd_chat("--all" in args)
    elif cmd == "events":
        try:
            cmd_events(args)
        except KeyboardInterrupt:
            pass
    else:
        sys.exit(f"unknown command: {cmd}\n{__doc__}")


if __name__ == "__main__":
    main()
