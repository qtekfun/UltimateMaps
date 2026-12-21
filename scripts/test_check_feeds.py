#!/usr/bin/env python3
"""Tests for scripts/check-feeds.py (no network, no GitHub).
Run: python3 -m unittest scripts/test_check_feeds.py"""
import datetime
import importlib.util
import json
import os
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("check_feeds", os.path.join(HERE, "check-feeds.py"))
cf = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cf)

NOW = datetime.datetime(2026, 12, 21, 12, 0, tzinfo=datetime.timezone.utc)


def codes(problems):
    return [(p["level"], p["code"]) for p in problems]


def fuel(count, **changes):
    s = {f: "x" for f in cf.FUEL_FIELDS} | {"PrecioProducto": "1,709", "Latitud": "40,52", "Longitud (WGS84)": "-3,48"} | changes
    s = {k: v for k, v in s.items() if v is not None}
    return json.dumps({"ListaEESSPrecio": [s] * count, "ResultadoConsulta": "OK"}).encode()


def incidents(count=200, profile=cf.DGT_PROFILE, published="2026-12-21T12:41:54.838+01:00", cause="accident", ref="V16_a"):
    rec = (f'<s:situationRecord><s:situationRecordCreationReference>{ref}</s:situationRecordCreationReference><s:causeType>{cause}</s:causeType>'
           '<s:roadName>A-1</s:roadName><s:latitude>40.1</s:latitude><s:longitude>-3.1</s:longitude></s:situationRecord>')
    return (f'<d:payload xmlns:d="urn:d" xmlns:s="urn:s" profileVersion="{profile}"><s:publicationTime>{published}</s:publicationTime>'
            + rec * count + '</d:payload>').encode()


def cities(**valid_to):
    return [{"id": c, "url": "https://example.org/f", "file": "f", "validTo": valid_to.get(c, "2027-06-30")} for c in sorted(cf.app_cities())]


def site(reused=None, files_ok=True):
    """Stands in for http_get: the files of the release and its reused.json."""
    def get(url, first_bytes=None):
        if url.endswith("/reused.json"):
            if reused is None:
                raise cf.Unusable("http-404", "HTTP 404")
            return json.dumps(reused).encode(), url
        if not files_ok:
            raise cf.Unusable("http-404", "HTTP 404")
        return b"x", url
    return mock.patch.object(cf, "http_get", get)


def catalog(**changes):
    item = {"url": "https://example.org/f", "file": "f"}
    c = {"schema": 1, "catalogVersion": "2026-12-20", "base": {}, "regions": [{"assets": {}}] * 25}
    c |= {b: item for b in cf.CATALOG_BLOCKS} | {"transit": cities()} | changes
    return json.dumps({k: v for k, v in c.items() if v is not None}).encode()


class Checks(unittest.TestCase):
    def unusable(self, code, check, body):
        with self.assertRaises(cf.Unusable) as e:
            check(body, NOW)
        self.assertTrue(e.exception.code.startswith(code), e.exception.code)

    def test_fuel(self):
        self.assertEqual(cf.check_fuel_prices(fuel(6000), NOW), ("6000 stations", []))
        self.unusable("empty", cf.check_fuel_prices, fuel(0))
        self.unusable("few-stations", cf.check_fuel_prices, fuel(10))
        self.unusable("fields-['PrecioProducto']", cf.check_fuel_prices, fuel(6000, PrecioProducto=None))
        self.unusable("values", cf.check_fuel_prices, fuel(6000, PrecioProducto=""))
        self.unusable("not-json", cf.check_fuel_prices, b"<html>Service Unavailable</html>")

    def test_fuel_products(self):
        def listing(ids):
            return json.dumps([{"IDProducto": str(i), "NombreProducto": "p"} for i in ids]).encode()
        known = cf.app_fuel_products() | cf.FUEL_IGNORED_PRODUCTS
        self.assertEqual(cf.check_fuel_products(listing(known), NOW)[1], [])
        self.assertEqual(codes(cf.check_fuel_products(listing(known - {4}), NOW)[1]), [("broken", "gone-[4]")])
        self.assertEqual(codes(cf.check_fuel_products(listing(known | {99}), NOW)[1]), [("changed", "new-[99]")])

    def test_incidents(self):
        self.assertEqual(cf.check_incidents(incidents(), NOW)[1], [])
        self.assertEqual(codes(cf.check_incidents(incidents(profile="3.8"), NOW)[1]), [("changed", "profile-3.8")])
        self.assertEqual(codes(cf.check_incidents(incidents(published="2026-12-21T02:00:00+01:00"), NOW)[1]), [("stale", "old")])
        self.assertEqual(codes(cf.check_incidents(incidents(cause="new"), NOW)[1]), [("broken", "causes")])
        self.assertEqual(codes(cf.check_incidents(incidents(ref="x"), NOW)[1]), [("changed", "no-v16")])
        self.unusable("few-records", cf.check_incidents, incidents(count=3))
        self.unusable("not-xml", cf.check_incidents, incidents()[:-20])

    def test_catalog(self):
        with site():
            self.assertEqual(cf.check_catalog(catalog(), NOW)[1], [])
            self.assertEqual(codes(cf.check_catalog(catalog(cameras=None), NOW)[1]), [("broken", "no-cameras")])
            self.assertEqual(codes(cf.check_catalog(catalog(catalogVersion="2026-12-07"), NOW)[1]), [("stale", "catalog-2026-12-07")])
        with site(files_ok=False):
            self.assertEqual(len(cf.check_catalog(catalog(), NOW)[1]), len(cf.CATALOG_BLOCKS) - 1 + len(cities()))

    def test_catalog_cities(self):
        self.assertIn("sevilla", cf.app_cities())
        with site():
            def found(transit):
                return codes(cf.check_catalog(catalog(transit=transit), NOW)[1])
            self.assertEqual(found([c for c in cities() if c["id"] != "barcelona"]), [("broken", "no-city-barcelona")])
            self.assertEqual(found(cities(sevilla="2026-12-20")), [("broken", "expired-sevilla")])
            self.assertEqual(found(cities(sevilla="2026-12-21")), [("stale", "expires-sevilla-2026-12-21")])
            self.assertEqual(found(cities(sevilla="2026-12-28")), [("stale", "expires-sevilla-2026-12-28")])
            self.assertEqual(found(cities(sevilla="2026-12-29")), [])

    def test_a_file_reused_once_is_fine_and_a_source_that_keeps_failing_is_not(self):
        with site(reused={"speedcams-es.bin": "2026-12-07", "zbe-es.bin": "2026-11-30"}):
            self.assertEqual(codes(cf.check_catalog(catalog(), NOW)[1]), [("stale", "reused-zbe-es.bin-2026-11-30")])

    def test_the_addresses_are_found_in_the_sources(self):
        urls = [f[2] for f in cf.feeds()]
        self.assertTrue(all(u.startswith("https://") and "$" not in u for u in urls), urls)


