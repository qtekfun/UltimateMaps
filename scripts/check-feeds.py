#!/usr/bin/env python3
"""Checks that the online data the app downloads is still there and still has the shape the app reads.

  scripts/check-feeds.py check  [--json results.json] [--summary summary.md]
  scripts/check-feeds.py report --json results.json     (needs `gh`, GH_TOKEN and GH_REPO; used by the daily workflow)

`check` makes a few plain GET requests (no key, no position) and prints one line per feed. The addresses come from the Kotlin
sources, so what is checked is what the app asks for. Each problem has a level:

  broken   the app (or the weekly data job) cannot use the feed
  stale    it answers, but the data is old
  changed  it still works, but something differs from what was known: look at it before it breaks

`report` keeps ONE open issue (label `feed-health`): opened on the first problem, commented only when the set of problems
changes, closed when everything is fine again. Both commands exit 0 when they did their work, whatever the feeds say; a
failure means that the monitor itself is broken.

Not covered: AEMET and TomTom (they need a personal key). The fuel service does not answer to GitHub's machines (see
UNREACHABLE_FROM_GITHUB): there it is listed as "not checked"; run `check` on a computer in Spain to check it.
"""
import argparse
import concurrent.futures
import datetime
import gzip
import importlib.util
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
CORE = "src/main/kotlin/com/alforjadigital/ultimatemaps/core"

ATTEMPTS = 3
RETRY_WAIT_S = 10
TIMEOUT_S = 40
MAX_BYTES = 64 << 20
USER_AGENT = "Mozilla/5.0 (feed check)"
LABEL = "feed-health"
TITLE = "Online data feeds: something is broken or has changed"

# What was known when this was last reviewed. After looking at a "changed" alert, update the value here.
DGT_PROFILE = "3.7_3.1"
DGT_CAUSES = {  # the causes DatexIncidentParser.classify knows
    "abnormalTraffic", "accident", "roadMaintenance", "vehicleObstruction", "obstruction", "environmentalObstruction",
    "infrastructureDamageObstruction", "poorEnvironment", "nonWeatherRelatedRoadConditions",
}
FUEL_IGNORED_PRODUCTS = {7, 9, 10, 11, 12, 13, 14}  # not for cars, see FuelCatalog.kt
FUEL_FIELDS = ("IDEESS", "Latitud", "Longitud (WGS84)", "PrecioProducto", "Rótulo", "Dirección", "Municipio", "Provincia", "Horario")
# Every connection from a GitHub runner to this host timed out on 2026-12-21, while a computer in Spain got all its answers. A
# timeout there says nothing about the feed, so it is not a problem. Any real answer (an error, an empty list) still is.
UNREACHABLE_FROM_GITHUB = {"energia.serviciosmin.gob.es"}
CATALOG_BLOCKS = ("cameras", "chargers", "zbe", "bikeshare", "routes", "shops", "transit")
CATALOG_MAX_AGE_DAYS = 10  # the data job is weekly
TIMETABLE_WARNING_DAYS = 7  # the next data release may come too late
REUSED_MAX_AGE_DAYS = 16  # a file reused once is at most 14 days old when the next release is due: older means that it failed twice


class Unusable(Exception):
    """The feed cannot be used. `code` is stable (it identifies the problem from one day to the next)."""

    def __init__(self, code, detail):
        super().__init__(detail)
        self.code = code


def problem(level, code, detail):
    return {"level": level, "code": code, "detail": detail}


