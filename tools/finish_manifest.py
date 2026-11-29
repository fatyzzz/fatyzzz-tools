#!/usr/bin/env python3
"""Write the finished mod.json from a source mod.json and the mod kit's hooks.json.

Follows the Patchbay mod kit guide (docs/sdk/building.md in the Patchbay install), "The finished mod.json".
Usage: finish_manifest.py <source mod.json> <hooks.json> <out mod.json>
       finish_manifest.py --selftest
"""
import json
import re
import sys


def _base_id(t):
    if t.get("kind") == "class":
        raw = t["class"]
    else:
        raw = f'{t["owner"]}.{t["name"]}'
    raw = raw.replace("/", ".").replace("$", "_")
    return re.sub(r"[^A-Za-z0-9_.\-]", "", raw)


def _target_id(targets, t):
    for tid, existing in targets.items():
        if existing == t:
            return tid
    base = _base_id(t)
    tid, n = base, 2
    while tid in targets:
        tid, n = f"{base}-{n}", n + 1
    targets[tid] = t
    return tid


def _descriptor_classes(desc):
    # shortcut: treats every non-JDK class in the descriptor as a Bitwig class; fine for kit output.
    return [c for c in re.findall(r"L([^;]+);", desc) if not c.startswith(("java/", "javax/", "jdk/", "sun/"))]


def finish(src, hk):
    # a finished mod.json can be finished again: what an earlier run generated is dropped and made anew
    out = {k: v for k, v in src.items() if k not in ("targets", "hooks", "helper", "fields", "opens")}
    targets = out.setdefault("targets", {})
    hooks = out.setdefault("hooks", [])

    for h in hk.get("hooks", []):
        e = {"id": h["id"], "target": _target_id(targets, h["target"]), "transform": h["transform"]}
        if "returns" in h:
            e["returns"] = h["returns"]
        if "method_from" in h:
            e["method"] = {"from_target": _target_id(targets, h["method_from"])}
            e["body"] = {"template": h["body"]}
        if "match" in h:
            m = h["match"]
            if "target" in m:
                e["match"] = {"opcode": m["opcode"], "target": _target_id(targets, m["target"]), "occurrence": m["occurrence"]}
            else:
                e["match"] = {k: m[k] for k in ("opcode", "owner", "name", "descriptor", "occurrence") if k in m}
        e["bridge"] = h["bridge"]
        hooks.append(e)

    hc = hk.get("hook_classes", [])
    if hc:
        if len(hc) > 1:
            raise SystemExit(f"FINISH_MANIFEST_ERROR more than one hook class: {hc}")
        old = out.get("helper")
        if old and old.get("class") != hc[0]:
            raise SystemExit(f"FINISH_MANIFEST_ERROR mod.json helper.class {old.get('class')} != hook class {hc[0]}")
        out["helper"] = {"jar": "helper.jar", "class": hc[0]}

    fields = []
    prefix = re.sub(r"[^A-Za-z0-9]", "_", out["mod"]["id"]) + "$"
    for f in hk.get("fields", []):
        if not f["name"].startswith(prefix):
            raise SystemExit(f"FINISH_MANIFEST_ERROR field {f['name']} must start with {prefix}")
        owner = _target_id(targets, {"kind": "class", "class": f["owner"]})
        for c in _descriptor_classes(f["descriptor"]):
            _target_id(targets, {"kind": "class", "class": c})
        fields.append({"id": f["id"], "owner": owner, "name": f["name"], "descriptor": f["descriptor"]})
    if fields:
        out.setdefault("fields", []).extend(fields)

    opens = sorted({_target_id(targets, a) for a in hk.get("access", [])})
    if opens:
        out["opens"] = opens
    return out


def _selftest():
    hk = {
        "hook_classes": ["com.x.H"],
        "hooks": [{"id": "h", "transform": "INSERT_AT_ENTRY", "helper_class": "com.x.H",
                   "target": {"kind": "method", "owner": "cNC", "name": "eventOccurred", "descriptor": "(Ljava/lang/Object;)V"},
                   "bridge": {"method": "m", "descriptor": "(LcNC;)V", "args": ["this"]}}],
        "access": [{"kind": "class", "class": "cNC"},
                   {"kind": "field", "owner": "cNC", "name": "cfM", "descriptor": "LcNz;"},
                   {"kind": "method", "owner": "com/b/A$B", "name": "<init>", "descriptor": "()V"},
                   {"kind": "method", "owner": "com/b/A$B", "name": "<init>", "descriptor": "(I)V"}],
    }
    r = finish({"mod": {"id": "m"}}, hk)
    assert r["helper"] == {"jar": "helper.jar", "class": "com.x.H"}
    assert r["hooks"] == [{"id": "h", "target": "cNC.eventOccurred", "transform": "INSERT_AT_ENTRY",
                           "bridge": {"method": "m", "descriptor": "(LcNC;)V", "args": ["this"]}}]
    assert r["opens"] == ["cNC", "cNC.cfM", "com.b.A_B.init", "com.b.A_B.init-2"], r["opens"]
    assert finish({"mod": {"id": "m"}}, {"hooks": [], "access": []}) == {"mod": {"id": "m"}, "targets": {}, "hooks": []}
    assert finish(r, hk) == r, "finishing twice changes nothing"
    print("FINISH_MANIFEST_SELFTEST_OK")


if __name__ == "__main__":
    if sys.argv[1:] == ["--selftest"]:
        _selftest()
        sys.exit(0)
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    with open(sys.argv[1]) as f:
        src = json.load(f)
    with open(sys.argv[2]) as f:
        hk = json.load(f)
    with open(sys.argv[3], "w") as f:
        json.dump(finish(src, hk), f, indent=2)
        f.write("\n")
