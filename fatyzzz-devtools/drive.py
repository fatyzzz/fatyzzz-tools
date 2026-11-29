#!/usr/bin/env python3
"""Send one command to the running Bitwig through fatyzzz-devtools and wait for its result.

  drive.py [--timeout S] [--dir D] <op> [key=value ...]
  drive.py agent <cmd> [key=value ...]      Bitwig's agent-debug command <cmd>, e.g. agent invoke id=save
  drive.py --enable | --disable             create / remove <dir>/enabled
  drive.py --selftest                       offline check of argument parsing and result matching

Values are JSON when they parse (3, true, "x", {...}), plain text otherwise.
Prints the result line (JSON) and exits 0 on ok, 1 on an error reply, 2 on timeout or when the channel is off.
"""
import json, os, sys, time, uuid

DIR = "/tmp/fatyzzz-dev"


def value(v):
    try:
        return json.loads(v)
    except ValueError:
        return v


def build(argv):
    """argv after the options -> command dict (without id)."""
    if not argv:
        raise SystemExit(__doc__)
    op, rest = argv[0], argv[1:]
    if op == "agent":
        if not rest:
            raise SystemExit("agent needs a command name, e.g. agent invoke id=save")
        cmd, rest = rest[0], rest[1:]
    kv = {}
    for a in rest:
        k, sep, v = a.partition("=")
        if not sep:
            raise SystemExit("expected key=value, got " + a)
        kv[k] = value(v)
    return {"op": "agent", "args": {"cmd": cmd, "args": kv}} if op == "agent" else {"op": op, "args": kv}


def find(lines, cid):
    for line in lines:
        try:
            r = json.loads(line)
        except ValueError:
            continue
        if isinstance(r, dict) and r.get("id") == cid:
            return r
    return None


def send(cmd, d=DIR, timeout=30.0):
    """Append cmd with a fresh id, return its result dict, or None on timeout."""
    out = os.path.join(d, "out.jsonl")
    start = os.path.getsize(out) if os.path.exists(out) else 0
    cmd = dict(cmd, id=uuid.uuid4().hex[:12])
    with open(os.path.join(d, "cmd.jsonl"), "a") as f:
        f.write(json.dumps(cmd) + "\n")
    end = time.time() + timeout
    while time.time() < end:
        if os.path.exists(out) and os.path.getsize(out) > start:
            with open(out) as f:
                f.seek(start)
                r = find(f.read().splitlines(), cmd["id"])
            if r is not None:
                return r
        time.sleep(0.1)
    return None


def selftest():
    assert build(["ping"]) == {"op": "ping", "args": {}}
    assert build(["run_action", "id=save"]) == {"op": "run_action", "args": {"id": "save"}}
    assert build(["list_actions", "filter=bounce"])["args"]["filter"] == "bounce"
    assert build(["agent", "invoke", "id=save"]) == {"op": "agent", "args": {"cmd": "invoke", "args": {"id": "save"}}}
    assert build(["agent", "set", "id=42", "value=true"])["args"]["args"] == {"id": 42, "value": True}
    assert build(["open_project", "path=/a b/c=d.bwproject"])["args"]["path"] == "/a b/c=d.bwproject"
    lines = ['garbage', '{"id":"x","ok":true}', '{"id":"y","ok":false,"error":"E"}']
    assert find(lines, "y")["error"] == "E" and find(lines, "z") is None
    print("DRIVE_SELFTEST_OK")


def main():
    a = sys.argv[1:]
    d, timeout = DIR, 30.0
    while a and a[0].startswith("--"):
        o = a.pop(0)
        if o == "--selftest":
            return selftest()
        if o == "--timeout":
            timeout = float(a.pop(0))
        elif o == "--dir":
            d = a.pop(0)
        elif o == "--enable":
            os.makedirs(d, mode=0o700, exist_ok=True)
            open(os.path.join(d, "enabled"), "a").close()
            return print("enabled " + d)
        elif o == "--disable":
            p = os.path.join(d, "enabled")
            if os.path.exists(p):
                os.remove(p)
            return print("disabled " + d)
        else:
            raise SystemExit("unknown option " + o)
    if not os.path.exists(os.path.join(d, "enabled")):
        print("devtools is off: run drive.py --enable, then wait a second", file=sys.stderr)
        sys.exit(2)
    r = send(build(a), d, timeout)
    if r is None:
        print(json.dumps({"ok": False, "error": "timeout after %ss - is Bitwig running with fatyzzz-devtools?" % timeout}))
        sys.exit(2)
    print(json.dumps(r, indent=1))
    sys.exit(0 if r.get("ok") else 1)


if __name__ == "__main__":
    main()
