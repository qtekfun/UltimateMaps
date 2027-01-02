# UltimateMaps

An Android maps and navigation app that is **offline and private**: map, search and routes are computed on the device, with no accounts and no telemetry (the F-Droid build has no live traffic; the optional `play` build can show it with your own TomTom key). It works without Google Play Services. Free software (GPLv3).

[![CI](https://github.com/alforjadigital/UltimateMaps/actions/workflows/ci.yml/badge.svg)](https://github.com/alforjadigital/UltimateMaps/actions/workflows/ci.yml)
[![Latest release](https://img.shields.io/github/v/release/alforjadigital/UltimateMaps?sort=semver)](https://github.com/alforjadigital/UltimateMaps/releases/latest)

<p align="center">
  <a href="https://github.com/alforjadigital/UltimateMaps/releases/latest"><img src="https://raw.githubusercontent.com/rubenpgrady/get-it-on-github/refs/heads/main/get-it-on-github.png" alt="Get it on GitHub" height="80"></a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/alforjadigital/UltimateMaps"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="80"></a>
</p>

> **Status: 1.1.0.** The app is young: it has been road-tested only by its author and some parts are not finished (see below).  See [`CHANGELOG.md`](CHANGELOG.md) for what exists and what is missing, and [`docs/mvp-plan.md`](docs/mvp-plan.md) for the plan.

## What it does today

- Offline vector map (MapLibre Native + PMTiles), light and dark theme, OpenStreetMap attribution.
- Region downloads from the "Maps" screen (resumable, verified with SHA-256); offline mode.
- Offline search for places and addresses (core from [CoMaps](https://codeberg.org/comaps/comaps), running in its own process so a crash cannot take the app down).
- Route preview by car, on foot or by bike, with up to 5 stops.
- **Petrol stations (optional, off by default):** choose the fuels in Settings (LPG, petrol, diesel, CNG…), see the price over each station on the map, tap one to go there or add it as a stop. Prices come from the Spanish Ministry for the Ecological Transition (unofficial).
- **Speed cameras and traffic (optional, off by default, one switch per category):** fixed cameras and average-speed sections, stretches where the DGT says mobile radars may operate (never exact points), live traffic incidents and V16 beacons, on the map and as spoken alerts ahead. Data from the DGT (CC BY) and OpenStreetMap (ODbL); traffic is downloaded only when you turn it on and never with your position. Informational and possibly out of date.
- **Turn-by-turn navigation with voice:** turn banner, lanes, speed limit, arrival time, night and glove modes, a route simulator, and voice guidance in English, Spanish, Catalan, Galician, French, German, Portuguese and Italian.
- Saved places and lists, with GPX and KML import and export.
- **Backup and restore of the settings** (Settings): save your preferences and the list of installed maps to a file (or everything, with your places, in one ZIP) and restore them on a new phone. No locations or credentials in the settings file; switches that start a download are not turned on by a restore.
- Opens Google Maps, Apple Maps, Waze and `geo:` links.
- **Languages:** the screens are translated into English, Spanish, Catalan, Galician, Basque, French, German, Portuguese and Italian (Android 13 and later: Settings, System, Languages, App languages). Basque has no spoken guidance yet (English is spoken). The translations of the languages other than Spanish and English have not been reviewed by native speakers; fixes are welcome (see `docs/decisions.md`, 2026-10-09, multilanguage).

## What it does not do (yet)

Motorcycle profile and curvy routes, Nextcloud sync. Android Auto is an experiment, only in the `play` build: it works in a real car, but Android Auto only shows it when it is installed as if from Google Play. Long routes (hundreds of kilometres across many regions) take 20 to 40 seconds to calculate, and can return "route not found" when the regions along the way are not installed. See `docs/mapas-05-roadmap.md`.

## Data

Map data (OpenStreetMap, ODbL) is downloaded by region from [`ultimate-maps-data`](https://github.com/alforjadigital/ultimate-maps-data). Spain is built every week; other countries are built by hand when needed (China is available: `docs/phase2/china.md`). The app does not connect to anything until you open "Mapas" ("Maps") or download a region.

## Building

Requirements: JDK 21, Android SDK (platform 37), NDK 28.2.13676358, CMake 3.31.6, Git, Python 3 and `jq`.

```sh
git clone https://github.com/alforjadigital/UltimateMaps.git && cd UltimateMaps
git submodule update --init third_party/comaps
scripts/comaps-prepare.sh            # once: ~2 GB, needs network and PyPI
./gradlew assembleFossDebug -Dorg.gradle.workers.max=2
./gradlew test                       # 267 JVM tests; they do not need the submodule
```

The native build needs quite a lot of RAM; with little, use `-Dorg.gradle.workers.max=2` and avoid LTO.

## Documentation

Start with [`docs/mapas-README.md`](docs/mapas-README.md). Decisions and their reasons are in [`docs/decisions.md`](docs/decisions.md); spike results in [`docs/spike-informe.md`](docs/spike-informe.md); how to cut a release in [`RELEASING.md`](RELEASING.md); dependency licences in [`LICENSES.md`](LICENSES.md); privacy in [`PRIVACY.md`](PRIVACY.md).

## Licence

GPL-3.0-or-later, see [LICENSE](LICENSE). As an additional permission under section 7 of the GPL, you may combine UltimateMaps with the Google Play services libraries that the `play` build uses, and distribute the result. It uses CoMaps code (Apache-2.0, compatible) and OpenStreetMap data © OpenStreetMap contributors (ODbL).
