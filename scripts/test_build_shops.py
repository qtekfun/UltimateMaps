#!/usr/bin/env python3
"""Tests for scripts/build-shops.py (no network). Run: python3 -m unittest scripts/test_build_shops.py"""
import datetime
import importlib.util
import json
import os
import struct
import tempfile
import unittest
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("build_shops", os.path.join(HERE, "build-shops.py"))
bs = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bs)
TODAY = datetime.date(2026, 12, 27)


def shop(i, hours="Mo-Sa 09:00-21:30", country="ES", lat=40.0):
    props = {"addr:country": country}
    if hours:
        props["opening_hours"] = hours
    return {"type": "Feature", "properties": props, "geometry": {"type": "Point", "coordinates": [-3.7 + i / 1000, lat]}}


def write(folder, spider, features, asked="2026-12-12T13:32:53"):
    with open(os.path.join(folder, spider + ".geojson"), "w", encoding="utf-8") as f:
        json.dump({"dataset_attributes": {"spider:collection_time": asked}, "features": features}, f)


class Hours(unittest.TestCase):
    def test_what_the_app_can_read(self):
        self.assertEqual("Mo-Sa 09:00-21:30; Su off", bs.usable_hours(" Mo-Sa 09:00-21:30;  Su closed "))
        self.assertEqual("Mo-Fr 09:00-14:00,17:00-21:00", bs.usable_hours("Mo-Fr 09:00-14:00,17:00-21:00"))
        self.assertEqual("24/7", bs.usable_hours("24/7"))

    def test_what_it_cannot(self):
        for t in (None, "", "Mo-Su closed", "Mo-Fr", "sunrise-sunset", "Mo-Fr 09:00-21:00 \"ask\"", "Jan-Mar 09:00-20:00"):
            self.assertIsNone(bs.usable_hours(t), t)


class Build(unittest.TestCase):
    def test_keeps_shops_in_spain_with_hours(self):
        with tempfile.TemporaryDirectory() as d:
            write(d, "dia_es", [shop(i) for i in range(60)] + [shop(61, None), shop(62, "Mo-Su closed"), shop(63, country="PT"), shop(64, lat=48.0)])
            records, stats = bs.load(d, TODAY, log=lambda m: None)
        self.assertEqual(60, len(records))
        self.assertEqual(dict(shops=62, kept=60, without_hours=1, unreadable_hours=1), stats["Dia"])

    def test_a_chain_that_answers_little_or_long_ago_is_left_out(self):
        with tempfile.TemporaryDirectory() as d:
            write(d, "dia_es", [shop(i) for i in range(10)])
            write(d, "lidl", [shop(i) for i in range(60)], asked="2026-09-01T00:00:00")
            self.assertEqual([], bs.load(d, TODAY, log=lambda m: None)[0])
            self.assertEqual(1, bs.main(["--input-dir", d, "--generated", "2026-12-27T00:00:00Z", "-o", os.path.join(d, "x.bin")]))
            self.assertFalse(os.path.exists(os.path.join(d, "x.bin")))

    def test_layout(self):
        body = bs.encode([(40000000, -3700000, "Dia", "24/7", 20799)], 7)
        self.assertEqual(zlib.crc32(body[:-4]) & 0xFFFFFFFF, struct.unpack(">I", body[-4:])[0])
        self.assertEqual((bs.MAGIC, 1, 7, 1), struct.unpack(">IHqB", body[:15]))
        self.assertEqual(b"\0\3Dia\0\1\0\x0424/7\0\0\0\1", body[15:32])
        self.assertEqual((40000000, -3700000, 0, 0, 20799), struct.unpack(">iiBHH", body[32:-4]))

    def test_addresses_only_on_the_servers_of_the_project(self):
        run = "https://alltheplaces-data.openaddresses.io/runs/2026-12-12-13-32-53/"
        self.assertIn(("lidl", run + "output/lidl.geojson"), bs.urls({"output_url": run + "output.zip"}))
        with self.assertRaises(ValueError):
            bs.urls({"output_url": "https://example.com/runs/2026-12-12-13-32-53/output.zip"})


if __name__ == "__main__":
    unittest.main()
