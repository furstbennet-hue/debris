# NoDebris – Paper 26.2

Verhindert natuerlich generiertes Ancient Debris im Nether: neu generierte Chunks und (beim ersten Laden)
bereits vorhandene Chunks bekommen statt Ancient Debris Netherrack.

Bleibt unveraendert: Netherite / Netherite-Scrap / Ancient Debris als Item, Crafting, Kisten-Loot,
von Spielern platzierte Bloecke (in bereits geprueften Chunks).

## Bauen
`gradle build` (JDK 25) -> `build/libs/NoDebris-1.0.0.jar` in `plugins/`. Oder per GitHub Actions.

## Befehle (OP)
`/nodebris reload` · `/nodebris scan` (geladene, noch ungepruefte Chunks pruefen) · `/nodebris stats`
