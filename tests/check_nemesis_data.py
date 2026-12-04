#!/usr/bin/env python3
"""Checks the head unit package's NEMESIS.data against what NEMESIS accepts (05-Packages.md at
xwtk/hmg_nemesis d154988) and against this proof of concept's scope: one app, no root hooks, no services."""
import re
import sys

path = sys.argv[1]
text = open(path, encoding="utf-8").read()
errors = []
sections = re.findall(r"^\[([^\]]+)\]", text, re.M)
keys = dict(re.findall(r'^([a-z0-9.-]+)=(.*)$', text, re.M))

def val(k):
    v = keys.get(k, "")
    return v[1:-1] if len(v) >= 2 and v[0] == '"' and v[-1] == '"' else v

if sections[:1] != ["nemesis"]:
    errors.append("the first section must be [nemesis]")
if val("version") not in ("1.0", "1.1", "1.2"):
    errors.append("descriptor version %r: use 1.1 (what the Package Store asks for; NEMESIS 1.16 and 1.17 read it)" % val("version"))
if not re.fullmatch(r"[A-Za-z0-9._-]{1,64}", val("id")):
    errors.append("id must be 1-64 letters, digits, '.', '_' or '-'")
if len(val("short-desc")) > 64:
    errors.append("short-desc is %d chars; NEMESIS refuses over 64" % len(val("short-desc")))
if len(val("detailed-desc")) > 256:
    errors.append("detailed-desc is %d chars; NEMESIS refuses over 256" % len(val("detailed-desc")))
# scope: app only
for hook in ("preinstall", "postinstall", "preuninstall", "postuninstall"):
    if hook in keys:
        errors.append("%s: the proof of concept runs no root scripts at install or uninstall" % hook)
if any(s.startswith(("service.", "patch.", "file.", "prop.")) for s in sections):
    errors.append("only [app.N] sections: no services, patches, files or properties")
if sections.count("app.0") != 1 or val("kind") != "apk" or "uid" in keys:
    errors.append("exactly one [app.0] kind=apk, installed as an ordinary app (no uid=)")
if val("type") != "application":
    errors.append("type must be application")
if errors:
    print("NEMESIS.data: " + "; ".join(errors))
    sys.exit(1)
print("NEMESIS.data: ok (descriptor %s, app only, short-desc %d, detailed-desc %d chars)" %
      (val("version"), len(val("short-desc")), len(val("detailed-desc"))))
