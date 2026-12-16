# Changelog

## 0.2.0 (NeoForge 1.21.1)
Villages grow by themselves; other mods can drive growth (MM-D537).
- Self growth: every village gains a growth step every `selfGrowthDaysPerStep` in-game days (default 2) with no player and no other mod. A long absence catches up at most `maxPendingSteps` (default 3) steps.
- API: `GrowingVillagesApi.addGrowth` (growth sources, capped per source per day by `sourceCapPerDay`), `VillageGrowthEvent` (cancel or rescale), `registerGraphProvider` / `TradeGraphProvider` (any mod supplies its trade or road graph). Caravan Roads is now one such provider; the proximity graph is the fallback.
- Villager trades are a smaller source: each batch of `tradesPerDelivery` trades adds `tradeGrowth` (default 0.5) points instead of a full delivery.
- Contracts and Crates 0.1.1+ adds growth to the destination village on every delivered crate.

## 0.1.1 (NeoForge 1.21.1)
- Towns keep a bed, resident and guard tally; other mods add settled people through `GrowingVillagesApi.addResidents`. `/growingvillages status` shows them.

## 0.1.0 (NeoForge 1.21.1)
First public beta.
- Trades in a village count as deliveries; each lays a construction site that finishes after one in-game day or when players leave and return.
- Background growth for villages with neighbours (or a Caravan Roads link).
- Additive tiers: camp, palisade and wooden watchtower, stone wall, gate and tower, market quarter, with fields outside the walls and a bed on every step.
- Player-built blocks protected by a three block margin.
- `/growingvillages` commands, config file, `GrowingVillagesApi` for other mods.
