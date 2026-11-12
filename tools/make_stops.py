#!/usr/bin/env python3
"""Build app/src/main/assets/stops.json from Transperth's GTFS feed.

Usage:
    python3 tools/make_stops.py path/to/google_transit.zip [out.json]

Download the feed first (about 27 MB, do not commit it):
    https://www.transperth.wa.gov.au/TimetablePDFs/GoogleTransit/Production/google_transit.zip

Output (compact JSON):
    {"stations": [[name, lat, lng], ...], "bus": [[code, name, lat, lng], ...]}

stations = rail parent stations (location_type 1 with "Rail" in supported_modes). Their names,
           e.g. "Mosman Park Stn", are what the live train feed expects.
bus      = bus stops (location_type 0, "Bus" in supported_modes, numeric stop_code).

Transperth data available free of charge from www.transperth.wa.gov.au
Python 3 standard library only.
"""
import csv
import io
import json
import os
import sys
import zipfile


# GTFS names that differ from the live train feed's station names (checked against
# livetimes.transperth.wa.gov.au GetSercoTimesForStation). Showgrounds Stn is event-only.
FEED_NAMES = {
    "Nicholson Rd Stn": "Nicholson Road Stn",
    "Ranford Rd Stn": "Ranford Road Stn",
}


def rows(zip_path, name):
    with zipfile.ZipFile(zip_path) as z:
        with z.open(name) as f:
            text = io.TextIOWrapper(f, encoding="utf-8-sig", newline="")
            reader = csv.reader(text, skipinitialspace=True)
            header = [h.strip() for h in next(reader)]
            for r in reader:
                if not r:
                    continue
                yield {header[i]: (r[i].strip() if i < len(r) else "") for i in range(len(header))}


def modes(row):
    return {m.strip() for m in (row.get("supported_modes") or "").split(";") if m.strip()}


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(1)
    zip_path = sys.argv[1]
    here = os.path.dirname(os.path.abspath(__file__))
    out_path = sys.argv[2] if len(sys.argv) > 2 else os.path.join(
        here, "..", "app", "src", "main", "assets", "stops.json")

    stations = {}
    bus = {}
    for r in rows(zip_path, "stops.txt"):
        try:
            lat = round(float(r["stop_lat"]), 5)
            lng = round(float(r["stop_lon"]), 5)
        except (KeyError, ValueError):
            continue
        name = " ".join(r.get("stop_name", "").split())
        lt = r.get("location_type") or "0"
        m = modes(r)
        if lt == "1" and "Rail" in m and name:
            name = FEED_NAMES.get(name, name)
            stations.setdefault(name, [name, lat, lng])
        elif lt == "0" and "Bus" in m:
            code = r.get("stop_code", "")
            if code.isdigit() and name:
                bus.setdefault(code, [code, name, lat, lng])

    out = {
        "stations": sorted(stations.values(), key=lambda s: s[0]),
        "bus": sorted(bus.values(), key=lambda s: int(s[0])),
    }
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
    size = os.path.getsize(out_path)
    print(f"{len(out['stations'])} stations, {len(out['bus'])} bus stops, {size} bytes -> {out_path}")


if __name__ == "__main__":
    main()
