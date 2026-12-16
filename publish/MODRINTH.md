# Modrinth listing: Growing Villages

Field values for the project and version forms (the upload script reads `publish.json`).

## Project
- Title: Growing Villages
- Slug: `growing-villages`
- Categories: game-mechanics, worldgen
- Environment: client_side optional, server_side required
- License: MIT
- Source and issues: https://github.com/connerkward/growing-villages
- Icon: `publish/icon.png`

## Version form
- Version `0.1.0`; type: beta
- Loader NeoForge; game version 1.21.1
- Dependencies: Caravan Roads (optional)

## Description (markdown body)

Come back to a village and find it bigger.

**Growing Villages** makes villages grow while you play. Trade with a village and a construction site goes up at once: a cleared plot, a stone outline, scaffolding and lanterns. A day later (or as soon as you walk away and come back) the site is a finished building with a bed in it. Villages that sit near other villages keep growing slowly in the background, so the places you leave behind change.

## How a village grows
- **Deliveries, right now.** Every four completed trades in a village is one delivery. One delivery is one growth point and one visible construction site. Other mods can deliver through the API or `/growingvillages step`.
- **Connection, slowly.** A village with neighbours earns points over game days. The bigger and better connected the network it sits in, the faster it earns. With Caravan Roads installed, its road graph decides what is connected.
- **Tiers only add.** Camp, then palisade and a wooden watchtower, then a stone wall with a gate and a stone tower, then a market quarter. Old layers stay; the stone tower stands next to the wooden one. A tier fills out before the next begins.
- **A bed on every step.** Walls, towers and fields come with a house, so the village always has room for more people. Food is not a gate.
- **Fields outside the walls.**
- **Your builds are safe.** Growth keeps three blocks away from anything you placed. Plain dirt does not count, so landscaping never blocks a village.
- **Buildings match the village.** New houses come from the village's own template pools, so a desert village grows desert houses and a modded village grows its own style.

## Commands
`/growingvillages towns`, `status`, `sites` for everyone. Operators: `step` (grant one delivery), `finish` (finish laid sites now), `freeze` and `resume` (stop or restart a village), `found <name> [pos]` (admin and debug: start a camp that will grow). Mods start towns through `GrowingVillagesApi.foundTown`; the mod itself gives players no way to found one.

## Config
`config/growingvillages-common.toml`: `enabled`, `discoverVillages`, `maxGroundRange`, `linkRange` (blocks), `tradesPerDelivery` (0 turns trade deliveries off).

## Requirements
- Minecraft 1.21.1, NeoForge. Nothing else.
- Works on a server alone; players do not need it installed.
- Optional: Caravan Roads, for the real road network.

## Good to know
- A village is registered when a player first comes near it.
- Raids, decay and razed villages are not part of this mod; it keeps the data they would need.
