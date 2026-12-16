package io.github.connerkward.growingvillages;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Pure rules of in-world growth : which templates a step builds, where plots may go and how they face. No
 * Minecraft types; unit-tested in {@code GrowthPlanTest}. The world side is {@link GrowthBuilder}.
 *
 * <p>Plot boxes are {@code {x0, z0, x1, z1}} (inclusive). Directions are indices round the compass, clockwise from
 * north: 0 N, 1 E, 2 S, 3 W, which is also the number of 90 degree clockwise rotation steps from "faces north".
 */
public final class GrowthPlan {
    private GrowthPlan() {}

    /** Plots keep this many blocks from any structure piece or earlier growth building (room for a path). */
    public static final int GAP = 2;
    /** And this many (Chebyshev) from a player-built block (spec: ~3). */
    public static final int PLAYER_MARGIN = 3;
    /** Max ground height spread over a footprint. */
    public static final int MAX_RANGE = 3;
    /** Max extra buildings of both kinds in one step. */
    public static final int MAX_PARTS = 2;

    /**
     * A template of the town's own village pool, classified from its NBT. front = compass index of the template's street
     * jigsaw (-1 none). volume = footprint area.
     */
    public record TemplateInfo(String id, int sx, int sy, int sz, boolean bed, boolean job, int front) {
        public int area() { return sx * sz; }
    }

    /**
     * The set a start pool belongs to : "ns:village/desert/" from "ns:village/desert/town_centers"; a bare path
     * means minecraft. Null when the pool has no directory (the style cannot be told).
     */
    public static String setPrefix(String startPool) {
        if (startPool == null) return null;
        String sp = startPool.contains(":") ? startPool : "minecraft:" + startPool;
        int slash = sp.lastIndexOf('/');
        if (slash < 0 || slash <= sp.indexOf(':') + 1) return null;
        return sp.substring(0, slash + 1);
    }

    /** True when a template (or pool) id lies inside the set: same namespace and under the set's directory. */
    public static boolean inSet(String prefix, String id) {
        if (prefix == null || id == null) return false;
        String full = id.contains(":") ? id : "minecraft:" + id;
        return full.startsWith(prefix);
    }

    /** {@link #choose} restricted to the set; nothing (no fallback) when the set is unknown. */
    public static List<TemplateInfo> chooseInSet(String prefix, List<TemplateInfo> pool, int tier, Set<String> have, long seed) {
        if (prefix == null) return new ArrayList<>();
        List<TemplateInfo> in = new ArrayList<>();
        for (TemplateInfo t : pool) if (inSet(prefix, t.id())) in.add(t);
        return choose(in, tier, have, seed);
    }

    /** Usable as a growth building: has a bed or a job block, and is not huge. */
    public static boolean usable(TemplateInfo t) {
        return (t.bed() || t.job()) && t.sx() >= 3 && t.sz() >= 3 && t.sx() <= 26 && t.sz() <= 26 && t.sy() <= 24;
    }

    /**
     * The template(s) one growth step builds : one building holding both a job block and a bed, or one job
     * building plus one bed building. Always at least one bed. The tier prefers smaller buildings at the start (camp,
     * hamlet) and larger ones later: the candidates are sorted by footprint and the tier picks the window of that order
     * (CAMP the smallest half, MARKET the largest half); templates the town already has are taken last. Empty when the
     * pool has no bed template at all.
     */
    public static List<TemplateInfo> choose(List<TemplateInfo> pool, int tier, Set<String> have, long seed) {
        List<TemplateInfo> usable = new ArrayList<>();
        for (TemplateInfo t : pool) if (usable(t)) usable.add(t);
        usable.sort(Comparator.comparingInt(TemplateInfo::area).thenComparing(TemplateInfo::id));
        List<TemplateInfo> out = new ArrayList<>();
        if (usable.stream().noneMatch(TemplateInfo::bed)) return out;
        Random rnd = new Random(seed * 0x9E3779B97F4A7C15L + 0x7F4A7C15L); // scrambled: small sequential seeds give near-identical first draws
        rnd.nextInt(); rnd.nextInt();
        List<TemplateInfo> bothAll = filter(usable, true, true), bedsAll = filter(usable, true, false), jobsAll = filter(usable, false, true);
        List<TemplateInfo> both = window(bothAll, tier), beds = window(bedsAll, tier), jobs = window(jobsAll, tier);
        // half the time (when a both-template exists) one building does it all
        if (!both.isEmpty() && (jobs.isEmpty() || rnd.nextBoolean())) { out.add(pick(both, bothAll, have, rnd)); return out; }
        if (beds.isEmpty()) beds = filter(usable, true, false);
        if (beds.isEmpty()) { out.add(pick(both, bothAll, have, rnd)); return out; }
        if (!jobs.isEmpty()) out.add(pick(jobs, jobsAll, have, rnd));
        out.add(pick(beds, bedsAll, have, rnd));
        return out;
    }

