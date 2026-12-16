package io.github.connerkward.growingvillages;

import io.github.connerkward.growingvillages.GrowthModel.Addition;
import io.github.connerkward.growingvillages.GrowthModel.NetworkPosition;
import io.github.connerkward.growingvillages.GrowthModel.Rules;
import io.github.connerkward.growingvillages.GrowthModel.State;
import io.github.connerkward.growingvillages.GrowthModel.Step;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.TradeWithVillagerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.List;
import java.util.Map;

/**
 * The game-facing half of the engine: finds villages near players, earns background points once a minute, counts
 * villager trades as deliveries, and plans the steps the {@link GrowthBuilder} then lays and finishes.
 */
final class GrowthGlue {
    static final long MINUTE_TICKS = 1200L;
    static final int DISCOVER_TICKS = 100;
    private static int sinceMinute, sinceDiscover;

    private GrowthGlue() {}

    static void register() {
        NeoForge.EVENT_BUS.addListener(GrowthGlue::onTick);
        NeoForge.EVENT_BUS.addListener(GrowthGlue::onTrade);
        GrowthBuilder.register();
    }

    private static void onTick(ServerTickEvent.Post e) {
        if (!GrowthConfig.enabled()) return;
        MinecraftServer server = e.getServer();
        if (++sinceDiscover >= DISCOVER_TICKS) { sinceDiscover = 0; if (GrowthConfig.DISCOVER_VILLAGES.get()) discover(server); }
        if (++sinceMinute >= MINUTE_TICKS) { sinceMinute = 0; tickMinute(server); }
    }

    // ---- discovery ----

    /** Registers the village structures within ~48 blocks of each player. */
    static void discover(MinecraftServer server) {
        GrowthSavedData data = GrowthSavedData.get(server);
        boolean dirty = false;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            var reg = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
            TagKey<Structure> tag = TagKey.create(Registries.STRUCTURE, net.minecraft.resources.ResourceLocation.withDefaultNamespace("village"));
            int[][] ring = {{0, 0}, {32, 0}, {-32, 0}, {0, 32}, {0, -32}, {64, 0}, {-64, 0}, {0, 64}, {0, -64}};
            for (int[] o : ring) {
                BlockPos at = p.blockPosition().offset(o[0], 0, o[1]);
                for (var holder : reg.getTagOrEmpty(tag)) {
                    StructureStart start = level.structureManager().getStructureWithPieceAt(at, holder.value());
                    if (!start.isValid()) continue;
                    String id = level.dimension().location() + "@" + start.getChunkPos().x + "," + start.getChunkPos().z;
                    if (data.towns.containsKey(id)) continue;
                    BoundingBox bb = start.getBoundingBox();
                    int cx = (bb.minX() + bb.maxX()) / 2, cz = (bb.minZ() + bb.maxZ()) / 2;
                    Town t = new Town(id, level.dimension().location().toString(), cx, (bb.minY() + bb.maxY()) / 2, cz,
                            "Village " + Names.of(id), "");
                    data.towns.put(id, t);
                    data.state(id);
                    dirty = true;
                    GrowingVillages.LOG.info("village found: {} at {},{}", t.name(), cx, cz);
                }
            }
        }
        if (dirty) data.setDirty();
    }

    // ---- background ----

    static void tickMinute(MinecraftServer server) {
        GrowthSavedData data = GrowthSavedData.get(server);
        if (data.towns.isEmpty()) return;
        Rules rules = Rules.defaults();
        List<Addition> pool = GrowthModel.defaultPool();
        Map<String, NetworkPosition> pos = Network.positions(server, data.towns.values());
        boolean dirty = false;
        for (Town t : data.towns.values()) {
            double importance = GrowthModel.importance(pos.get(t.id()), rules.maxImportance());
            if (importance <= 0) continue;
            State s = data.state(t.id());
            long before = s.connectedTicks;
            GrowthModel.tickConnected(s, rules, MINUTE_TICKS, importance);
            List<Step> steps = GrowthModel.backgroundSteps(s, rules, importance, pool, 1);
            for (Step step : steps) {
                s.sites.add(GrowthModel.Site.planned(step.addition().id(), s.tier(rules, importance).ordinal()));
                GrowingVillages.LOG.debug("{} background step: {} ({} beds)", t.id(), step.addition().id(), step.beds());
            }
            if (s.connectedTicks != before || !steps.isEmpty()) dirty = true;
        }
        if (dirty) data.setDirty();
    }

    // ---- deliveries ----

    private static void onTrade(TradeWithVillagerEvent e) {
        if (!GrowthConfig.enabled() || GrowthConfig.TRADES_PER_DELIVERY.get() == 0) return;
        if (!(e.getEntity() instanceof ServerPlayer p)) return;
        MinecraftServer server = p.getServer();
        GrowthSavedData data = GrowthSavedData.get(server);
        Town t = GrowingVillagesApi.nearest(data, p.level().dimension().location().toString(), (int) e.getAbstractVillager().getX(), (int) e.getAbstractVillager().getZ(), 96);
        if (t == null) return;
        State s = data.state(t.id());
        if (s.frozen || s.razed) return;
        if (++s.tradeProgress >= GrowthConfig.TRADES_PER_DELIVERY.get()) {
            s.tradeProgress = 0;
            deliverTo(server, t.id());
        }
        data.setDirty();
    }

    static boolean deliverTo(MinecraftServer server, String townId) {
        GrowthSavedData data = GrowthSavedData.get(server);
        Town t = data.towns.get(townId);
        if (t == null || !GrowthConfig.enabled()) return false;
        State s = data.state(townId);
        Rules rules = Rules.defaults();
        NetworkPosition np = Network.positions(server, data.towns.values()).get(townId);
        Step step = GrowthModel.deliver(s, rules, GrowthModel.importance(np, rules.maxImportance()), GrowthModel.defaultPool(), server.overworld().getGameTime());
        data.setDirty();
        if (step != null) GrowingVillages.LOG.debug("{} delivery step: {} ({} beds)", townId, step.addition().id(), step.beds());
        return step != null;
    }

    static double importanceOf(MinecraftServer server, Town t) {
        GrowthSavedData data = GrowthSavedData.get(server);
        return GrowthModel.importance(Network.positions(server, data.towns.values()).get(t.id()), Rules.defaults().maxImportance());
    }
}
