# Opening hours of the supermarket chains

OpenStreetMap knows the hours of about one supermarket in three. The chains publish theirs, and [All the Places](https://www.alltheplaces.xyz) collects them from their websites (data under CC0 1.0; read on 2026-12-27 at the project's site and repository).

## What was measured (2026-12-27, region of Madrid)
- 580 of 1829 supermarkets of the map have hours in OpenStreetMap (32 %). With those of the chains, 1161 (63 %).
- Both sources disagree in 170 of the 322 places where both speak.
- Chains with hours: Ahorramas, Aldi, Condis, Consum, Dia, Gadis (half of its shops), Lidl, Mercadona and Supercor, 8598 shops in all. Without hours at the source: Alcampo, BonPreu, Carrefour, Coviran and Plusfresc.
- No source has the public holidays, and the app says so.

## The file
`shops-es.bin`, written weekly by `scripts/build-shops.py` in the data repository and listed as `shops` in the catalog. Layout in the script. A chain is left out, not published by halves, when it was asked more than 60 days ago or gives fewer than 50 shops with hours; hours that the app could not read are left out too.

## On the phone
- `:core-shops` reads it. A place takes the hours of the chain when its name is that of the chain and the chain has a shop within 150 m. "Bar del Día" and "Parking Lidl" do not count.
- They win over OpenStreetMap while they are less than 90 days old. After that they only fill a gap. The card names the chain and the day.
- **No connection of its own:** the file is downloaded right after the app has read the catalog of maps for another reason, so nothing is requested at start-up although the switch (*Settings > Maps and network*) is on by default.
- **"Open now"** appears for categories of places one goes to while they are open. It asks the engine for 100 places instead of 20, and says how many were left out because nobody knows their hours.
