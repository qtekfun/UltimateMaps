# Google Play

How the `play` build (`com.alforjadigital.ultimatemaps.play`) goes to Google Play, first to the **internal testing** track. The GitHub releases and F-Droid do not change.

**Why:** Android Auto only shows a navigation app whose origin it trusts, and Google Play is that origin. Internal testing reaches up to 100 invited people, has no review for cars and does not need the 12 testers during 14 days that Google asks of new personal accounts before publishing for everybody. Whether it is enough on GrapheneOS has **not been tested**.

## The bundle

```sh
UM_UPLOAD_KEYSTORE=<upload key .jks> UM_UPLOAD_PASS_FILE=<file with its password> scripts/play-bundle.sh
```

It leaves `build/google-play/UltimateMaps-<version>-play.aab`. Every upload needs a higher `versionCode` than the one before, so a new `appVersion` (see `RELEASING.md`).

**Keys.** Three different ones:

| Key | Signs | Where it is |
|---|---|---|
| Project key | GitHub releases | GitHub secrets and the owner's copy. **It is not given to Google.** |
| Upload key | The bundle, so that Google knows who sends it | The owner's computer. If it is lost, Google can reset it. |
| App signing key | What the phone installs from Play | Made and kept by Google (the default of a new app) |

So the Play version and the `-play.apk` of GitHub have different signatures: to go from one to the other, export everything, uninstall, install and import. The signing key can only be changed before the first release to open testing or production.

**Checked in every new kind of bundle:** the search core opens its data inside the installed package and needs it **uncompressed** in the base APK; the languages are not split; libraries are aligned to 16 KB. To repeat it, `bundletool build-apks` with the device specification of a phone and `unzip -v` on `base-master.apk`.

## Every later release goes by itself

The first bundle was sent by hand, as Google requires. From then on, the last step of `release.yml` builds the bundle, signs it with the upload key and sends it with `scripts/play-upload.py` and the release notes of `fastlane/metadata`: to **internal testing** and, once a person has released a first version in **closed testing** (the *Alpha* track that every app has), there too. It also keeps the bundle in the GitHub release. It never touches open testing or production. Without the secrets it sends nothing, and if Google refuses, the GitHub release is already out.

| Secret | What it is |
|---|---|
| `PLAY_UPLOAD_KEYSTORE_BASE64`, `PLAY_UPLOAD_PASSWORD` | The upload key. Google can reset it if it leaks. |
| `PLAY_SERVICE_ACCOUNT_JSON` | The key of a Google Cloud service account, with the Google Play Android Developer API enabled. In *Users and permissions* it is invited to this app only, with permission to release to testing tracks and nothing else. |

Until the app is published for the first time, Google may take only **drafts** through the API. The script then leaves a draft and warns: open it in the Play Console and roll it out.

## Steps in the Play Console, the first time

1. **Create app:** name `UltimateMaps`, default language Spanish (Spain), app, **paid**: a paid app can become free later, never the other way round, and internal testers do not pay.
2. **Test and release > Testing > Internal testing > Create new release.** Keep the signing key that Google offers. Upload the `.aab`. Android Auto turns on by itself: the bundle declares it.
3. **Release notes:** the ones below.
4. **Testers:** a list with the Google account used in the Play Store of the phone. Save, publish the release and copy the link.
5. **On the phone:** export everything, uninstall the `-play` version of GitHub, open the link, accept and install **from the Play Store app**.

The console may ask for some of the forms below already at this point; the rest are needed before closed testing, open testing or production.

## Store listing

The descriptions in `fastlane/metadata` are for the F-Droid build, which has no Android Auto and no traffic. These are for Play. Icon, feature graphic and screenshots: `fastlane/metadata/android/en-US/images` (screenshots are in the language they were taken in).

### Español

**Descripción breve** (80 como máximo): `Mapas, búsqueda y navegación sin conexión. Sin cuentas, anuncios ni rastreo.`

**Descripción completa:**

