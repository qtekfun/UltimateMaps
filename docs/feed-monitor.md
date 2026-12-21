# Daily check of the online data

`.github/workflows/feeds.yml` runs `scripts/check-feeds.py` every day at 08:23 UTC (GitHub may start it later). It downloads each feed once, checks that it still has what the app reads, and keeps **one** issue with the label `feed-health`:

- opened, and assigned to the repository owner, when a problem appears (GitHub sends the notification);
- commented only when the set of problems changes, so a long outage is one notice and not one a day;
- commented and closed when everything is fine again.

A red run means that the monitor itself failed, not a feed. To run it by hand: *Actions > Online data feeds > Run workflow*, or `python3 scripts/check-feeds.py check` on a computer (about a minute, it only prints).

## What it checks

| Feed | Used by | Problems it finds |
| --- | --- | --- |
| DGT incidents | app | Few records, no road or coordinates, causes the app does not know, no V16 beacons, other DATEX II profile, old publication |
| Fuel prices (diesel) and products | app | Error, empty or short list, missing fields, unreadable prices, product ids gone or new |
| Map and data catalog | app | A missing block (cameras, chargers, zones, bikes, routes, transit), a file that does not download, a release older than 10 days, a transit city that is missing, timetables that ended or end within 7 days, a file reused for more than 16 days |
| Bicing, Bicimad, Renfe, Photon | app | Error, missing fields, old data |
| DGT speed cameras, traffic cameras, panels and report | weekly data job | Read with the parsers of `build-cameras.py`; the report link is searched like the job does |

The addresses are read from the Kotlin sources. When the weekly data job cannot build a file it publishes the previous one and says so in `reused.json`: one week is not reported, a source that fails again the next week is. Levels: `broken`, `stale`, `changed`. After reviewing a `changed` notice, update the known value at the top of the script (for example `DGT_PROFILE`).

## Limits

- **The fuel service is not checked from GitHub.** On 2026-12-21 every connection from its runners timed out (two runs), while a computer in Spain got all its answers. The run lists it as "not checked"; the script does check it when run on a computer.
- AEMET and TomTom are not checked: they need a personal key.
- It does not run the Kotlin parsers; it checks the fields they read.
- GitHub turns scheduled workflows off in public repositories after 60 days without activity.