    private static List<TemplateInfo> filter(List<TemplateInfo> all, boolean bed, boolean job) {
        List<TemplateInfo> out = new ArrayList<>();
        for (TemplateInfo t : all) {
            boolean hasBedOnly = t.bed() && !t.job();
            boolean hasJobOnly = t.job() && !t.bed();
            boolean both = t.bed() && t.job();
            if (bed && job ? both : bed ? hasBedOnly : hasJobOnly) out.add(t);
        }
        return out;
    }

    /** Tier window over a sorted list: tier 0 the smallest half ... tier 3 the largest half, overlapping, never empty. */
    static List<TemplateInfo> window(List<TemplateInfo> sorted, int tier) {
        int n = sorted.size();
        if (n <= 2) return sorted;
        int half = Math.max(2, (n + 1) / 2);
        int from = Math.min(n - half, (int) Math.round((n - half) * Math.max(0, Math.min(3, tier)) / 3.0));
        return new ArrayList<>(sorted.subList(from, from + half));
    }

    /** A template of the tier window that the town does not have yet; else any such one of the whole category; else a repeat. */
    private static TemplateInfo pick(List<TemplateInfo> from, List<TemplateInfo> all, Set<String> have, Random rnd) {
        List<TemplateInfo> fresh = new ArrayList<>();
        for (TemplateInfo t : from) if (!have.contains(t.id())) fresh.add(t);
        if (fresh.isEmpty()) for (TemplateInfo t : all) if (!have.contains(t.id())) fresh.add(t);
        List<TemplateInfo> src = fresh.isEmpty() ? from : fresh;
        return src.get(rnd.nextInt(src.size()));
    }

    // ---- plots ----

    /**
     * Candidate plot centres round the town centre, nearest ring first: rings from minR to maxR in steps of ringStep,
     * {@code perRing} points each, the start angle turned by the seed so towns don't all grow north first. Deterministic.
     */
    public static List<int[]> candidates(int cx, int cz, int minR, int maxR, int ringStep, int perRing, long seed) {
        List<int[]> out = new ArrayList<>();
        double turn = new Random(seed).nextDouble() * Math.PI * 2;
        for (int r = minR; r <= maxR; r += ringStep)
            for (int i = 0; i < perRing; i++) {
                double a = turn + i * Math.PI * 2 / perRing;
                out.add(new int[] {cx + (int) Math.round(Math.cos(a) * r), cz + (int) Math.round(Math.sin(a) * r)});
            }
        return out;
    }

    /** Box of a footprint (sx by sz, already rotated) centred on (x, z). */
    public static int[] boxAround(int x, int z, int sx, int sz) {
        int x0 = x - sx / 2, z0 = z - sz / 2;
        return new int[] {x0, z0, x0 + sx - 1, z0 + sz - 1};
    }

    /** Do two boxes come within {@code gap} blocks of each other (gap 0: only when they overlap)? */
    public static boolean near(int[] a, int[] b, int gap) {
        return a[0] - gap <= b[2] && b[0] - gap <= a[2] && a[1] - gap <= b[3] && b[1] - gap <= a[3];
    }

