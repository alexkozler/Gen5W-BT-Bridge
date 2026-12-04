#!/usr/bin/env python3
"""Checks the HMG-API mod folder the build made, before it is signed (after Shortcut Drawer's
tests/meta/check_mod.py): mod.json's id, version and fields as HMG-API reads them
(docs/mod-reference.md, HMG-API 1.1), every file it names is in the folder, the scripts start as the
unit's shell with LF line ends, and nothing but the mod's own files is there.

It also keeps the mod inside the bridge's scope (ADR 0007): the only things it may ask HMG-API for
are its app, a menu tile, the manual root service that copies the report to a USB stick, Android
Auto's connect events, and the car events. Anything more (hooks, file changes, vehicle readings or
commands, network, buttons) is a scope decision for the project owner: change this check with it.
Usage: check_mod.py <mod folder>"""
import json
import os
import re
import sys

mod = sys.argv[1]
errs = []
mj = json.load(open(os.path.join(mod, "mod.json"), encoding="utf-8"))

ALLOWED = {"id", "name", "version", "hmgapi", "authors", "description", "repo", "apps", "provides", "services",
           "projection", "car_events"}
for k in mj:
    if k not in ALLOWED:
        errs.append('scope: mod.json asks for "%s" (allowed: %s)' % (k, ", ".join(sorted(ALLOWED))))


def has(rel, what):
    if not isinstance(rel, str) or not rel or rel.startswith("/") or ".." in rel.split("/") or "\\" in rel:
        errs.append("%s: not a path inside the mod: %r" % (what, rel))
        return False
    if not os.path.isfile(os.path.join(mod, rel)):
        errs.append("%s: %s is not in the mod" % (what, rel))
        return False
    return True


mid = mj.get("id")
if not isinstance(mid, str) or not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,63}", mid) or mid == "hmgapi":
    errs.append("id %r is not a mod id ([a-z0-9][a-z0-9-]{0,63}, not hmgapi)" % mid)
if os.path.basename(os.path.normpath(mod)) != mid:
    errs.append("the folder is not named by the id")
if not isinstance(mj.get("version"), str) or not re.fullmatch(r"\d+\.\d+\.\d+", mj["version"]):
    errs.append("version %r is not x.y.z" % mj.get("version"))
if mj.get("hmgapi") != ">=1.1.0":
    errs.append('"hmgapi" is ">=1.1.0" (the release the mod reference was read at)')
for k in ("name", "description"):
    if not isinstance(mj.get(k), str) or not mj[k].strip() or "\n" in mj[k]:
        errs.append('"%s" is one line of text' % k)
if not isinstance(mj.get("authors"), list) or not all(isinstance(a, str) for a in mj["authors"]):
    errs.append('"authors" is a list of names')
if "repo" in mj and not str(mj["repo"]).startswith("https://"):
    errs.append('"repo" is an https:// link')

apps = mj.get("apps", [])
packages = set()
for a in apps:
    if has(a.get("apk"), "apps"):
        packages.add(a.get("package"))
if packages != {"com.gen5w.bridge.hu"} or len(apps) != 1:
    errs.append("apps: exactly one, com.gen5w.bridge.hu")

prov = mj.get("provides", {})
if set(prov) - {"launcher"}:
    errs.append("scope: provides only a launcher tile, not %s" % sorted(set(prov) - {"launcher"}))
for e in prov.get("launcher", []):
    if e.get("package") not in packages:
        errs.append("launcher: %s is not one of the mod's apps" % e.get("package"))
    if not str(e.get("class", "")).strip():
        errs.append("launcher: no class")

services = mj.get("services", [])
if [s.get("name") for s in services] != ["save-usb"]:
    errs.append("scope: the only service is save-usb")
for s in services:
    n = s.get("name")
    if has(s.get("script"), "service " + str(n)):
        with open(os.path.join(mod, s["script"]), "rb") as f:
            first = f.readline()
            if first.rstrip(b"\n") != b"#!/system/bin/sh" or b"\r" in f.read():
                errs.append("service %s: %s is not a #!/system/bin/sh script with LF line ends" % (n, s["script"]))
    if s.get("start") != "manual" or s.get("restart") is not False:
        errs.append("service %s: starts only when the app asks (start manual, restart false)" % n)
    if s.get("user") not in ("root", "system", "app"):
        errs.append("service %s: user %r" % (n, s.get("user")))

if mj.get("projection") != {"events": True}:
    errs.append('scope: "projection" only listens ({"events": true}): no Android Auto settings')
ce = mj.get("car_events", {})
if set(ce) != {"parked", "unparked", "shutdown", "wake"} or any(v != {} for v in ce.values()):
    errs.append('car_events: the four events, to the app only (no scripts)')

# nothing in the folder but what mod.json names (and mod.json): no stray files get signed and shipped
named = {"mod.json"} | {a["apk"] for a in apps if "apk" in a} | {s["script"] for s in services if "script" in s}
for d, _, fs in os.walk(mod):
    for f in fs:
        rel = os.path.relpath(os.path.join(d, f), mod).replace(os.sep, "/")
        if rel.startswith("META-HMGAPI/"):
            errs.append("already signed: %s" % rel)
        elif rel not in named:
            errs.append("a file mod.json does not name: %s" % rel)

if errs:
    sys.exit("the HMG-API mod would not install as meant, or reaches past its scope:\n  " + "\n  ".join(errs))
print("mod.json ok: %s %s, 1 app, %d tile, services %s, Android Auto events, car events %s" % (
    mid, mj["version"], len(prov.get("launcher", [])), [s["name"] for s in services], sorted(ce)))