def load_script(name):
    spec = importlib.util.spec_from_file_location(name.replace("-", "_"), os.path.join(HERE, name + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


# ------------------------------------------------------------------------------------------------ addresses in the sources

def source(path):
    with open(os.path.join(ROOT, path), encoding="utf-8") as f:
        return f.read()


def constant(path, pattern):
    m = re.search(pattern, source(path))
    if not m:
        raise SystemExit(f"{path}: no match for {pattern!r}; the source changed, update scripts/check-feeds.py")
    return m.group(1)


def app_urls():
    fuel = f"core-fuel/{CORE}/fuel/FuelModel.kt"
    bikes = f"core-bikeshare/{CORE}/bikeshare/BikeAvailability.kt"
    renfe = f"core-transit/{CORE}/transit/rt/RealTimeRepository.kt"
    renfe_host = constant(renfe, r'const val HOST = "([^"]+)"')
    urls = {
        "incidents": constant(f"core-cameras/{CORE}/cameras/IncidentDataManager.kt", r'const val DGT_INCIDENTS_URL = "([^"]+)"'),
        "fuel": constant(fuel, r'const val DEFAULT_SOURCE_URL = "([^"]+)"'),
        "catalog": constant("app/src/main/kotlin/com/alforjadigital/ultimatemaps/regions/RegionsController.kt", r'const val DEFAULT_CATALOG_URL = "([^"]+)"'),
        "photon": constant(f"core-search/{CORE}/search/OnlineGeocoder.kt", r'const val DEFAULT_PHOTON_URL = "([^"]+)"'),
    }
    for system in ("bicing", "bicimad"):
        urls[system] = constant(bikes, rf'"{system}" to "([^"]+)"')
    for name in ("TRIP_UPDATES", "VEHICLES", "ALERTS"):
        urls["renfe " + name.lower()] = "https://" + renfe_host + constant(renfe, rf'const val {name} = "https://\$HOST([^"]+)"')
    return urls


def app_fuel_products():
    ids = re.findall(r'FuelType\("[^"]+", "[^"]+", (\d+)\)', source(f"core-fuel/{CORE}/fuel/FuelCatalog.kt"))
    if len(ids) < 10:
        raise SystemExit("FuelCatalog.kt: product ids not found; update scripts/check-feeds.py")
    return {int(i) for i in ids}


# ------------------------------------------------------------------------------------------------ download

def http_get(url, first_bytes=None):
    """Returns (body, final URL). With `first_bytes` only the start of the file is asked for and read."""
    headers = {"User-Agent": USER_AGENT, "Accept": "*/*"}
    if first_bytes:
        headers["Range"] = f"bytes=0-{first_bytes - 1}"
    else:
        headers["Accept-Encoding"] = "gzip"
    try:
        with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=TIMEOUT_S) as r:
            body = r.read(first_bytes or MAX_BYTES + 1)
            if len(body) > MAX_BYTES:
                raise Unusable("too-large", f"more than {MAX_BYTES >> 20} MB")
            if r.headers.get("Content-Encoding", "").lower() == "gzip":
                body = gzip.decompress(body)
            return body, r.geturl()
    except urllib.error.HTTPError as e:
        raise Unusable(f"http-{e.code}", f"HTTP {e.code}") from e
    except (OSError, EOFError) as e:  # URLError, timeouts, TLS, connection dropped, bad gzip
        raise Unusable("network", f"no answer: {getattr(e, 'reason', None) or e}") from e


def as_json(body):
    try:
        return json.loads(body.decode("utf-8-sig"))
    except ValueError as e:
        raise Unusable("not-json", f"the answer is not JSON (starts with {body[:40]!r})") from e


def as_xml(body):
    try:
        return ET.fromstring(body)
    except ET.ParseError as e:
        raise Unusable("not-xml", f"the answer is not valid XML (starts with {body[:40]!r})") from e


def age(iso, now):
    return now - datetime.datetime.fromisoformat(iso.replace("Z", "+00:00"))


def local(tag):
    return tag.rsplit("}", 1)[-1]


# ------------------------------------------------------------------------------------------------ one function per kind of feed
# Each takes the body and the current time (UTC) and returns (what was seen, problems), or raises Unusable.

def check_incidents(body, now):
    root = as_xml(body)
    out = []
    records = [e for e in root.iter() if local(e.tag) == "situationRecord"]
    usable = known = v16 = 0
    for r in records:
        texts = {}
        for e in r.iter():
            texts.setdefault(local(e.tag), (e.text or "").strip())
        usable += bool(texts.get("latitude") and texts.get("longitude") and texts.get("roadName"))
        known += texts.get("causeType") in DGT_CAUSES
        v16 += texts.get("situationRecordCreationReference", "").startswith("V16_")
    if len(records) < 100:
        raise Unusable("few-records", f"only {len(records)} incidents (there are usually more than 1,000)")
    if usable < 0.8 * len(records):
        raise Unusable("fields", f"only {usable} of {len(records)} incidents have a road and coordinates")
    if known < 0.8 * len(records):
        out.append(problem("broken", "causes", f"only {known} of {len(records)} incidents have a cause the app knows"))
    if v16 == 0:
        out.append(problem("changed", "no-v16", "no V16 beacon: their `V16_` reference may have been renamed"))
    profile = root.get("profileVersion")
    if profile != DGT_PROFILE:
        out.append(problem("changed", f"profile-{profile}", f"DATEX II profile is `{profile}`, it was `{DGT_PROFILE}`"))
    published = next((e.text for e in root.iter() if local(e.tag) == "publicationTime"), None)
    if not published:
        out.append(problem("changed", "no-publication-time", "no `publicationTime`"))
    elif age(published, now) > datetime.timedelta(hours=3):
        out.append(problem("stale", "old", f"published at {published} (it is refreshed every minute)"))
    return f"{len(records)} incidents, {v16} V16", out


def check_with_file(body, parse):
    """Runs a parser of build-cameras.py, which reads files."""
    as_xml(body)
    with tempfile.NamedTemporaryFile(suffix=".xml") as f:
        f.write(body)
        f.flush()
        return parse(f.name)


def check_radars(body, _now):
    points, sections = check_with_file(body, load_script("build-cameras").parse_dgt_radars)
    if len(points) < 400 or len(sections) < 20:
        raise Unusable("few-radars", f"only {len(points)} fixed cameras and {len(sections)} sections could be read")
    return f"{len(points)} fixed cameras, {len(sections)} sections", []


def check_anchors(body, _now):
    module = load_script("build-cameras")
    count = check_with_file(body, lambda path: module.parse_anchor_file(path, module.Anchors(10)))
    if count < 100:
        raise Unusable("few-anchors", f"only {count} kilometre points could be read")
    return f"{count} kilometre points", []


def check_dgt_report_page(body, _now):
    page = body.decode("utf-8", "replace")
    link = re.search(r'href="([^"]*INFORME_CINEMOMETROS[^"]*pdf)"', page)  # the same search as the weekly data job
    if not link:
        raise Unusable("no-link", "the page no longer links the speed-control report (PDF)")
    pdf, _ = http_get(urllib.parse.urljoin("https://www.dgt.es", link.group(1)), first_bytes=16)
    if not pdf.startswith(b"%PDF"):
        raise Unusable("not-pdf", "the link to the report does not give a PDF")
    return os.path.basename(link.group(1)), []


def check_fuel_products(body, _now):
    listed = as_json(body)
    if not isinstance(listed, list) or not listed:
        raise Unusable("no-list", "no list of products")
    names = {int(p["IDProducto"]): p.get("NombreProducto") for p in listed if str(p.get("IDProducto", "")).isdigit()}
    app = app_fuel_products()
    out = []
    gone, new = sorted(app - set(names)), sorted(set(names) - app - FUEL_IGNORED_PRODUCTS)
    if gone:
        out.append(problem("broken", f"gone-{gone}", f"product ids the app uses that are gone: {gone}"))
    if new:
        out.append(problem("changed", f"new-{new}", "products the app does not know: " + ", ".join(f"{i} {names[i]}" for i in new)))
    return f"{len(names)} products", out


def decimal(text):
    try:
        return float(str(text).replace(",", "."))
    except ValueError:
        return None


def check_fuel_prices(body, _now):
    data = as_json(body)
    if not isinstance(data, dict) or not isinstance(data.get("ListaEESSPrecio"), list):
        raise Unusable("no-list", "no `ListaEESSPrecio`")
    if str(data.get("ResultadoConsulta", "OK")).upper() != "OK":
        raise Unusable("not-ok", f"the service says {data['ResultadoConsulta']!r}")
    stations = data["ListaEESSPrecio"]
    if not stations:
        raise Unusable("empty", "the service answers OK with an empty station list")
    if len(stations) < 5000:
        raise Unusable("few-stations", f"only {len(stations)} stations (there should be about 10,000)")
    missing = [f for f in FUEL_FIELDS if sum(f in s for s in stations) < 0.9 * len(stations)]
    if missing:
        raise Unusable(f"fields-{missing}", "fields the app reads that are gone: " + ", ".join(missing))
    usable = sum(all(decimal(s.get(f)) for f in ("PrecioProducto", "Latitud", "Longitud (WGS84)")) for s in stations)
    if usable < 0.9 * len(stations):
        raise Unusable("values", f"only {usable} of {len(stations)} stations have a readable price and position")
    return f"{len(stations)} stations", []


def app_cities():
    """The cities with a transit index: one configuration file each, read by the weekly data job."""
    return {f[:-5] for f in os.listdir(os.path.join(HERE, "transit")) if f.endswith(".json")}


def check_timetables(entries, now):
    out = []
    found = {t["id"]: t for t in entries}
    for city in sorted(app_cities() - set(found)):
        out.append(problem("broken", f"no-city-{city}", f"no public transport for `{city}` in the last data release"))
    for city, t in sorted(found.items()):
        left = (datetime.date.fromisoformat(t["validTo"]) - now.date()).days
        if left < 0:
            out.append(problem("broken", f"expired-{city}", f"the timetables of `{city}` ended on {t['validTo']}"))
        elif left <= TIMETABLE_WARNING_DAYS:
            out.append(problem("stale", f"expires-{city}-{t['validTo']}", f"the timetables of `{city}` end on {t['validTo']}"))
    return out


def check_reused(catalog_url, now):
    """The data job lists in `reused.json` the files it could not build and took from an earlier release."""
    try:
        body, _ = http_get(urllib.parse.urljoin(catalog_url, "reused.json"))
    except Unusable as e:
        if e.code == "http-404":  # nothing was reused
            return []
        raise
    return [problem("stale", f"reused-{name}-{built}", f"`{name}` is still the one built on {built}: its source keeps failing in the data job")
            for name, built in sorted(as_json(body).items()) if age(built + "T00:00:00Z", now).days > REUSED_MAX_AGE_DAYS]


def check_catalog(body, now):
    c = as_json(body)
    if c.get("schema") != 1:
        raise Unusable("schema", f"catalog schema is {c.get('schema')!r}, the app reads 1")
    out = []
    regions = sum(1 for r in c.get("regions", []) if "assets" in r)
    if regions < 20 or "base" not in c:
        out.append(problem("broken", "regions", f"{regions} downloadable regions, base map {'present' if 'base' in c else 'missing'}"))
    for name in CATALOG_BLOCKS:
        block = c.get(name)
        if not block:
            out.append(problem("broken", f"no-{name}", f"no `{name}` block: that file was not built in the last data release"))
            continue
        for item in block if isinstance(block, list) else [block]:
            try:
                http_get(item["url"], first_bytes=16)
            except Unusable as e:
                out.append(problem("broken", f"file-{item['file']}-{e.code}", f"`{item['file']}` cannot be downloaded: {e}"))
    if c.get("transit"):
        out += check_timetables(c["transit"], now)
    out += check_reused(app_urls()["catalog"], now)
    version = str(c.get("catalogVersion", ""))
    days = age(version[:10] + "T00:00:00Z", now).days
    if days > CATALOG_MAX_AGE_DAYS:
        out.append(problem("stale", f"catalog-{version}", f"last data release is of {version}; the weekly data job may be failing"))
    return f"version {version}, {regions} regions", out


def check_bikes(body, _now):
    stations = as_json(body).get("data", {}).get("stations", [])
    fields = ("station_id", "num_vehicles_available", "num_docks_available")
    usable = sum(all(f in s for f in fields) for s in stations)
    if usable < 100:
        raise Unusable("few-stations", f"only {usable} of {len(stations)} stations have the fields the app reads")
    return f"{usable} stations", []


def check_renfe(body, now):
    data = as_json(body)
    stamp = data.get("header", {}).get("timestamp")
    if not stamp:
        raise Unusable("no-header", "no GTFS-RT header")
    out = []
    when = datetime.datetime.fromtimestamp(int(stamp), datetime.timezone.utc)
    if now - when > datetime.timedelta(hours=1):
        out.append(problem("stale", "old", f"last updated {when:%Y-%m-%d %H:%M} UTC"))
    return f"{len(data.get('entity', []))} entities", out


def check_photon(body, _now):
    features = as_json(body).get("features") or []
    if not features or len(features[0].get("geometry", {}).get("coordinates", [])) != 2:
        raise Unusable("no-result", "no usable result for a known city")
    return "answers", []


def feeds():
    """(name, who uses it, URL, check)."""
    u = app_urls()
    fuel = u["fuel"].rstrip("/") + "/"
    dgt = "https://nap.dgt.es/datex2/"
    return [
        ("DGT incidents", "app", u["incidents"], check_incidents),
        ("Fuel prices (diesel)", "app", fuel + "EstacionesTerrestres/FiltroProducto/4", check_fuel_prices),
        ("Fuel products", "app", fuel + "Listados/ProductosPetroliferos/", check_fuel_products),
        ("Map and data catalog", "app", u["catalog"], check_catalog),
        ("Bicing (Barcelona)", "app", u["bicing"], check_bikes),
        ("Bicimad (Madrid)", "app", u["bicimad"], check_bikes),
        ("Renfe trips", "app", u["renfe trip_updates"], check_renfe),
        ("Renfe vehicles", "app", u["renfe vehicles"], check_renfe),
        ("Renfe alerts", "app", u["renfe alerts"], check_renfe),
        ("Photon geocoder", "app (play)", u["photon"] + "/api/?q=Madrid&limit=1", check_photon),
        ("DGT fixed speed cameras", "weekly data job", dgt + "dgt/PredefinedLocationsPublication/radares/content.xml", check_radars),
        ("DGT traffic cameras", "weekly data job", dgt + "v3/dgt/DevicePublication/camaras_datex2_v37.xml", check_anchors),
        ("DGT message panels", "weekly data job", dgt + "v3/dgt/DevicePublication/vms_datex2_v37.xml", check_anchors),
        ("DGT speed-control report", "weekly data job",
         "https://www.dgt.es/conoce-el-estado-del-trafico/vigilancia-y-control/equipos-y-tramos-de-vigilancia/", check_dgt_report_page),
    ]


def run_feed(feed, get=http_get, wait=time.sleep):
    """Checks one feed; a broken one is tried again, so a hiccup does not raise an alert."""
    name, used_by, url, check = feed
    for attempt in range(ATTEMPTS):
        if attempt:
            wait(RETRY_WAIT_S)
        seen, problems, unchecked = "", [], False
        try:
            body, final = get(url)
            seen, problems = check(body, datetime.datetime.now(datetime.timezone.utc))
            asked, got = urllib.parse.urlsplit(url).hostname, urllib.parse.urlsplit(final).hostname
            # The app only follows a redirect to a host it has authorized. GitHub always moves release files to another host.
            if got != asked and asked != "github.com":
                problems = problems + [problem("broken", f"moved-{got}", f"redirects to another host: `{got}`")]
        except Unusable as e:
            on_github = os.environ.get("GITHUB_ACTIONS") == "true"
            if e.code == "network" and on_github and urllib.parse.urlsplit(url).hostname in UNREACHABLE_FROM_GITHUB:
                unchecked = True
            else:
                problems = [problem("broken", e.code, str(e))]
        except (AttributeError, IndexError, KeyError, TypeError, ValueError) as e:  # valid JSON or XML of another shape
            problems = [problem("broken", "shape", f"unexpected structure ({type(e).__name__}: {e})")]
        if not any(p["level"] == "broken" for p in problems):
            break
    return {"name": name, "used_by": used_by, "url": url, "seen": seen, "problems": problems, "unchecked": unchecked}


# ------------------------------------------------------------------------------------------------ results

def fingerprint(results):
    return " ".join(sorted(f"{r['name']}/{p['level']}/{p['code']}".replace(" ", "_") for r in results for p in r["problems"]))


def markdown(results):
    bad = [r for r in results if r["problems"]]
    lines = []
    if bad:
        lines += ["| Feed | Used by | Level | What happens |", "| --- | --- | --- | --- |"]
        for r in bad:
            for p in r["problems"]:
                detail = p["detail"].replace("|", "\\|").replace("\n", " ")
                lines.append(f"| [{r['name']}]({r['url']}) | {r['used_by']} | **{p['level']}** | {detail} |")
        lines.append("")
    good = [f"{r['name']} ({r['seen']})" for r in results if not r["problems"] and not r["unchecked"]]
    lines.append("Fine: " + (", ".join(good) if good else "none") + ".")
    unchecked = [r["name"] for r in results if r["unchecked"]]
    if unchecked:
        lines.append("\nNot checked (the server does not answer to GitHub's machines): " + ", ".join(unchecked) + ".")
    return "\n".join(lines)


def plan(results, issue):
    """What to do with the issue: (action, comment). `issue` is the open one ({"number", "body"}) or None."""
    now = fingerprint(results)
    if issue is None:
        return ("open", None) if now else ("nothing", None)
    if not now:
        return "close", "Every feed that could be checked is fine again.\n\n" + markdown(results)
    m = re.search(r"<!-- state: (.*?) -->", issue["body"] or "")
    if m and m.group(1) == now:
        return "nothing", None
    return "update", "The set of problems has changed.\n\n" + markdown(results)


def issue_body(results, run_url):
    levels = ("`broken`: the feed cannot be used. `stale`: the data is old. `changed`: it works, but differs from what was known; "
              "after reviewing it, update the known value in `scripts/check-feeds.py`.")
    return (f"{markdown(results)}\n\n{levels}\n\nThis text is kept up to date by the daily feed check ([run]({run_url})); "
            f"it comments when something changes and closes the issue when all is fine.\n\n<!-- state: {fingerprint(results)} -->\n")


def gh(*args, body=None):
    if body is not None:
        args += ("--body-file", "-")
    return subprocess.run(["gh", *args], input=body, text=True, check=True, stdout=subprocess.PIPE).stdout


def report(results):
    run_url = "{}/{}/actions/runs/{}".format(*(os.environ.get(k, "") for k in ("GITHUB_SERVER_URL", "GITHUB_REPOSITORY", "GITHUB_RUN_ID")))
    issues = json.loads(gh("issue", "list", "--label", LABEL, "--state", "open", "--json", "number,body", "--limit", "1"))
    issue = issues[0] if issues else None
    action, comment = plan(results, issue)
    print("issue:", action)
    if action == "open":
        gh("label", "create", LABEL, "--color", "d93f0b", "--description", "Problems found by the daily check of the online data", "--force")
        owner = os.environ.get("GITHUB_REPOSITORY_OWNER")
        print(gh("issue", "create", "--title", TITLE, "--label", LABEL, *(["--assignee", owner] if owner else []), body=issue_body(results, run_url)))
    elif action in ("update", "close"):
        number = str(issue["number"])
        gh("issue", "comment", number, body=comment)
        # The state is written after the comment: if the comment fails, the next run tries again.
        gh("issue", "edit", number, body=issue_body(results, run_url))
        if action == "close":
            gh("issue", "close", number)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="command", required=True)
    c = sub.add_parser("check")
    c.add_argument("--json")
    c.add_argument("--summary", help="append the result as Markdown to this file")
    r = sub.add_parser("report")
    r.add_argument("--json", required=True)
    args = ap.parse_args()
    if args.command == "report":
        with open(args.json, encoding="utf-8") as f:
            report(json.load(f))
        return
    with concurrent.futures.ThreadPoolExecutor(max_workers=7) as pool:
        results = list(pool.map(run_feed, feeds()))
    for x in results:
        print(f"{'PROBLEM' if x['problems'] else 'skipped' if x['unchecked'] else 'ok':8}{x['name']}: {x['seen']}")
        for p in x["problems"]:
            print(f"          {p['level']}: {p['detail']}")
    if args.json:
        with open(args.json, "w", encoding="utf-8") as f:
            json.dump(results, f, ensure_ascii=False, indent=1)
    if args.summary:
        with open(args.summary, "a", encoding="utf-8") as f:
            f.write("## Online data feeds\n\n" + markdown(results) + "\n")


if __name__ == "__main__":
    sys.exit(main())