    /** Is the box clear of every occupied box by {@code gap}? */
    public static boolean clear(int[] box, Iterable<int[]> occupied, int gap) {
        for (int[] o : occupied) if (near(box, o, gap)) return false;
        return true;
    }

    /** Ground flat enough: the height spread over the footprint stays within {@link #MAX_RANGE}. */
    public static boolean flatEnough(int lo, int hi) { return hi - lo <= MAX_RANGE; }

    /** Ground flat enough with a configured limit . */
    public static boolean flatEnough(int lo, int hi, int maxRange) { return hi - lo <= maxRange; }

    /** Water margin : a water column anywhere in the footprint plus this many blocks round it rejects the site. */
    public static final int WATER_MARGIN = 2;

    /** The footprint box grown by {@link #WATER_MARGIN}. */
    public static int[] waterBox(int[] box) { return new int[]{box[0] - WATER_MARGIN, box[1] - WATER_MARGIN, box[2] + WATER_MARGIN, box[3] + WATER_MARGIN}; }

    /** The whole site rule: no water in the margin box, ground range within {@code maxRange}. */
    public static boolean siteOk(boolean waterInMarginBox, int lo, int hi, int maxRange) { return !waterInMarginBox && flatEnough(lo, hi, maxRange); }

    /** Max horizontal reach of a sloped mound / cut round a footprint . */
    public static final int TAPER_REACH = 8;

    /**
     * The surface height a column {@code d} blocks outside the footprint edge gets (d >= 1), for a pad whose top sits at
     * {@code padTop}: natural ground when it is within 1:1 of the pad, filled up to {@code padTop - d} when lower (a mound
     * widening with depth, at most 1:1), cut down to {@code padTop + d} when higher (a gentle cut). Never a vertical wall.
     */
    public static int taperTop(int natTop, int padTop, int d) {
        if (natTop < padTop - d) return padTop - d;
        if (natTop > padTop + d) return padTop + d;
        return natTop;
    }

    /** Lower is better: close to the centre, close to a path (a plot with no path in reach pays a flat penalty), flat. */
    public static double score(double distCentre, double distPath, int range) {
        return distCentre + 2.0 * (Double.isNaN(distPath) || distPath > PATH_REACH ? PATH_REACH * 2 : distPath) + 4.0 * range;
    }

    /** A path or road block this close to the plot edge counts as "reachable from a road". */
    public static final int PATH_REACH = 14;

    /** Compass index (0 N, 1 E, 2 S, 3 W) of the direction from the plot toward (dx, dz); dz negative is north. */
    public static int facing(int dx, int dz) {
        if (Math.abs(dx) > Math.abs(dz)) return dx > 0 ? 1 : 3;
        return dz > 0 ? 2 : 0;
    }

    /** Clockwise 90 degree steps that turn a template whose street side is {@code front} to face {@code toward}. */
    public static int rotationSteps(int front, int toward) {
        if (front < 0) return toward < 0 ? 0 : 0;
        return ((toward - front) % 4 + 4) % 4;
    }

    /** Footprint size after {@code rot} clockwise steps. */
    public static int[] rotatedSize(int sx, int sz, int rot) {
        return rot % 2 == 0 ? new int[] {sx, sz} : new int[] {sz, sx};
    }

    /** Does every part's box stay clear of the previous ones (two buildings of one step must not touch)? */
    public static boolean disjoint(List<int[]> boxes) {
        for (int i = 0; i < boxes.size(); i++) for (int j = i + 1; j < boxes.size(); j++) if (near(boxes.get(i), boxes.get(j), 1)) return false;
        return true;
    }

