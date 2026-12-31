# Card value tracker

Look up Pokémon card values and follow your own collection. A collection is saved only on the device it is used on, never here.

- `index.html`: the whole app, as one page
- `version.json`: tells the Android app which page is newest, with a checksum
- `tools/japan.py` and `.github/workflows/japan.yml`: once a day, save the Japanese card list and prices on the `data` branch
- `card-value-tracker.apk`: the Android app (Android 8 or newer). It checks this repository and updates its own page.
- `android/`: the Android app's source, without the signing key

To release a change: raise `VERSION` in `index.html`, then put the same number and the new SHA-256 checksum of `index.html` in `version.json`.

Prices: CardDex and TCGCSV, from TCGplayer and Cardmarket, and PokeInvest. Unofficial fan tool, not linked to The Pokémon Company.
