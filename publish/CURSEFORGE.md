# CurseForge listing: Growing Villages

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
- Version `0.2.0`; type: beta
- Loader NeoForge; game version 1.21.1
- Dependencies: Caravan Roads (optional)

## Description (markdown body)

Villages grow by themselves.

**Growing Villages** gives every village a future. Leave one alone and, every couple of days, a construction site goes up: a cleared plot, a stone outline, scaffolding and lanterns. A day later it is a finished building with a bed in it. A camp becomes a palisade, then a walled town, then a market quarter. Come back after a while and the place is bigger.

<!-- gallery -->

## What speeds a village up
- **Contracts and Crates.** Every crate you deliver to a village makes it grow.
- **Trade.** Completed villager trades add a little growth, and a lot of them add up.
- **Roads and neighbours.** A village joined to others, by the roads of a road mod such as Caravan Roads or simply by having neighbours, grows faster the better connected it is.

## How it plays
- **No setup, no chores.** Nobody has to stand by. A village is noticed once you first come near it, and from then on it keeps growing on its own.
- **Tiers add, never replace.** Camp, then a palisade with a wooden watchtower, then a stone wall with a gate and a stone tower, then a market quarter. Old layers stay.
- **Room for more people.** Walls, towers and fields come with a house and a bed.
- **Your builds are safe.** Growth keeps three blocks clear of anything you placed.
- **Houses match the village.** A desert village grows desert houses, and a modded village grows its own.
- **No flood after a long absence.** A village you left for a long time catches up a few buildings, not a whole town.

## Getting started
Just play. `/growingvillages towns`, `status` and `sites` show what is growing. How fast a village grows by itself, and how much each source can add per day, is set in the config.

## Works with
- **Contracts and Crates:** delivered crates grow the destination village.
- **Caravan Roads:** its road network decides how well connected a village is.
- **Recruits: Founder Villager:** a camp founded there keeps growing here.
- **Mod authors:** a small API lets your mod add growth to villages or supply its own trade graph.

## Requirements
Minecraft 1.21.1 and NeoForge. Nothing else. It works on a server alone, and players do not need it installed.
