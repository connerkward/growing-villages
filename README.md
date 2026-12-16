# Growing Villages

Villages grow by themselves: every couple of in-game days a construction site goes up, and a day later it is a finished
building with a bed. Other mods can speed a village up through a small API (Contracts and Crates deliveries, trade, a road
graph). It stands on its own; nothing else is needed.
NeoForge 1.21.1, MIT. Listing text in `publish/MODRINTH.md`.

Build: `./gw build` (JDK 21). The pure rules (`GrowthModel`, `GrowthPlan`, `ExtrasPlan`, `Network`) have JUnit tests.

## How growth is earned

Growth points come from four places and all add together; every whole point is one growth step (tier rules, additive-only,
a bed every step, three-block player-build margin as before).

| Source | Points | Needs |
|---|---|---|
| Self growth | 1 per `selfGrowthDaysPerStep` in-game days (default 2) | nothing; no player, no network. Earned-but-unbuilt steps are capped at `maxPendingSteps` (3), so a long absence catches up a little, never a flood. |
| Network | days connected x 0.25 x importance | a trade graph (default: towns within `linkRange` of each other; Caravan Roads or any registered provider) |
| Sources (API) | whatever the source adds, at most `sourceCapPerDay` (4) per source per village per day | another mod calling `addGrowth` |
| Villager trades | `tradeGrowth` (0.5) per `tradesPerDelivery` (4) trades | a player trading in the village |

A village is registered when a player first comes within ~100 blocks (or a mod founds a camp); from then on it grows
whether or not anyone is near. Buildings are laid when chunks can be loaded; steps wait as planned sites until then.

## API for other mods

All server side, on the server thread. Soft-depend on `tradewind_growing_villages` (`ModList.isLoaded`) or call by reflection.

```java
import io.github.connerkward.growingvillages.*;

// 1. A growth source: a completed crate, a finished quest, a boat docking...
double added = GrowingVillagesApi.addGrowth(level, hubPos, 1.0, "my_mod");   // village nearest hubPos; returns points accepted
// or by town id: GrowingVillagesApi.addGrowth(server, townId, 0.25, "my_mod:ferry");

// 2. Listen to (cancel or rescale) every source, including the built-in "trade" one.
NeoForge.EVENT_BUS.addListener((VillageGrowthEvent e) -> {
    if (e.getSourceId().equals("my_mod") && isNight()) e.setAmount(e.getAmount() * 0.5);
});

// 3. A graph provider: tell Growing Villages how well connected each village is on YOUR trade/road graph.
GrowingVillagesApi.registerGraphProvider(new TradeGraphProvider() {
    public String id() { return "my_mod_routes"; }
    public Map<String, GrowthModel.NetworkPosition> positions(MinecraftServer server, Collection<Town> towns) {
        Map<String, GrowthModel.NetworkPosition> out = new HashMap<>();
        for (Town t : towns) if (myGraph.has(t)) // links, network size, routes through, harbour, landmark
            out.put(t.id(), new GrowthModel.NetworkPosition(myGraph.links(t), myGraph.size(t), 0, false, false));
        return out; // towns left out fall through to the next provider, then to the built-in proximity graph
    }
});
```

- `foundTown(level, center, style, founderUuid)`: start a camp (idempotent within `minTownSpacing`); `addResidents(server, townId, villagers, guards, beds)`; `population(...)`; `townAt(level, pos, radius)`; `deliver(server, townId)` = one point and a visible construction site now (not capped).
- Source ids: use your mod id, optionally `:suffix`. Each id has its own per-day cap per village. The cap does not apply to `deliver`.
- Providers are asked highest `priority()` first (default 0, ties in registration order); a provider that throws is skipped. Registering the same `id()` again replaces the earlier one.
- Built in: Caravan Roads (reflection, no dependency) is registered as a provider when installed.
- Contracts and Crates 0.1.1+ calls `addGrowth(level, hubPos, 1.0, "contracts_and_crates")` on every delivered crate.

Config (`growingvillages-common.toml`): `selfGrowthDaysPerStep`, `maxPendingSteps`, `sourceCapPerDay`, `tradeGrowth`, `sourceTownRadius`, `tradesPerDelivery`, `linkRange`, `discoverVillages`.