    /**
     * Player-built protection (pure part): a plot expanded by {@link #PLAYER_MARGIN} must hold no player-built block.
     * {@code playerBlocks} are {x, y, z} of blocks that are not natural, not in a recorded structure piece and not a
     * growth prop; the glue collects them with {@link #isNatural}.
     */
    public static boolean clearOfPlayerBuilds(int[] box, int yLo, int yHi, Iterable<int[]> playerBlocks) {
        for (int[] p : playerBlocks)
            if (p[0] >= box[0] - PLAYER_MARGIN && p[0] <= box[2] + PLAYER_MARGIN
                    && p[2] >= box[1] - PLAYER_MARGIN && p[2] <= box[3] + PLAYER_MARGIN
                    && p[1] >= yLo - PLAYER_MARGIN && p[1] <= yHi + PLAYER_MARGIN) return false;
        return true;
    }

    /** A taper column may be rewritten only when every block id in it is natural terrain and none is a path. */
    public static boolean columnTaperable(Iterable<String> ids) {
        for (String id : ids) if ("minecraft:dirt_path".equals(id) || !isNatural(id)) return false;
        return true;
    }

    private static final Set<String> NATURAL_EXACT = Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air", "minecraft:water",
            "minecraft:lava", "minecraft:grass_block", "minecraft:dirt", "minecraft:coarse_dirt", "minecraft:podzol", "minecraft:mycelium",
            "minecraft:rooted_dirt", "minecraft:mud", "minecraft:clay", "minecraft:gravel", "minecraft:sand", "minecraft:red_sand",
            "minecraft:sandstone", "minecraft:red_sandstone", "minecraft:snow", "minecraft:snow_block", "minecraft:powder_snow",
            "minecraft:ice", "minecraft:packed_ice", "minecraft:blue_ice", "minecraft:dirt_path", "minecraft:farmland", "minecraft:moss_block",
            "minecraft:moss_carpet", "minecraft:short_grass", "minecraft:tall_grass", "minecraft:fern", "minecraft:large_fern",
            "minecraft:dead_bush", "minecraft:seagrass", "minecraft:tall_seagrass", "minecraft:kelp", "minecraft:kelp_plant", "minecraft:vine",
            "minecraft:sugar_cane", "minecraft:bamboo", "minecraft:cactus", "minecraft:lily_pad", "minecraft:sweet_berry_bush",
            "minecraft:brown_mushroom", "minecraft:red_mushroom", "minecraft:pumpkin", "minecraft:melon", "minecraft:stone", "minecraft:granite",
            "minecraft:diorite", "minecraft:andesite", "minecraft:deepslate", "minecraft:tuff", "minecraft:calcite", "minecraft:dripstone_block",
            "minecraft:terracotta", "minecraft:bedrock", "minecraft:netherrack", "minecraft:basalt");

    /**
     * Is a block id natural terrain (or landscaping), so it never counts as a player build? Dirt and grass are
     * explicit in the spec. Also trees (logs, leaves), flowers, saplings, ores, coloured terracotta (mesa) and the
     * ground and plant blocks above. Everything else (planks, stone bricks, glass, chests, beds, torches, ...) is a build.
     */
    public static boolean isNatural(String id) {
        if (id == null) return true;
        if (NATURAL_EXACT.contains(id)) return true;
        String p = id.startsWith("minecraft:") ? id.substring(10) : null;
        if (p == null) return false;
        return p.endsWith("_ore") || p.endsWith("_leaves") || p.endsWith("_sapling") || p.endsWith("_terracotta")
                || p.equals("oak_log") || p.equals("birch_log") || p.equals("spruce_log") || p.equals("jungle_log") || p.equals("acacia_log")
                || p.equals("dark_oak_log") || p.equals("mangrove_log") || p.equals("cherry_log") || p.equals("mangrove_roots")
                || p.equals("dandelion") || p.equals("poppy") || p.equals("azure_bluet") || p.equals("cornflower") || p.equals("oxeye_daisy")
                || p.equals("lily_of_the_valley") || p.equals("blue_orchid") || p.equals("allium") || p.endsWith("_tulip") || p.equals("sunflower")
                || p.equals("lilac") || p.equals("rose_bush") || p.equals("peony") || p.equals("azalea") || p.equals("flowering_azalea")
                || p.equals("snow_layer") || p.equals("glow_lichen") || p.equals("cobweb");
    }
}
