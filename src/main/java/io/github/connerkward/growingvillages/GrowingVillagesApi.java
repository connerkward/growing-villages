package io.github.connerkward.growingvillages;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;

import java.util.Optional;

/**
 * Entry points for other mods (a founder add-on, a trade mod). All server side; call from the server thread.
 */
public final class GrowingVillagesApi {
    private GrowingVillagesApi() {}

    /**
     * Starts a town at {@code center}: tier 0 (camp), marked founded by {@code founder} (may be null). {@code style} is a
     * template pool prefix such as {@code "minecraft:village/plains/"}; null or empty picks one from the biome. Idempotent:
     * within {@code minTownSpacing} blocks of an existing town that town's id is returned and nothing is made.
     * Returns the town id.
     */
    public static String foundTown(ServerLevel level, BlockPos center, String style, java.util.UUID founder) {
        GrowthSavedData data = GrowthSavedData.get(level.getServer());
        String dim = level.dimension().location().toString();
        int spacing = GrowthConfig.SPEC.isLoaded() ? GrowthConfig.MIN_TOWN_SPACING.get() : 96;
        Town near = nearest(data, dim, center.getX(), center.getZ(), spacing);
        if (near != null) return near.id();
        String st = style == null || style.isEmpty() ? styleFor(level, center) : style;
        Town t = new Town("camp@" + dim + "@" + center.getX() + "," + center.getZ(), dim, center.getX(), center.getY(), center.getZ(),
                "Camp " + Names.of(dim + center.getX() + center.getZ()), st, founder == null ? "" : founder.toString());
        data.towns.put(t.id(), t);
        data.state(t.id());
        data.setDirty();
        GrowingVillages.LOG.info("town founded: {} ({}) style {} founder {}", t.name(), t.id(), t.style(), founder);
        return t.id();
    }

    /** Registers a camp with a given name (admin command); same rules as {@link #foundTown}. */
    public static Town registerCamp(ServerLevel level, BlockPos pos, String name) {
        GrowthSavedData data = GrowthSavedData.get(level.getServer());
        String id = foundTown(level, pos, null, null);
        Town t = data.towns.get(id);
        if (t != null && t.founded() == false && t.id().startsWith("camp@") && !t.name().equals(name) && t.x() == pos.getX() && t.z() == pos.getZ()) {
            t = new Town(t.id(), t.dim(), t.x(), t.y(), t.z(), name, t.style(), t.founder());
            data.towns.put(t.id(), t);
            data.setDirty();
        }
        return t;
    }

    /**
     * Records people settled in a town by another mod (a founder's settlers): {@code villagers} new residents, {@code guards}
     * stationed defenders, and {@code beds} the caller built for them. Returns false for an unknown town.
     */
    public static boolean addResidents(MinecraftServer server, String townId, int villagers, int guards, int beds) {
        GrowthSavedData data = GrowthSavedData.get(server);
        if (!data.towns.containsKey(townId)) return false;
        GrowthModel.State s = data.state(townId);
        s.residents += Math.max(0, villagers);
        s.guards += Math.max(0, guards);
        s.beds += Math.max(0, beds);
        data.setDirty();
        return true;
    }

    /** {residents, guards, beds} of a town, or null when unknown. */
    public static int[] population(MinecraftServer server, String townId) {
        GrowthSavedData data = GrowthSavedData.get(server);
        if (!data.towns.containsKey(townId)) return null;
        GrowthModel.State s = data.state(townId);
        return new int[] {s.residents, s.guards, s.beds};
    }

    /** One completed delivery for the town: a growth point now, and a construction site. False if unknown or frozen. */
    public static boolean deliver(MinecraftServer server, String townId) {
        return GrowthGlue.deliverTo(server, townId);
    }

    /**
     * Growth source: adds {@code amount} growth points (a delivery is 1.0) to the village nearest {@code pos}
     * (within the {@code sourceTownRadius} config). {@code sourceId} names your mod ("my_mod" or "my_mod:crates"); each
     * source can add at most {@code sourceCapPerDay} points per village per in-game day. A {@link VillageGrowthEvent}
     * is posted first and may cancel or rescale it. Returns the points accepted (0 when no village is near, the cap
     * is used up, the village is frozen, or growth is switched off).
     */
    public static double addGrowth(ServerLevel level, BlockPos pos, double amount, String sourceId) {
        int radius = GrowthConfig.SPEC.isLoaded() ? GrowthConfig.SOURCE_TOWN_RADIUS.get() : 128;
        Optional<Town> t = townAt(level, pos, radius);
        return t.isEmpty() ? 0 : GrowthGlue.addGrowth(level.getServer(), t.get().id(), amount, sourceId);
    }

    /** As {@link #addGrowth(ServerLevel, BlockPos, double, String)}, for a town id you already hold (from {@link #foundTown} or {@link #townAt}). */
    public static double addGrowth(MinecraftServer server, String townId, double amount, String sourceId) {
        return GrowthGlue.addGrowth(server, townId, amount, sourceId);
    }

    /**
     * Graph provider: supply your trade or road graph (links, network size, importance) for villages. Call once at
     * startup (a later call with the same {@link TradeGraphProvider#id()} replaces the earlier one). Villages your
     * provider leaves out fall through to the next provider and then to the built-in proximity graph.
     */
    public static void registerGraphProvider(TradeGraphProvider provider) {
        Network.register(provider);
    }

    /** The town within {@code radius} blocks of the position, if any. */
    public static Optional<Town> townAt(ServerLevel level, BlockPos pos, int radius) {
        return Optional.ofNullable(nearest(GrowthSavedData.get(level.getServer()), level.dimension().location().toString(), pos.getX(), pos.getZ(), radius));
    }

    /** The vanilla village building set that fits the biome at the position, as a template pool prefix. */
    public static String styleFor(ServerLevel level, BlockPos pos) {
        var biome = level.getBiome(pos);
        String set = biome.is(BiomeTags.IS_TAIGA) ? "taiga" : biome.is(net.minecraft.tags.BiomeTags.IS_SAVANNA) ? "savanna"
                : biome.is(net.minecraft.world.level.biome.Biomes.DESERT) || biome.is(net.minecraft.tags.BiomeTags.IS_BADLANDS) ? "desert"
                : biome.is(net.minecraft.world.level.biome.Biomes.SNOWY_PLAINS) || biome.is(net.minecraft.world.level.biome.Biomes.SNOWY_TAIGA) ? "snowy" : "plains";
        return "minecraft:village/" + set + "/";
    }

    static Town nearest(GrowthSavedData data, String dim, int x, int z, int radius) {
        Town best = null;
        long bestD = (long) radius * radius;
        for (Town t : data.towns.values()) {
            if (!t.dim().equals(dim)) continue;
            long dx = t.x() - x, dz = t.z() - z, d = dx * dx + dz * dz;
            if (d <= bestD) { bestD = d; best = t; }
        }
        return best;
    }
}
