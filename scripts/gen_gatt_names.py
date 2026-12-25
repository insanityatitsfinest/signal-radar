#!/usr/bin/env python3
"""Regenerates app/src/main/assets/gatt_names.txt, the names shown for Bluetooth service and characteristic codes.

Sources (all public):
  * Standard codes, codes assigned to companies and to other standards bodies: the Bluetooth SIG's assigned numbers
      https://bitbucket.org/bluetooth-SIG/public/src/main/assigned_numbers/uuids/
  * Retired standard codes and well-known makers' 128-bit codes: Nordic's bluetooth-numbers-database
      https://github.com/NordicSemiconductor/bluetooth-numbers-database

Each line is: kind <tab> code <tab> name
  S = service, C = characteristic, M = code assigned to a company, O = code of another standards body

Usage: python3 scripts/gen_gatt_names.py            (downloads)
       python3 scripts/gen_gatt_names.py <dir>      (uses the files already in <dir>)
"""
import json
import os
import re
import sys
import urllib.request

SIG = "https://bitbucket.org/bluetooth-SIG/public/raw/main/assigned_numbers/uuids/"
NORDIC = "https://raw.githubusercontent.com/NordicSemiconductor/bluetooth-numbers-database/master/v1/"
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                   "app", "src", "main", "assets", "gatt_names.txt")
LONG = re.compile(r"[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")


def read(src_dir, base, name):
    if src_dir:
        with open(os.path.join(src_dir, name), encoding="utf-8") as fh:
            return fh.read()
    req = urllib.request.Request(base + name, headers={"User-Agent": "signal-radar-build"})
    with urllib.request.urlopen(req, timeout=120) as r:
        return r.read().decode("utf-8")


def clean(s):
    s = s.strip().strip("\"'").replace("\\\\", "\\").replace("CO\\textsubscript{2}", "CO2")
    return re.sub(r"\s+", " ", s)


def sig(text):
    pairs = re.findall(r"uuid:\s*0x([0-9A-Fa-f]{4})\s*\n\s*name:\s*(.+)", text)
    return {code.upper(): clean(name) for code, name in pairs}


def main():
    d = sys.argv[1] if len(sys.argv) > 1 else None
    rows = {}
    for kind, name in (("S", "service"), ("C", "characteristic"), ("M", "member"), ("O", "sdo")):
        for code, label in sig(read(d, SIG, f"{name}_uuids.yaml")).items():
            rows[(kind, code)] = label
    # The SIG list only has the abbreviations for these two.
    rows[("S", "1800")] = "Generic Access"
    rows[("S", "1801")] = "Generic Attribute"
    for kind, name in (("S", "service"), ("C", "characteristic")):
        for e in json.loads(read(d, NORDIC, f"{name}_uuids.json")):
            code, label = e["uuid"], clean(e["name"])
            if len(code) == 4:
                # Only the standard range. Anything else belongs to a company, or was never assigned.
                if re.fullmatch("18.." if kind == "S" else "2[ABC]..", code.upper()):
                    rows.setdefault((kind, code.upper()), label)
            elif LONG.fullmatch(code.lower()):
                rows.setdefault((kind, code.lower()), label)
    with open(OUT, "w", encoding="utf-8") as fh:
        for (kind, code), label in sorted(rows.items()):
            fh.write(f"{kind}\t{code}\t{label}\n")
    print({k: sum(1 for r in rows if r[0] == k) for k in "SCMO"})


if __name__ == "__main__":
    main()
