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
        Network.registerBuiltIns();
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

    static final int MAX_SITES = 6; // planned + laid sites a town may hold; more steps wait

    static void tickMinute(MinecraftServer server) {
        GrowthSavedData data = GrowthSavedData.get(server);
        if (data.towns.isEmpty()) return;
        Rules rules = GrowthConfig.rules();
        Map<String, NetworkPosition> pos = Network.positions(server, data.towns.values());
        boolean dirty = false;
        for (Town t : data.towns.values()) {
            double importance = GrowthModel.importance(pos.get(t.id()), rules.maxImportance());
            State s = data.state(t.id());
            long before = s.connectedTicks, selfBefore = s.selfTicks;
            GrowthModel.tickConnected(s, rules, MINUTE_TICKS, importance);
            GrowthModel.tickSelf(s, rules, MINUTE_TICKS, importance);
            int taken = advance(s, rules, importance, 1);
            if (s.connectedTicks != before || s.selfTicks != selfBefore || taken > 0) dirty = true;
        }
        if (dirty) data.setDirty();
    }

    /** Takes up to {@code max} steps the town's points have earned (as planned sites; the builder lays them). Returns the count. */
    static int advance(State s, Rules rules, double importance, int max) {
        if (s.sites.size() >= MAX_SITES) return 0;
        List<Step> steps = GrowthModel.backgroundSteps(s, rules, importance, GrowthModel.defaultPool(), max);
        for (Step step : steps) {
            s.sites.add(GrowthModel.Site.planned(step.addition().id(), s.tier(rules, importance).ordinal()));
            GrowingVillages.LOG.debug("background step: {} ({} beds)", step.addition().id(), step.beds());
        }
        return steps.size();
    }

    // ---- growth sources ----

    /** Credits growth from a source to a town. Returns the points accepted (0 when unknown, cancelled, frozen or over the cap). */
    static double addGrowth(MinecraftServer server, String townId, double amount, String sourceId) {
        if (!GrowthConfig.enabled() || townId == null) return 0;
        GrowthSavedData data = GrowthSavedData.get(server);
        if (!data.towns.containsKey(townId)) return 0;
        VillageGrowthEvent ev = new VillageGrowthEvent(townId, sourceId, amount);
        if (NeoForge.EVENT_BUS.post(ev).isCanceled()) return 0;
        Rules rules = GrowthConfig.rules();
        State s = data.state(townId);
        double taken = GrowthModel.credit(s, rules, ev.getAmount(), sourceId, server.overworld().getGameTime());
        if (taken > 0) {
            advance(s, rules, importanceOf(server, data.towns.get(townId)), 2);
            data.setDirty();
            GrowingVillages.LOG.debug("{} +{} growth from {}", townId, taken, sourceId);
        }
        return taken;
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
            addGrowth(server, t.id(), GrowthConfig.TRADE_GROWTH.get(), "trade");
        }
        data.setDirty();
    }

    static boolean deliverTo(MinecraftServer server, String townId) {
        GrowthSavedData data = GrowthSavedData.get(server);
        Town t = data.towns.get(townId);
        if (t == null || !GrowthConfig.enabled()) return false;
        State s = data.state(townId);
        Rules rules = GrowthConfig.rules();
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
