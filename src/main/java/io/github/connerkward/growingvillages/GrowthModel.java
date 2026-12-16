package io.github.connerkward.growingvillages;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * Village growth engine, pure core. No Minecraft types;
 * unit-tested in {@code GrowthModelTest}. The world glue (saved data, the delivery hook, placing buildings) lives in
 * the other classes of this package.
 *
 * <p><b>Points</b> are delivery-equivalents. Three factors, two timescales:
 * <ol>
 * <li>connection duration (slow, background): {@link Rules#pointsPerConnectedDay} per in-game day connected, scaled by</li>
 * <li>network importance (slow, background): {@link #importance} from the node's links, the network size and its
 *     specials (port, a landmark such as a mine). The exact formula is an agent choice (spec: "does not matter now");</li>
 * <li>player deliveries (immediate): one point each, and each one lays a visible construction site now
 *     ({@link Site}) that finishes after one in-game day or when players leave and come back.</li>
 * </ol>
 *
 * <p><b>Tiers</b> (additive, never replace): CAMP, PALISADE (palisade + wood watchtower), STONE (stone wall + gate, the
 * wood tower stays), MARKET (market, warehouse, inn). Thresholds 3 / 8 / 20 points (spec proposal, tune after play).
 * Port tier is independent of town tier (a player-placed marker, later), so it is not here.
 *
 * <p><b>Steps</b>: every whole point earned is one growth step. A step takes the next addition of the lowest tier that is
 * unlocked and not yet filled out (a town fills out its tier before jumping), and every step builds at least one bed: a
 * bedless addition (wall, tower, field) comes with a house. A filled-out tier whose next threshold is not reached yet
 * builds extra houses (up to {@link Rules#extraHousesPerTier}, recorded as {@code <house id>#<n>}); more housing as the
 * village expands. Raid-aware state ({@link State#peak}, survivors, razed) is
 * tracked now; nothing triggers a raid in the MVP. A town below its peak tier regrows {@link Rules#rebuildMultiplier}
 * times faster. A razed town does not grow.
 */
public final class GrowthModel {
    private GrowthModel() {}

    public static final long TICKS_PER_DAY = 24000L;

    public enum Tier {
        CAMP, PALISADE, STONE, MARKET;

        public Tier next() { return this == MARKET ? MARKET : values()[ordinal() + 1]; }
    }

    /** One buildable addition of a tier's pool. beds = beds it holds; fieldOutside = farmland placed outside the walls. */
    public record Addition(String id, Tier tier, int beds, boolean fieldOutside) {}

    /** Tunables. Defaults are the spec's proposals. */
    public record Rules(double[] thresholds, double pointsPerConnectedDay, double rebuildMultiplier, double maxImportance,
                        long siteBuildTicks, long siteAwayTicks, int extraHousesPerTier,
                        double pointsPerSelfDay, int maxPendingSteps, double sourceCapPerDay) {
        public static Rules defaults() {
            // 8 extra houses covers the stone tier's 7-point gap to market; a village grows by itself one step per 2 days
            return new Rules(new double[] {0, 3, 8, 20}, 0.25, 3.0, 3.0, TICKS_PER_DAY, 1200L, 8, 0.5, 3, 4.0);
        }

        /** The same rules with the self-growth rate (days per step; 0 = off), the catch-up cap and the per-source daily cap replaced. */
        public Rules withSelfGrowth(double daysPerStep, int maxPendingSteps, double sourceCapPerDay) {
            return new Rules(thresholds, pointsPerConnectedDay, rebuildMultiplier, maxImportance, siteBuildTicks, siteAwayTicks,
                    extraHousesPerTier, daysPerStep <= 0 ? 0 : 1.0 / daysPerStep, Math.max(0, maxPendingSteps), sourceCapPerDay);
        }

        public double threshold(Tier t) { return thresholds[t.ordinal()]; }
    }

    /** What the network says about a node. links = direct road/sea edges; through = routes passing through it. */
    public record NetworkPosition(int links, int networkSize, int through, boolean port, boolean special) {}

    /**
     * Importance multiplier for the background rate: 0 when the node is not connected at all, 1 for a node with one link
     * in a small network, rising with links, network size, through-routes and specials, capped at {@code max}.
     */
    public static double importance(NetworkPosition n, double max) {
        if (n == null || n.links() <= 0 || n.networkSize() <= 1) return 0;
        double v = 1.0
                + 0.25 * (n.links() - 1)
                + 0.15 * Math.log(n.networkSize()) / Math.log(2)
                + 0.05 * n.through()
                + (n.port() ? 0.5 : 0)
                + (n.special() ? 1.0 : 0);
        return Math.min(max, v);
    }

    /** Highest tier whose threshold the points reach. */
    public static Tier tierFor(Rules r, double points) {
        Tier t = Tier.CAMP;
        for (Tier x : Tier.values()) if (points >= r.threshold(x)) t = x;
        return t;
    }

    /** One building of a site: the template, its plot (min corner, rotated size) and the floor y it stands on. */
    public static final class Part {
        public String template = "";
        public int x, y, z, sx, sy, sz, rot, floorY;
        public Part() {}
        public Part(String template, int x, int y, int z, int sx, int sy, int sz, int rot, int floorY) {
            this.template = template; this.x = x; this.y = y; this.z = z; this.sx = sx; this.sy = sy; this.sz = sz; this.rot = rot; this.floorY = floorY;
        }
        public int[] box() { return new int[] {x, z, x + sx - 1, z + sz - 1}; }
    }

    /**
     * A construction site. Lifecycle: PLANNED (a step was taken, no plot yet; never finishes) -> LAID ({@link #lay}: plot
     * chosen, site props placed, clock starts) -> finished after siteBuildTicks, or when the area was unwatched and is
     * watched again ({@link #finished}) -> the glue replaces it with the buildings and drops it. The constructor with
     * (addition, laidAt) makes a LAID site, as the first (state-only) build did.
     */
    public static final class Site {
        public final String addition;
        public long laidAt;
        public boolean laid = true;
        public long unwatchedSince = -1;
        public boolean awayAndBack;
        public int tier;                 // Tier ordinal when the step was taken (pool preference)
        public int attempts;             // failed plot searches
        public long retryAt;             // game time before which the glue does not search again
        public final List<Part> parts = new ArrayList<>();
        public long[] props = new long[0]; // BlockPos longs of the site props the glue placed (to clear / tell from player blocks)

        public Site(String addition, long laidAt) { this.addition = addition; this.laidAt = laidAt; }

        public static Site planned(String addition, int tier) {
            Site s = new Site(addition, -1);
            s.laid = false;
            s.tier = tier;
            return s;
        }

        /** The plot is chosen and the props are down: the clock starts now. */
        public void lay(long now) { laid = true; laidAt = now; unwatchedSince = -1; awayAndBack = false; }

        /** Back to PLANNED (a foreign block turned up in the plot): look for a new plot. */
        public void unlay() { laid = false; laidAt = -1; unwatchedSince = -1; awayAndBack = false; parts.clear(); props = new long[0]; }

        /** The glue reports, each check, whether any player can see the site. */
        public void observe(boolean watched, long now, Rules r) {
            if (!laid) return;
            if (!watched) { if (unwatchedSince < 0) unwatchedSince = now; return; }
            if (unwatchedSince >= 0 && now - unwatchedSince >= r.siteAwayTicks()) awayAndBack = true;
            unwatchedSince = -1;
        }

        public boolean finished(long now, Rules r) { return laid && (awayAndBack || now - laidAt >= r.siteBuildTicks()); }
    }

    /** Per-town growth state. Plain fields so the NBT glue can copy them one to one. */
    public static final class State {
        public long connectedTicks;          // total ticks connected to the network
        public long selfTicks;               // ticks the village has grown by itself (no network needed)
        /** Growth credited by other mods today, per source id ({@link #credit}); resets when the in-game day changes. */
        public long sourceDay = -1;
        public final java.util.Map<String, Double> sourceUsed = new java.util.LinkedHashMap<>();
        public int deliveries;               // completed deliveries credited to this town
        public double bonusPoints;           // rebuild credit and other adjustments
        public int steps;                    // growth steps already taken
        public final List<String> built = new ArrayList<>(); // additions placed (finished or site), in order
        public final List<Site> sites = new ArrayList<>();
        public Tier peak = Tier.CAMP;        // highest tier ever reached (raid memory)
        public int survivors = -1;           // villagers left after a raid; -1 = never raided
        public boolean razed;
        /** Villager trades counted toward the next delivery. */
        public int tradeProgress;
        /** Radius of the palisade / stone wall ring once its first step was laid (0 = none yet). */
        public int palisadeR, stoneR;
        /** Beds the town has (growth steps and founder camps) and who sleeps in them: villagers settled by other mods, and guards stationed. */
        public int beds, residents, guards;
        /** Growth switched off for this town (/growingvillages freeze): no points, no steps, no sites. Points already earned stay. */
        public boolean frozen;
        /** Boxes {x0, z0, x1, z1} of the buildings growth finished (never built over, not read as player builds). */
        public final List<int[]> plots = new ArrayList<>();
        /** Template ids already placed here (the pool picks other ones first). */
        public final List<String> templates = new ArrayList<>();

        public double points(Rules r, double importance) {
            return deliveries + bonusPoints + (connectedTicks / (double) TICKS_PER_DAY) * r.pointsPerConnectedDay() * importance
                    + (selfTicks / (double) TICKS_PER_DAY) * r.pointsPerSelfDay();
        }

        public Tier tier(Rules r, double importance) { return tierFor(r, points(r, importance)); }
    }

    /** One growth step to build: the addition, plus a house when the addition has no bed. */
    public record Step(Addition addition, Addition house, boolean viaDelivery) {
        public int beds() { return addition.beds() + (house == null ? 0 : house.beds()); }
    }

    /**
     * Background time passing for a connected town. Below its peak tier (rebuilding after a raid) time counts
     * rebuildMultiplier times. Not while razed.
     */
    public static void tickConnected(State s, Rules r, long ticks, double importance) {
        if (s.frozen || s.razed || ticks <= 0 || importance <= 0) return;
        Tier now = s.tier(r, importance);
        double mul = now.ordinal() < s.peak.ordinal() ? r.rebuildMultiplier() : 1.0;
        s.connectedTicks += (long) Math.floor(ticks * mul);
    }

    /**
     * The village's own growth: needs no network and no player. {@code ticks} of game time add to {@link State#selfTicks};
     * the points that are earned but not yet built are capped at {@link Rules#maxPendingSteps} (a village left alone for
     * a long time, or one that cannot build, does not store up a flood of buildings: the excess time is dropped).
     */
    public static void tickSelf(State s, Rules r, long ticks, double importance) {
        if (s.frozen || s.razed || ticks <= 0 || r.pointsPerSelfDay() <= 0) return;
        s.selfTicks += ticks;
        double excess = s.points(r, importance) - (s.steps + r.maxPendingSteps());
        if (excess > 0) s.selfTicks = Math.max(0, s.selfTicks - (long) Math.ceil(excess / r.pointsPerSelfDay() * TICKS_PER_DAY));
    }

    /**
     * Growth credited by another mod ({@code sourceId}). At most {@link Rules#sourceCapPerDay} points per source per in-game
     * day (0 = no cap). Returns the points accepted (0 for a frozen or razed town, a non-positive amount, or a used-up cap).
     */
    public static double credit(State s, Rules r, double amount, String sourceId, long gameTime) {
        if (s.frozen || s.razed || !(amount > 0) || sourceId == null || sourceId.isEmpty()) return 0;
        long day = Math.floorDiv(gameTime, TICKS_PER_DAY);
        if (day != s.sourceDay) { s.sourceDay = day; s.sourceUsed.clear(); }
        double used = s.sourceUsed.getOrDefault(sourceId, 0.0);
        double room = r.sourceCapPerDay() <= 0 ? amount : Math.max(0, r.sourceCapPerDay() - used);
        double taken = Math.min(amount, room);
        if (taken <= 0) return 0;
        s.sourceUsed.put(sourceId, used + taken);
        s.bonusPoints += taken;
        return taken;
    }

    /** A completed delivery: one point now. Returns the step to lay out as a visible construction site, if any. */
    public static Step deliver(State s, Rules r, double importance, Collection<Addition> pool, long now) {
        if (s.frozen || s.razed) return null;
        s.deliveries++;
        Step step = nextStep(s, r, importance, pool, true);
        if (step != null) s.sites.add(Site.planned(step.addition().id(), s.tier(r, importance).ordinal()));
        return step;
    }

    /** Steps earned by background points and not yet taken; the glue places these finished, while no player is near. */
    public static List<Step> backgroundSteps(State s, Rules r, double importance, Collection<Addition> pool, int max) {
        List<Step> out = new ArrayList<>();
        if (s.frozen || s.razed) return out;
        while (out.size() < max && s.steps < Math.floor(s.points(r, importance))) {
            Step st = nextStep(s, r, importance, pool, false);
            if (st == null) break;
            out.add(st);
        }
        return out;
    }

    /** Sites that finished; removes them from the state. */
    public static List<Site> finishSites(State s, Rules r, long now) {
        List<Site> done = new ArrayList<>();
        s.sites.removeIf(x -> { if (x.finished(now, r)) { done.add(x); return true; } return false; });
        return done;
    }

    /** Pick the next step (and record it). Null when every unlocked tier is filled out. */
    static Step nextStep(State s, Rules r, double importance, Collection<Addition> pool, boolean viaDelivery) {
        if (s.frozen) return null; // every build entry point funnels through here
        Tier unlocked = s.tier(r, importance);
        Set<String> have = Set.copyOf(s.built);
        Addition pick = null;
        for (Tier t : Tier.values()) {
            if (t.ordinal() > unlocked.ordinal()) break;
            for (Addition a : pool) if (a.tier() == t && !have.contains(a.id())) { pick = a; break; }
            if (pick != null) break;
        }
        if (pick == null) {
            Addition h = house(pool, unlocked);
            if (h == null) return null;
            int n = 0;
            for (String id : s.built) if (id.startsWith(h.id() + "#")) n++;
            if (n >= r.extraHousesPerTier()) return null;
            pick = new Addition(h.id() + "#" + (n + 1), h.tier(), h.beds(), false);
        }
        Addition house = pick.beds() > 0 ? null : house(pool, unlocked);
        s.steps++;
        s.beds += pick.beds() + (house == null ? 0 : house.beds());
        s.built.add(pick.id());
        if (unlocked.ordinal() > s.peak.ordinal()) s.peak = unlocked;
        return new Step(pick, house, viaDelivery);
    }

    /** The repeatable house of the highest unlocked tier that has one (houses may be built many times). */
    static Addition house(Collection<Addition> pool, Tier unlocked) {
        Addition best = null;
        for (Addition a : pool)
            if (a.beds() > 0 && a.id().startsWith("house") && a.tier().ordinal() <= unlocked.ordinal()
                    && (best == null || a.tier().ordinal() > best.tier().ordinal())) best = a;
        return best;
    }

    /** Raid outcome (for add-ons; nothing in this mod raids): survivors and tier memory stay; a total overrun razes the town (foundations only). */
    public static void raided(State s, int survivors, boolean overrun) {
        s.survivors = Math.max(0, survivors);
        if (overrun) { s.razed = true; s.sites.clear(); }
    }

    // ---- placement guard ----

    /**
     * May growth place a block at (x, y, z)? Never within {@code radius} (Chebyshev, all three axes) of a player-placed
     * block. Dirt the player placed does not count (landscaping must not block growth): the glue leaves dirt out of
     * {@code playerBlocks}, see {@link #countsAsPlayerBuilt}.
     */
    public static boolean placeable(int x, int y, int z, Iterable<int[]> playerBlocks, int radius) {
        for (int[] p : playerBlocks)
            if (Math.abs(p[0] - x) <= radius && Math.abs(p[1] - y) <= radius && Math.abs(p[2] - z) <= radius) return false;
        return true;
    }

    private static final Set<String> NOT_BUILT = Set.of("minecraft:dirt", "minecraft:coarse_dirt", "minecraft:rooted_dirt",
            "minecraft:grass_block", "minecraft:dirt_path", "minecraft:farmland", "minecraft:mud");

    /** Does a player-placed block of this id protect its surroundings from growth? */
    public static boolean countsAsPlayerBuilt(String blockId) { return blockId != null && !NOT_BUILT.contains(blockId); }

    /** How an addition is built: a village-pool building, or one of the mod's own procedural pieces. */
    public enum Kind { BUILDING, FIELD, TOWER, RING, CAMPFIRE }

    /** The kind of an addition id ({@code "#n"} repeat suffixes ignored). */
    public static Kind kindOf(String id) {
        String b = id.contains("#") ? id.substring(0, id.indexOf('#')) : id;
        if (b.startsWith("field_")) return Kind.FIELD;
        if (b.equals("watchtower_wood") || b.equals("tower_stone")) return Kind.TOWER;
        if (b.equals("palisade") || b.equals("wall_stone") || b.equals("gate_stone")) return Kind.RING;
        if (b.equals("campfire_ring")) return Kind.CAMPFIRE;
        return Kind.BUILDING;
    }

    /** The default pool (ids name the templates the glue will place; palettes come from the culture x biome tables). */
    public static List<Addition> defaultPool() {
        return List.of(
                new Addition("house_camp", Tier.CAMP, 2, false),
                new Addition("campfire_ring", Tier.CAMP, 0, false),
                new Addition("field_camp", Tier.CAMP, 0, true),
                new Addition("palisade", Tier.PALISADE, 0, false),
                new Addition("watchtower_wood", Tier.PALISADE, 0, false),
                new Addition("house_palisade", Tier.PALISADE, 3, false),
                new Addition("field_palisade", Tier.PALISADE, 0, true),
                new Addition("wall_stone", Tier.STONE, 0, false),
                new Addition("gate_stone", Tier.STONE, 0, false),
                new Addition("tower_stone", Tier.STONE, 0, false),
                new Addition("house_stone", Tier.STONE, 4, false),
                new Addition("field_stone", Tier.STONE, 0, true),
                new Addition("market", Tier.MARKET, 0, false),
                new Addition("warehouse", Tier.MARKET, 0, false),
                new Addition("inn", Tier.MARKET, 6, false),
                new Addition("house_market", Tier.MARKET, 4, false),
                new Addition("field_market", Tier.MARKET, 0, true));
    }
}
