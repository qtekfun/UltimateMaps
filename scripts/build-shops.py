#!/usr/bin/env python3
"""Builds the small file with the opening hours of the supermarket chains (`shops-es.bin`) of the weekly data release.

OpenStreetMap knows the hours of about one supermarket in three. The chains publish theirs, and All the Places
(https://www.alltheplaces.xyz, data under CC0 1.0) collects them. This script downloads nothing: the workflow asks
`--print-urls <latest.json>` for the addresses and leaves one `<spider>.geojson` per chain in `--input-dir`.

What goes in: shops in Spain with a position and hours that the app can read (weekdays and times). What is left out: shops
without hours, and hours older than MAX_AGE_DAYS on the day of the build.

  scripts/build-shops.py --print-urls latest.json
  scripts/build-shops.py --input-dir atp --generated 2026-12-27T12:00:00Z -o shops-es.bin --summary summary.json

Layout (big endian; docs/phase2/shop-hours.md, read by `:core-shops`):
  u32 magic, u16 version, i64 generated (epoch seconds), u8 n_brands, n x utf brand, u16 n_hours, n x utf hours, u32 n
  record: i32 lat_e6, i32 lon_e6, u8 brand, u16 hours, u16 day the chain was asked (days since 1970-01-01)
  u32 crc32 of everything before it.  `utf` = u16 length + UTF-8 bytes.
"""
import argparse
import datetime
import json
import os
import re
import struct
import sys
import zlib

MAGIC = 0x554D5348  # "UMSH"
VERSION = 1
MAX_AGE_DAYS = 60

# Spider of All the Places -> brand shown by the app and matched against the name on the map.
CHAINS = {
    "ahorramas_es": "Ahorramas",
    "aldi_nord_es": "Aldi",
    "condis_es": "Condis",
    "consum_es": "Consum",
    "dia_es": "Dia",
    "gadisa_es": "Gadis",
    "lidl": "Lidl",
    "mercadona": "Mercadona",
    "supercor_es": "Supercor",
}
# A chain that answers with fewer shops than this has changed its website: better its last good data than half of it.
MIN_SHOPS = 50
# Mainland, Balearics, Ceuta, Melilla and the Canary Islands.
BOXES = ((35.1, -9.5, 43.9, 4.4), (27.5, -18.3, 29.5, -13.3))

DAY = r"(?:Mo|Tu|We|Th|Fr|Sa|Su)"
DAYS = rf"{DAY}(?:-{DAY})?(?:,{DAY}(?:-{DAY})?)*"
SPAN = r"[0-2]\d:[0-5]\d-[0-2]\d:[0-5]\d"
RULE = re.compile(rf"(?:{DAYS} )?(?:{SPAN}(?:,{SPAN})*|closed|off)")
RELEASE = re.compile(r"https://[a-z0-9.-]+\.(?:openaddresses\.io|alltheplaces\.xyz)/runs/[0-9-]+/")


def usable_hours(text):
    """The hours in one spelling, or None when the app could not read them."""
    t = re.sub(r"\s+", " ", (text or "").strip())
    if t == "24/7":
        return t
    rules = [r.strip() for r in t.split(";") if r.strip()]
    if not rules or not all(RULE.fullmatch(r) for r in rules) or len(t) > 250:
        return None
    if all(r.endswith(("closed", "off")) for r in rules):
        return None  # closed all week: the shop is gone, or the website said nothing
    return "; ".join(r.replace("closed", "off") for r in rules)


def in_spain(lat, lon):
    return any(s <= lat <= n and w <= lon <= e for s, w, n, e in BOXES)


def load(input_dir, today, log=print):
    records, stats = [], {}
    for spider, brand in CHAINS.items():
        path = os.path.join(input_dir, spider + ".geojson")
        st = stats[brand] = dict(shops=0, kept=0, without_hours=0, unreadable_hours=0)
        try:
            with open(path, encoding="utf-8") as f:
                data = json.load(f)
            asked = datetime.date.fromisoformat(data["dataset_attributes"]["spider:collection_time"][:10])
        except (OSError, ValueError, KeyError) as e:
            log(f"::warning::{brand}: no usable data ({type(e).__name__})")
            continue
        if not 0 <= (today - asked).days <= MAX_AGE_DAYS:
            log(f"::warning::{brand}: asked on {asked}, too old")
            continue
        found = []
        for ft in data.get("features", []):
            p, g = ft.get("properties") or {}, ft.get("geometry") or {}
            if g.get("type") != "Point" or p.get("addr:country", "ES") != "ES":
                continue
            lon, lat = g["coordinates"][:2]
            if not in_spain(lat, lon):
                continue
            st["shops"] += 1
            if not p.get("opening_hours"):
                st["without_hours"] += 1
                continue
            hours = usable_hours(p["opening_hours"])
            if hours is None:
                st["unreadable_hours"] += 1
                continue
            found.append((round(lat * 1e6), round(lon * 1e6), brand, hours, (asked - datetime.date(1970, 1, 1)).days))
        if len(found) < MIN_SHOPS:
            log(f"::warning::{brand}: only {len(found)} shops with hours; left out")
            continue
        st["kept"] = len(set(found))
        records += set(found)
    return sorted(records), stats


def encode(records, generated_epoch):
    brands = sorted({r[2] for r in records})
    hours = sorted({r[3] for r in records})
    if len(brands) > 255 or len(hours) > 65535:
        raise ValueError("too many brands or timetables")
    bi, hi = {b: i for i, b in enumerate(brands)}, {h: i for i, h in enumerate(hours)}

    def utf(s):
        b = s.encode("utf-8")
        return struct.pack(">H", len(b)) + b

    out = bytearray(struct.pack(">IHqB", MAGIC, VERSION, generated_epoch, len(brands)))
    out += b"".join(map(utf, brands)) + struct.pack(">H", len(hours)) + b"".join(map(utf, hours)) + struct.pack(">I", len(records))
    for lat, lon, b, h, day in records:
        out += struct.pack(">iiBHH", lat, lon, bi[b], hi[h], day)
    return bytes(out + struct.pack(">I", zlib.crc32(out) & 0xFFFFFFFF))


def urls(latest):
    """Address of each chain's file in the run that `latest.json` describes; only on the project's own servers."""
    m = RELEASE.match(latest["output_url"])
    if not m:
        raise ValueError("unexpected address")
    return [(s, f"{m.group(0)}output/{s}.geojson") for s in CHAINS]


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--print-urls", metavar="LATEST_JSON")
    ap.add_argument("--input-dir")
    ap.add_argument("--generated", help="ISO 8601 UTC time of the build (default: now)")
    ap.add_argument("-o", "--output")
    ap.add_argument("--summary")
    a = ap.parse_args(argv)
    if a.print_urls:
        with open(a.print_urls, encoding="utf-8") as f:
            for spider, url in urls(json.load(f)):
                print(spider, url)
        return 0
    if not (a.input_dir and a.output):
        ap.error("--input-dir and --output are required")
    now = datetime.datetime.fromisoformat(a.generated.replace("Z", "+00:00")) if a.generated else datetime.datetime.now(datetime.timezone.utc)
    records, stats = load(a.input_dir, now.date())
    if not records:
        print("no shops; nothing written")
        return 1
    body = encode(records, int(now.timestamp()))
    with open(a.output, "wb") as f:
        f.write(body)
    summary = dict(shops=len(records), bytes=len(body), chains=stats)
    if a.summary:
        with open(a.summary, "w", encoding="utf-8") as f:
            json.dump(summary, f, indent=2, sort_keys=True)
    print(json.dumps(summary, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())