> UltimateMaps es una app de mapas y navegación que funciona sin conexión. El mapa, la búsqueda y las rutas se calculan en tu teléfono: sin cuentas, sin anuncios, sin analítica y sin telemetría.
>
> • Mapa sin conexión, con tema claro y oscuro. Descarga solo las regiones que necesitas.
> • Búsqueda de lugares y direcciones sin conexión.
> • Rutas en coche, a pie o en bici, con hasta cinco paradas.
> • Navegación giro a giro con voz, carriles y límites de velocidad.
> • Android Auto: tu mapa, la búsqueda y la navegación en la pantalla del coche.
> • Sitios guardados y listas, con importación y exportación GPX y KML.
>
> Opcional, y apagado hasta que tú lo actives: precios de gasolineras, radares fijos e incidencias de la DGT, zonas de bajas emisiones, avisos de AEMET y tráfico en tiempo real con tu propia clave de TomTom.
>
> Los mapas se generan para España. Las rutas muy largas entre muchas regiones pueden tardar unos segundos en calcularse. La información de radares, tráfico y precios puede estar incompleta o desactualizada: respeta siempre las señales.
>
> Software libre (GPL-3.0-or-later). Datos de mapas © colaboradores de OpenStreetMap (ODbL).

**Notas de la versión:** `Primera versión en Google Play, con Android Auto. Es una versión de prueba: cuéntanos qué falla.`

### English

**Short description:** `Offline maps, search and navigation. No accounts, no ads, no tracking.`

**Full description:**

> UltimateMaps is a map and navigation app that works offline. The map, the search and the routes are computed on your phone: no accounts, no ads, no analytics and no telemetry.
>
> • Offline map with light and dark themes. Download only the regions you need.
> • Offline search for places and addresses.
> • Routes by car, on foot or by bike, with up to five stops.
> • Turn-by-turn navigation with voice, lanes and speed limits.
> • Android Auto: your map, search and navigation on the car screen.
> • Saved places and lists, with GPX and KML import and export.
>
> Optional, and off until you turn it on: fuel prices, fixed speed cameras and incidents published by the Spanish traffic authority, low-emission zones, weather warnings, and live traffic with your own TomTom key.
>
> Maps are built for Spain. Very long routes across many regions can take a while to calculate. Cameras, traffic and prices may be incomplete or out of date: always follow the road signs.
>
> Free software (GPL-3.0-or-later). Map data © OpenStreetMap contributors (ODbL).

**Release notes:** `First version on Google Play, with Android Auto. It is a test version: tell us what fails.`

## Forms (App content)

Drafts taken from `PRIVACY.md` and the code. The owner answers them and is responsible for them: read each question again, since Google changes the wording.

- **Privacy policy:** `https://alforjadigital.com/apps/maps/privacidad/` (English: `https://alforjadigital.com/en/apps/maps/privacy/`). The app links to it in *Settings > About*.
- **Ads:** no. **Access to the app:** everything is available without an account; the traffic and the weather warnings need the user's own free key.
- **Target audience:** 18 and over is the simplest answer; the app is not aimed at children.
- **Category:** Maps & Navigation.
- **Health apps:** no health features. The physical activity permission is only a hint, while a public-transport trip is followed, of whether the user is already in the vehicle. Google may still object to it: if so, removing the permission only loses that hint.
- **Location:** only while the app or a navigation started by the user is in use. The app does not ask for background location (`ACCESS_BACKGROUND_LOCATION`).
- **Data safety** (not needed while the app is only in internal testing): no accounts, analytics or advertising. To declare as optional and needed for a function: the text of a search and an **approximate** area (about 1 km) sent to Photon when the online search is on, and the map squares (about 40 km) of a planned route sent to TomTom when the traffic is on. Exact position, saved places and history do not leave the phone. Everything travels encrypted (HTTPS).
- **Foreground services** (Google asks for a short video of each):
  - `location`: turn-by-turn navigation, or a public-transport trip, that the user starts and that goes on with the screen off, with a notification to stop it. If interrupted, the user stops getting directions on the way.
  - `dataSync`: download of a map region that the user has just asked for, with progress and a pause button in the notification. If interrupted, a large download has to be resumed by hand.

## Before going beyond internal testing

- Screenshots of the car screen, and the quality review for cars.
- With a new personal account, 12 testers during 14 days in closed testing.
- Decide on the physical activity permission (above).