class Run(unittest.TestCase):
    def run_feed(self, answers, check=lambda body, now: ("fine", [])):
        calls = iter(answers)

        def get(_url):
            a = next(calls)
            if isinstance(a, Exception):
                raise a
            return a
        return cf.run_feed(("n", "app", "https://a.example/x", check), get, wait=lambda s: None)

    def test_a_hiccup_is_retried(self):
        r = self.run_feed([cf.Unusable("http-503", "HTTP 503"), (b"", "https://a.example/x")])
        self.assertEqual(r["problems"], [])

    def test_a_lasting_failure_is_reported_once(self):
        r = self.run_feed([cf.Unusable("http-503", "HTTP 503")] * cf.ATTEMPTS)
        self.assertEqual(codes(r["problems"]), [("broken", "http-503")])

    def test_a_host_that_ignores_github_is_not_checked_there_but_its_errors_count(self):
        url = "https://" + min(cf.UNREACHABLE_FROM_GITHUB) + "/x"

        def run(code, on_github):
            get = mock.Mock(side_effect=cf.Unusable(code, code))
            with mock.patch.dict(os.environ, {"GITHUB_ACTIONS": "true" if on_github else ""}):
                return cf.run_feed(("n", "app", url, None), get, wait=lambda s: None)
        skipped = run("network", True)
        self.assertEqual((skipped["problems"], skipped["unchecked"]), ([], True))
        self.assertIn("Fine: none.", cf.markdown([skipped]))
        self.assertIn("Not checked", cf.markdown([skipped]))
        self.assertEqual(codes(run("network", False)["problems"]), [("broken", "network")])
        self.assertEqual(codes(run("http-503", True)["problems"]), [("broken", "http-503")])

    def test_a_redirect_to_another_host_and_an_unexpected_shape_are_problems(self):
        r = self.run_feed([(b"", "https://b.example/x")] * cf.ATTEMPTS)
        self.assertEqual(codes(r["problems"]), [("broken", "moved-b.example")])
        r = self.run_feed([(b"[]", "https://a.example/x")] * cf.ATTEMPTS, cf.check_bikes)
        self.assertEqual(codes(r["problems"]), [("broken", "shape")])


class Issue(unittest.TestCase):
    def results(self, *problems):
        return [{"name": "Fuel prices", "used_by": "app", "url": "https://a.example", "seen": "", "problems": list(problems), "unchecked": False}]

    def test_life_of_the_issue(self):
        fine, down = self.results(), self.results(cf.problem("broken", "empty", "no stations"))
        issue = {"number": 1, "body": cf.issue_body(down, "https://run.example")}
        self.assertEqual(cf.plan(fine, None)[0], "nothing")
        self.assertEqual(cf.plan(down, None)[0], "open")
        # the same problem with other numbers in the text is not news
        self.assertEqual(cf.plan(self.results(cf.problem("broken", "empty", "other words")), issue)[0], "nothing")
        self.assertEqual(cf.plan(self.results(cf.problem("broken", "http-503", "HTTP 503")), issue)[0], "update")
        self.assertEqual(cf.plan(fine, issue)[0], "close")
        self.assertEqual(cf.plan(down, {"number": 1, "body": "edited by hand"})[0], "update")

    def test_report_opens_and_closes(self):
        for results, existing, expected in (
            (self.results(cf.problem("broken", "empty", "x")), [], ["list", "create", "create"]),
            (self.results(), [{"number": 7, "body": ""}], ["list", "comment", "edit", "close"]),
        ):
            calls = []

            def gh(*args, body=None):
                calls.append(args[1])
                return json.dumps(existing) if args[1] == "list" else ""
            with mock.patch.object(cf, "gh", gh):
                cf.report(results)
            self.assertEqual(calls, expected)


if __name__ == "__main__":
    unittest.main()
