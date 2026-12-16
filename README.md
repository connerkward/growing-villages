# Growing Villages

Villages that grow: trade with one and a construction site goes up; a day later it is a finished building with a bed.
NeoForge 1.21.1, MIT. Listing text in `publish/MODRINTH.md`.

Build: `./gw build` (JDK 21). The pure rules (`GrowthModel`, `GrowthPlan`, `ExtrasPlan`, `Network.proximity`) have JUnit tests.

API for other mods: `GrowingVillagesApi.foundTown(level, center, style, founderUuid)` (idempotent within `minTownSpacing`, returns the town id), `deliver(server, townId)`, `townAt(level, pos, radius)`.
