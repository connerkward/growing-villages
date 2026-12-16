package io.github.connerkward.growingvillages;

import net.neoforged.neoforge.common.ModConfigSpec;

/** {@code config/growingvillages-common.toml}. */
public final class GrowthConfig {
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue ENABLED;
    public static final ModConfigSpec.IntValue MAX_GROUND_RANGE;
    public static final ModConfigSpec.IntValue LINK_RANGE;
    public static final ModConfigSpec.IntValue TRADES_PER_DELIVERY;
    public static final ModConfigSpec.BooleanValue DISCOVER_VILLAGES;

    public static final ModConfigSpec.IntValue MIN_TOWN_SPACING;
    public static final ModConfigSpec.DoubleValue SELF_GROWTH_DAYS_PER_STEP;
    public static final ModConfigSpec.IntValue MAX_PENDING_STEPS;
    public static final ModConfigSpec.DoubleValue SOURCE_CAP_PER_DAY;
    public static final ModConfigSpec.DoubleValue TRADE_GROWTH;
    public static final ModConfigSpec.IntValue SOURCE_TOWN_RADIUS;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        ENABLED = b.comment("Village growth on or off. Off: nothing is discovered, earned or built (saved state is kept).")
                .define("enabled", true);
        DISCOVER_VILLAGES = b.comment("Register generated villages as growing towns when a player comes near them.",
                "Off: only camps registered by commands or other mods grow.")
                .define("discoverVillages", true);
        MAX_GROUND_RANGE = b.comment("Largest ground height spread (max y - min y) under a new building's footprint. Sites above it are skipped, never padded.")
                .defineInRange("maxGroundRange", 3, 0, 8);
        LINK_RANGE = b.comment("Without Caravan Roads: two towns count as linked when they are within this many blocks of each other.",
                "A town with no link gets no network bonus (it still grows by itself). A mod's trade graph (Caravan Roads, or any provider registered through the API) is used instead when it knows the town.")
                .defineInRange("linkRange", 600, 64, 20000);
        TRADES_PER_DELIVERY = b.comment("Completed villager trades in a town that count as one delivery (one growth point and one construction site).",
                "0 turns trade deliveries off (other mods can still deliver through the API or the command).")
                .defineInRange("tradesPerDelivery", 4, 0, 1000);
        MIN_TOWN_SPACING = b.comment("A founded town (GrowingVillagesApi.foundTown, /growingvillages found) within this many blocks of an existing town is not made; the existing town is returned.")
                .defineInRange("minTownSpacing", 96, 16, 2000);
        SELF_GROWTH_DAYS_PER_STEP = b.comment("A village grows by itself: one growth step every this many in-game days (a day is 20 real minutes), no player and no other mod needed.",
                "0 turns self growth off (villages then grow only from trade, roads and other mods).")
                .defineInRange("selfGrowthDaysPerStep", 2.0, 0.0, 1000.0);
        MAX_PENDING_STEPS = b.comment("Self growth earned but not yet built is capped at this many steps, so a village that could not build for a long time (or was far from every player) catches up by this much only.")
                .defineInRange("maxPendingSteps", 3, 0, 50);
        SOURCE_CAP_PER_DAY = b.comment("Most growth points one source (Contracts and Crates, villager trades, any other mod using the API) can add to one village per in-game day. 0 = no cap.")
                .defineInRange("sourceCapPerDay", 4.0, 0.0, 1000.0);
        TRADE_GROWTH = b.comment("Growth points that each completed batch of villager trades (tradesPerDelivery) adds. Smaller than a crate delivery, which adds a whole point.")
                .defineInRange("tradeGrowth", 0.5, 0.0, 100.0);
        SOURCE_TOWN_RADIUS = b.comment("When another mod credits growth at a position, the village within this many blocks of it is the one that grows.")
                .defineInRange("sourceTownRadius", 128, 16, 2000);
        SPEC = b.build();
    }

    private GrowthConfig() {}

    /** The growth rules with the configured self-growth rate, catch-up cap and source cap. */
    public static GrowthModel.Rules rules() {
        GrowthModel.Rules d = GrowthModel.Rules.defaults();
        if (!SPEC.isLoaded()) return d;
        return d.withSelfGrowth(SELF_GROWTH_DAYS_PER_STEP.get(), MAX_PENDING_STEPS.get(), SOURCE_CAP_PER_DAY.get());
    }

    public static boolean enabled() { return SPEC.isLoaded() && ENABLED.get(); }

    public static int maxGroundRange() { return SPEC.isLoaded() ? MAX_GROUND_RANGE.get() : GrowthPlan.MAX_RANGE; }
}
