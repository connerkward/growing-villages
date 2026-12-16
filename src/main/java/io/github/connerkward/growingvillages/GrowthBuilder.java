package io.github.connerkward.growingvillages;

import com.mojang.logging.LogUtils;
import io.github.connerkward.growingvillages.GrowthModel.Part;
import io.github.connerkward.growingvillages.GrowthModel.Rules;
import io.github.connerkward.growingvillages.GrowthModel.Site;
import io.github.connerkward.growingvillages.GrowthModel.State;
import io.github.connerkward.growingvillages.GrowthPlan.TemplateInfo;
import io.github.connerkward.growingvillages.StableChunkLoad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * World side of town growth : a growth step becomes a visible construction site near the town centre,
 * and one in-game day later (or when the chunk is next loaded after that, or players leave and return) the site is
 * replaced by the finished building(s) of the town's own village pool.
 *
 * <ol>
 * <li><b>Plan</b> ({@link GrowthPlan#choose}): one building with a bed and a job block, or a job building plus a bed
 *     building , small first, larger at higher tiers.</li>
 * <li><b>Lay</b>: chunks round the town are brought in without blocking the server thread (async header reads, region
 *     tickets, a later sweep places: the /224 lesson, {@link StableChunkLoad}). A plot is searched on rings
 *     round the centre: outside every structure piece and earlier growth building (gap {@link GrowthPlan#GAP}), flat
 *     within {@link GrowthPlan#MAX_RANGE}, dry buildable ground, no player-built block within
 *     {@link GrowthPlan#PLAYER_MARGIN}, preferring plots near a dirt path, front facing the path. The site: cleared
 *     plot, cobblestone foundation outline, scaffolding, fence posts with a lantern, material piles.</li>
 * <li><b>Finish</b>: the buildings are placed through {@link StructurePoolElement#place} (the element's own processors
 *     and jigsaw replacement), on a dirt foundation, with a dirt path to the nearest path block. If a player put a
 *     non-natural block in the plot meanwhile, nothing is placed: the site is cleaned and re-planned elsewhere.</li>
 * </ol>
 *
 * Frozen towns do nothing here (and never get a step: {@link GrowthModel#nextStep}).
 */
public final class GrowthBuilder {
    private static final Logger LOG = LogUtils.getLogger();

    static final int SWEEP_TICKS = 20;
    static final int LAY_RADIUS = 96;            // chunks held round the town centre
    static final int RING_MIN = 12, RING_MAX = 76, RING_STEP = 4, PER_RING = 20;
    static final int VALID_WANTED = 10;          // valid candidates scored before the best is taken
    static final int WATCH_RADIUS = 96;
    static final int MAX_LAID = 2;               // laid sites per town at once
    static final int MAX_ATTEMPTS = 6;
    static final long LOAD_TIMEOUT = 20L * 60 * 5;
    static final TicketType<ChunkPos> TICKET = TicketType.create("growingvillages", Comparator.comparingLong(ChunkPos::toLong));

    private static int sinceSweep;
    private static Pending pending;

    private GrowthBuilder() {}

    public static void register() {
        NeoForge.EVENT_BUS.addListener(GrowthBuilder::onTick);
    }

    private static void onTick(ServerTickEvent.Post e) {
        if (!GrowthConfig.enabled()) return;
        if (++sinceSweep < SWEEP_TICKS) return;
        sinceSweep = 0;
        try { sweep(e.getServer()); }
        catch (RuntimeException ex) { LOG.warn("[growingvillages] sweep failed", ex); }
    }

    // ---- sweep ----

    /** One pass over the towns that have sites: finish the due ones, lay the planned ones (one chunk load at a time). */
    public static void sweep(MinecraftServer server) {
        GrowthSavedData data = GrowthSavedData.get(server);
        Rules rules = Rules.defaults();
        long now = server.overworld().getGameTime();
        boolean dirty = false;
        for (Map.Entry<String, State> en : new ArrayList<>(data.states.entrySet())) {
            State st = en.getValue();
            if (st.sites.isEmpty() || st.frozen || st.razed) continue;
            Town node = data.towns.get(en.getKey());
            ServerLevel level = node == null ? null : level(server, node.dim());
            if (level == null) continue;
            dirty |= finishPass(level, node, st, rules, now);
            // lay the next planned site of this town
            if (pending != null && !pending.nodeId.equals(node.id())) continue;
            long laid = st.sites.stream().filter(s -> s.laid).count();
            Site next = st.sites.stream().filter(s -> !s.laid && now >= s.retryAt).findFirst().orElse(null);
            if (next == null || laid >= MAX_LAID) { if (pending != null && pending.nodeId.equals(node.id())) release(level); continue; }
            dirty |= layPass(level, node, st, next, now);
        }
        if (dirty) data.setDirty();
    }

    static ServerLevel level(MinecraftServer server, String dim) {
        ResourceLocation id = ResourceLocation.tryParse(dim);
        return id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
    }

    // ---- finish ----

    /** Observe and complete the laid sites of a town. True when the state changed. */
    static boolean finishPass(ServerLevel level, Town node, State st, Rules rules, long now) {
        boolean dirty = false;
        for (Site site : new ArrayList<>(st.sites)) {
            if (!site.laid) continue;
            if (site.parts.isEmpty()) { st.sites.remove(site); dirty = true; continue; } // state-only site of the first build
            Part p0 = site.parts.get(0);
            boolean watched = false;
            for (ServerPlayer pl : level.players()) {
                double dx = pl.getX() - p0.x, dz = pl.getZ() - p0.z;
                if (dx * dx + dz * dz <= (double) WATCH_RADIUS * WATCH_RADIUS) { watched = true; break; }
            }
            boolean was = site.awayAndBack;
            site.observe(watched, now, rules);
            if (site.awayAndBack != was) dirty = true;
            if (site.finished(now, rules)) {
                // "or when the chunk is next loaded after that time": not loaded yet -> wait for it
                if (!partsLoaded(level, node, st, site)) continue;
                complete(level, node, st, site, now);
                dirty = true;
            }
        }
        return dirty;
    }

    private static boolean partsLoaded(ServerLevel level, Town node, State st, Site site) {
        if (GrowthModel.kindOf(site.addition) == GrowthModel.Kind.RING) {
            int r = Math.max(st.palisadeR, st.stoneR);
            if (!Extras.ringLoaded(level, node.x(), node.z(), r)) return false;
        }
        for (Part p : site.parts)
            for (int cx = (p.x - 1) >> 4; cx <= (p.x + p.sx) >> 4; cx++)
                for (int cz = (p.z - 1) >> 4; cz <= (p.z + p.sz) >> 4; cz++)
                    if (level.getChunkSource().getChunkNow(cx, cz) == null) return false;
        return true;
    }

    /** Force-finish: every laid site of the town counts as done (debug command). Returns how many were due. */
    public static int forceFinish(MinecraftServer server, String nodeId) {
        GrowthSavedData data = GrowthSavedData.get(server);
        State st = data.state(nodeId);
        int n = 0;
        for (Site s : st.sites) if (s.laid) { s.awayAndBack = true; n++; }
        Town node = data.towns.get(nodeId);
        ServerLevel level = node == null ? null : level(server, node.dim());
        if (level != null && !st.frozen) finishPass(level, node, st, Rules.defaults(), server.overworld().getGameTime());
        data.setDirty();
        return n;
    }

    /** Replace a laid site by its buildings. Aborts (site re-planned) when a player built in the plot meanwhile. */
    static void complete(ServerLevel level, Town node, State st, Site site, long now) {
        Set<Long> props = new HashSet<>();
        for (long l : site.props) props.add(l);
        for (Part p : site.parts) {
            if (foreign(level, p, props) != null) {
                BlockPos at = foreign(level, p, props);
                LOG.info("[growingvillages] {}: player-built block at {} in the plot of {}; site cleaned, re-planned elsewhere", node.id(), at.toShortString(), p.template);
                cleanProps(level, site);
                site.unlay();
                site.attempts++;
                site.retryAt = now + 1200;
                return;
            }
        }
        VillageTemplates.Style style = VillageTemplates.styleAt(level, new BlockPos(node.x(), node.y(), node.z()), node.style());
        if (style == null) {
            cleanProps(level, site);
            st.sites.remove(site);
            return;
        }
        List<int[]> boxes = new ArrayList<>();
        for (Part p : site.parts) {
            if (p.template.startsWith("@")) {
                placeExtra(level, node, st, site, p, style, centreOf(level, node));
                boxes.add(p.box());
                st.plots.add(p.box());
                continue;
            }
            StructurePoolElement el = style.element(p.template);
            if (el == null) { LOG.warn("[growingvillages] template {} no longer in the pool; skipping", p.template); continue; }
            placeBuilding(level, p, el, node);
            boxes.add(p.box());
            st.plots.add(p.box());
            st.templates.add(p.template);
        }
        st.sites.remove(site);
        LOG.info("[growingvillages] {}: site {} finished -> {} building(s): {}", node.id(), site.addition, boxes.size(),
                site.parts.stream().map(p -> p.template).toList());
    }

    private static BlockPos centreOf(ServerLevel level, Town node) {
        return new BlockPos(node.x(), columnLoaded(level, node.x(), node.z()) ? groundTop(level, node.x(), node.z()) : node.y(), node.z());
    }

    private static void placeExtra(ServerLevel level, Town node, State st, Site site, Part p, VillageTemplates.Style style, BlockPos centre) {
        GrowthModel.Kind kind = GrowthModel.kindOf(site.addition);
        Set<Long> props = new HashSet<>();
        for (long l : site.props) props.add(l);
        cleanProps(level, site);
        if (kind == GrowthModel.Kind.RING) {
            String base = site.addition.contains("#") ? site.addition.substring(0, site.addition.indexOf('#')) : site.addition;
            int r = base.equals("palisade") ? st.palisadeR : st.stoneR;
            List<int[]> occupied = occupiedBoxes(level, centre, st);
            int n = Extras.ring(level, site.addition, style.prefix, centre.getX(), centre.getZ(), r, ExtrasPlan.gateAngle(node.id()), occupied, props, st.palisadeR, st.stoneR);
            LOG.info("[growingvillages] {}: {} built, {} columns at radius {}", node.id(), site.addition, n, r);
        } else {
            Extras.placePlot(level, p, style.prefix, surfaceBlock(level, p));
            connectPath(level, p);
        }
    }

    /** First player-built block in a part's plot (above the floor), or null. Props the glue placed and natural blocks do not count. */
    static BlockPos foreign(ServerLevel level, Part p, Set<Long> props) {
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        int top = Math.min(p.floorY + Math.max(p.sy, 4) + 2, level.getMaxBuildHeight() - 1);
        for (int x = p.x; x < p.x + p.sx; x++) for (int z = p.z; z < p.z + p.sz; z++)
            for (int y = p.floorY; y <= top; y++) {
                q.set(x, y, z);
                BlockState s = level.getBlockState(q);
                if (s.isAir() || props.contains(q.asLong())) continue;
                if (!GrowthPlan.isNatural(idOf(s))) return q.immutable();
            }
        return null;
    }

    private static String idOf(BlockState s) {
        ResourceLocation k = s.getBlock().builtInRegistryHolder().key().location();
        return k.toString();
    }

    private static void cleanProps(ServerLevel level, Site site) {
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        for (long l : site.props) {
            q.set(BlockPos.getX(l), BlockPos.getY(l), BlockPos.getZ(l));
            if (PROP_BLOCKS.contains(level.getBlockState(q).getBlock())) level.setBlock(q, Blocks.AIR.defaultBlockState(), 2);
        }
    }

    private static final Set<Block> PROP_BLOCKS = Set.of(Blocks.COBBLESTONE, Blocks.COBBLESTONE_SLAB, Blocks.SCAFFOLDING, Blocks.OAK_FENCE,
            Blocks.LANTERN, Blocks.OAK_LOG, Blocks.BARREL, Blocks.CRAFTING_TABLE, Blocks.STONE);

    private static void placeBuilding(ServerLevel level, Part p, StructurePoolElement el, Town node) {
        var manager = level.getServer().getStructureManager();
        Rotation rot = Rotation.values()[Math.floorMod(p.rot, 4)];
        // fill: the surface block next to the plot
        BlockState top = surfaceBlock(level, p);
        BlockState under = Blocks.DIRT.defaultBlockState();
        BlockPos origin0 = new BlockPos(p.x, p.floorY - 1, p.z);
        BoundingBox bb0 = el.getBoundingBox(manager, origin0, rot);
        BlockPos pos = origin0.offset(p.x - bb0.minX(), 0, p.z - bb0.minZ());
        BoundingBox bb = el.getBoundingBox(manager, pos, rot);
        // clear the plot (the site props, trees, bushes, a lumpy hill) and make the footprint ground
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        int topY = Math.min(bb.maxY() + 3, level.getMaxBuildHeight() - 1);
        for (int x = bb.minX(); x <= bb.maxX(); x++) for (int z = bb.minZ(); z <= bb.maxZ(); z++) {
            for (int y = pos.getY() + 1; y <= topY; y++) { q.set(x, y, z); if (!level.getBlockState(q).isAir()) level.setBlock(q, Blocks.AIR.defaultBlockState(), 2); }
            q.set(x, pos.getY(), z);
            level.setBlock(q, top, 2);
            for (int y = pos.getY() - 1; y >= pos.getY() - 7; y--) {
                q.set(x, y, z);
                BlockState s = level.getBlockState(q);
                if (s.isSolidRender(level, q) && s.getFluidState().isEmpty() && y < pos.getY() - 1) break;
                level.setBlock(q, under, 2);
            }
        }
        taper(level, bb, pos.getY(), top);   // sloped mound / gentle cut round the pad, no vertical-walled box
        boolean ok = el.place(manager, level, level.structureManager(), level.getChunkSource().getGenerator(), pos, pos, rot, bb,
                RandomSource.create(pos.asLong()), LiquidSettings.IGNORE_WATERLOGGING, false);
        if (!ok) LOG.warn("[growingvillages] {}: placing {} at {} reported failure", node.id(), p.template, pos.toShortString());
        connectPath(level, p);
    }

    /** Grass (or the plot's surroundings' ground) for the footprint layer under the building. */
    static BlockState surfaceBlock(ServerLevel level, Part p) {
        int[][] probes = {{p.x - 2, p.z + p.sz / 2}, {p.x + p.sx + 1, p.z + p.sz / 2}, {p.x + p.sx / 2, p.z - 2}, {p.x + p.sx / 2, p.z + p.sz + 1}};
        for (int[] o : probes) {
            if (level.getChunkSource().getChunkNow(o[0] >> 4, o[1] >> 4) == null) continue;
            int y = groundTop(level, o[0], o[1]) - 1;
            BlockState s = level.getBlockState(new BlockPos(o[0], y, o[1]));
            if (s.is(Blocks.GRASS_BLOCK) || s.is(BlockTags.SAND) || s.is(Blocks.PODZOL) || s.is(Blocks.SNOW_BLOCK)) return s;
            if (s.is(Blocks.DIRT_PATH) || s.is(Blocks.COARSE_DIRT) || s.is(Blocks.DIRT)) return Blocks.GRASS_BLOCK.defaultBlockState();
        }
        return Blocks.GRASS_BLOCK.defaultBlockState();
    }

    // ---- path ----

    /** Lays a dirt path from the plot edge to the nearest dirt path block (L-shaped, over natural ground only). */
    static void connectPath(ServerLevel level, Part p) {
        int[] hit = nearestPath(level, new int[] {p.x, p.z, p.x + p.sx - 1, p.z + p.sz - 1}, GrowthPlan.PATH_REACH);
        if (hit == null) return;
        int[] box = {p.x, p.z, p.x + p.sx - 1, p.z + p.sz - 1};
        // start: the box cell nearest the path cell, one step outside
        int sx = Math.max(box[0] - 1, Math.min(hit[0], box[2] + 1)), sz = Math.max(box[1] - 1, Math.min(hit[1], box[3] + 1));
        int x = sx, z = sz;
        int guard = 64;
        while ((x != hit[0] || z != hit[1]) && guard-- > 0) {
            pathCell(level, x, z);
            if (x != hit[0]) x += Integer.signum(hit[0] - x); else z += Integer.signum(hit[1] - z);
        }
    }

    private static void pathCell(ServerLevel level, int x, int z) {
        if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) return;
        int y = groundTop(level, x, z) - 1;
        BlockPos g = new BlockPos(x, y, z);
        BlockState s = level.getBlockState(g);
        if (!(s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.DIRT) || s.is(Blocks.COARSE_DIRT) || s.is(Blocks.PODZOL) || s.is(Blocks.MYCELIUM))) return;
        BlockPos above = g.above();
        BlockState a = level.getBlockState(above);
        if (!a.isAir() && !GrowthPlan.isNatural(idOf(a))) return;
        level.setBlock(g, Blocks.DIRT_PATH.defaultBlockState(), 2);
        if (!a.isAir() && a.getFluidState().isEmpty()) level.setBlock(above, Blocks.AIR.defaultBlockState(), 2);
    }

    /** Nearest dirt path column within {@code reach} blocks of the box edge (Chebyshev rings), as {x, z, ring}, or null. */
    static int[] nearestPath(ServerLevel level, int[] box, int reach) {
        for (int r = 1; r <= reach; r++) {
            for (int x = box[0] - r; x <= box[2] + r; x++) for (int z = box[1] - r; z <= box[3] + r; z++) {
                boolean edge = x == box[0] - r || x == box[2] + r || z == box[1] - r || z == box[3] + r;
                if (!edge) continue;
                if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) continue;
                int y = groundTop(level, x, z) - 1;
                if (level.getBlockState(new BlockPos(x, y, z)).is(Blocks.DIRT_PATH)) return new int[] {x, z, r};
            }
        }
        return null;
    }

    // ---- lay ----

    private static final class Pending {
        final String nodeId; final long[] box; final long started; final int cx, cz;
        final Map<Long, CompletableFuture<Optional<CompoundTag>>> reads = new HashMap<>();
        long[] held;
        Pending(String nodeId, long[] box, long started, int cx, int cz) { this.nodeId = nodeId; this.box = box; this.started = started; this.cx = cx; this.cz = cz; }
    }

    private static boolean allBoxLoaded(ServerLevel level, long[] box) {
        for (long c : box) if (level.getChunkSource().getChunkNow(StableChunkLoad.x(c), StableChunkLoad.z(c)) == null) return false;
        return true;
    }

    private static void release(ServerLevel level) {
        Pending p = pending;
        pending = null;
        if (p == null || p.held == null) return;
        var src = level.getChunkSource();
        for (long c : p.held) { ChunkPos cp = new ChunkPos(StableChunkLoad.x(c), StableChunkLoad.z(c)); src.removeRegionTicket(TICKET, cp, 0, cp); }
    }

    /** Brings the chunks round the town in without blocking, then lays the site. True when state changed. */
    static boolean layPass(ServerLevel level, Town node, State st, Site site, long now) {
        long[] box = StableChunkLoad.box(node.x(), node.z(), LAY_RADIUS);
        if (pending == null && allBoxLoaded(level, box)) return layNow(level, node, st, site, now);
        var src = level.getChunkSource();
        if (pending == null) {
            Pending p = new Pending(node.id(), box, now, node.x(), node.z());
            for (long c : box) {
                int x = StableChunkLoad.x(c), z = StableChunkLoad.z(c);
                if (src.getChunkNow(x, z) != null) continue;
                p.reads.put(c, src.chunkMap.read(new ChunkPos(x, z)));
            }
            pending = p;
            return false;
        }
        Pending p = pending;
        if (now - p.started > LOAD_TIMEOUT) {
            LOG.info("[growingvillages] {}: chunks round the town not loaded in time; retrying later", node.id());
            release(level); site.retryAt = now + LOAD_TIMEOUT; return true;
        }
        if (p.held == null) {
            for (CompletableFuture<Optional<CompoundTag>> f : p.reads.values()) if (!f.isDone()) return false;
            long[] held = StableChunkLoad.toHold(p.box, p.cx, p.cz, c -> {
                var f = p.reads.get(c);
                if (f == null) return StableChunkLoad.Header.IN_MEMORY;
                Optional<CompoundTag> tag = f.isCompletedExceptionally() ? Optional.empty() : f.getNow(Optional.empty());
                return tag.isPresent() && StableChunkLoad.isFullStatus(tag.get().getString("Status")) ? StableChunkLoad.Header.FULL : StableChunkLoad.Header.NOT_FULL;
            });
            p.reads.clear();
            if (held == null) {
                LOG.info("[growingvillages] {}: the chunks at the town centre are not generated; retrying later", node.id());
                release(level); site.retryAt = now + 6000; return true;
            }
            p.held = held;
            for (long c : held) { ChunkPos cp = new ChunkPos(StableChunkLoad.x(c), StableChunkLoad.z(c)); src.addRegionTicket(TICKET, cp, 0, cp); }
            return false;
        }
        if (!StableChunkLoad.allLoaded(p.held, c -> src.getChunkNow(StableChunkLoad.x(c), StableChunkLoad.z(c)) != null)) return false;
        try { return layNow(level, node, st, site, now); }
        finally { release(level); }
    }

    private static boolean layNow(ServerLevel level, Town node, State st, Site site, long now) {
        // the node's y is whatever the graph recorded; the ground at its column is what plots are compared with
        BlockPos centre = new BlockPos(node.x(), columnLoaded(level, node.x(), node.z()) ? groundTop(level, node.x(), node.z()) : node.y(), node.z());
        VillageTemplates.Style style = VillageTemplates.styleAt(level, centre, node.style());
        long seed = (node.id().hashCode() * 31L + st.steps) * 31L + site.addition.hashCode();
        if (style == null) { st.sites.remove(site); return true; }
        GrowthModel.Kind kind = GrowthModel.kindOf(site.addition);
        List<TemplateInfo> plan = GrowthPlan.chooseInSet(style.prefix, style.infos, site.tier, Set.copyOf(st.templates), seed);
        if (kind != GrowthModel.Kind.BUILDING) {
            // an extra (tower, field, ring, campfire) always comes with one building that has a bed
            TemplateInfo bedHouse = plan.stream().filter(TemplateInfo::bed).findFirst().orElse(null);
            plan = new ArrayList<>();
            if (bedHouse != null) plan.add(bedHouse);
        }
        if (plan.isEmpty()) {
            LOG.info("[growingvillages] {}: no template with a bed in the set {}; dropping the step", node.id(), style.prefix);
            st.sites.remove(site);
            return true;
        }
        List<int[]> occupied = occupiedBoxes(level, centre, st);
        Set<Long> propsOfOthers = new HashSet<>();
        for (Site o : st.sites) for (long l : o.props) propsOfOthers.add(l);
        List<Part> parts = new ArrayList<>();
        List<TemplateInfo> work = new ArrayList<>(plan);
        if (kind == GrowthModel.Kind.RING) {
            Part gate = ringSite(level, centre, node, st, site, occupied);
            if (gate == null) { site.attempts++; site.retryAt = now + 2400; return true; }
            parts.add(gate);
            occupied.add(gate.box());
        } else if (kind != GrowthModel.Kind.BUILDING) {
            int[] sz = Extras.size(kind);
            work.add(0, new TemplateInfo(Extras.templateFor(site.addition), sz[0], sz[1], sz[2], false, false, -1));
        }
        for (int i = 0; i < work.size(); i++) {
            Map<String, Integer> why = new java.util.TreeMap<>();
            int minR = RING_MIN + Math.max(work.get(i).sx(), work.get(i).sz()) / 2;
            if (kind == GrowthModel.Kind.FIELD && work.get(i).id().startsWith("@")) {
                int wall = Math.max(st.stoneR, st.palisadeR);
                minR = Math.max(minR, Math.min(wall + 6, RING_MAX - 8)); // fields lie outside the walls
            }
            Part p = findPlot(level, centre, work.get(i), occupied, propsOfOthers, seed + i * 7919L, why, minR);
            if (p == null) {
                site.attempts++;
                site.retryAt = now + 2400;
                LOG.info("[growingvillages] {}: no plot for {} ({} of {}), attempt {}; candidates rejected on {}", node.id(), work.get(i).id(), i + 1, work.size(), site.attempts, why);
                if (site.attempts >= MAX_ATTEMPTS) { LOG.warn("[growingvillages] {}: giving up on step {}", node.id(), site.addition); st.sites.remove(site); }
                return true;
            }
            parts.add(p);
            occupied.add(p.box());
        }
        List<Long> props = new ArrayList<>();
        for (Part p : parts) layProps(level, p, props);
        site.parts.clear();
        site.parts.addAll(parts);
        site.props = props.stream().mapToLong(Long::longValue).toArray();
        site.lay(now);
        LOG.info("[growingvillages] {}: construction site laid for {}: {}", node.id(), site.addition,
                parts.stream().map(p -> p.template + "@" + p.x + "," + p.floorY + "," + p.z + " rot" + p.rot).toList());
        return true;
    }

    /** The visible site of a ring step: a 3x3 plot at the gate cell. Fixes the ring's radius in the state. */
    private static Part ringSite(ServerLevel level, BlockPos centre, Town node, State st, Site site, List<int[]> occupied) {
        String base = site.addition.contains("#") ? site.addition.substring(0, site.addition.indexOf('#')) : site.addition;
        if (st.palisadeR == 0 && base.equals("palisade")) st.palisadeR = ExtrasPlan.ringRadius(centre.getX(), centre.getZ(), occupied, 6);
        if (st.stoneR == 0 && !base.equals("palisade")) st.stoneR = (st.palisadeR > 0 ? st.palisadeR : ExtrasPlan.ringRadius(centre.getX(), centre.getZ(), occupied, 6)) + 4;
        int r = base.equals("palisade") ? st.palisadeR : st.stoneR;
        int[] g = ExtrasPlan.gateCell(centre.getX(), centre.getZ(), r, ExtrasPlan.gateAngle(node.id()));
        LOG.info("[growingvillages] {}: {} will run at radius {}, gate at {},{}", node.id(), site.addition, r, g[0], g[1]);
        if (!columnLoaded(level, g[0] - 2, g[1] - 2) || !columnLoaded(level, g[0] + 2, g[1] + 2)) return null;
        int floor = groundTop(level, g[0], g[1]);
        return new Part(Extras.templateFor(site.addition), g[0] - 1, floor - 1, g[1] - 1, 3, 4, 3, 0, floor);
    }

    /** Boxes {x0,z0,x1,z1} of every structure piece known in the loaded chunks round the centre, plus growth plots and sites. */
    static List<int[]> occupiedBoxes(ServerLevel level, BlockPos centre, State st) {
        List<int[]> out = new ArrayList<>();
        int r = (LAY_RADIUS + 32) >> 4;
        for (int cx = (centre.getX() >> 4) - r; cx <= (centre.getX() >> 4) + r; cx++)
            for (int cz = (centre.getZ() >> 4) - r; cz <= (centre.getZ() >> 4) + r; cz++) {
                if (!(level.getChunkSource().getChunkNow(cx, cz) instanceof LevelChunk ch)) continue;
                for (StructureStart start : ch.getAllStarts().values()) {
                    if (!start.isValid()) continue;
                    for (var piece : start.getPieces()) { BoundingBox b = piece.getBoundingBox(); out.add(new int[] {b.minX(), b.minZ(), b.maxX(), b.maxZ()}); }
                }
            }
        out.addAll(st.plots);
        for (Site s : st.sites) for (Part p : s.parts) out.add(p.box());
        return out;
    }

    static int groundTop(ServerLevel level, int x, int z) {
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        while (y > level.getMinBuildHeight() + 1) {
            BlockState b = level.getBlockState(new BlockPos(x, y - 1, z));
            if (b.is(BlockTags.LOGS) || b.is(BlockTags.LEAVES) || b.is(Blocks.VINE) || b.isAir()) y--; else break;
        }
        return y;
    }

    static boolean buildableGround(BlockState s) {
        if (!s.getFluidState().isEmpty()) return false;
        return s.is(BlockTags.DIRT) || s.is(Blocks.DIRT_PATH) || s.is(BlockTags.SAND) || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.TERRACOTTA)
                || s.is(Blocks.GRAVEL) || s.is(Blocks.CLAY) || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.MUD) || s.is(Blocks.SANDSTONE) || s.is(Blocks.RED_SANDSTONE);
    }

    /** Any water column (surface, the block under it or the ground block itself) in the box; unloaded columns count as water (reject). */
    static boolean waterNear(ServerLevel level, int[] box) {
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        for (int x = box[0]; x <= box[2]; x++) for (int z = box[1]; z <= box[3]; z++) {
            if (!columnLoaded(level, x, z)) return true;
            int y = groundTop(level, x, z);
            for (int dy = -2; dy <= 1; dy++) { q.set(x, y + dy, z); if (!level.getBlockState(q).getFluidState().isEmpty()) return true; }
            int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z), surf = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            if (surf > top + 0 && !level.getBlockState(q.set(x, surf - 1, z)).getFluidState().isEmpty()) return true;
        }
        return false;
    }

    /**
     * Sloped natural mound / gentle cut round the pad : out to {@link GrowthPlan#TAPER_REACH} blocks from the
     * footprint the surface is brought to {@link GrowthPlan#taperTop} (fill 1:1 with the ground's own surface block over dirt,
     * or cut), so the pad never stands on a vertical-walled box. Columns with water are left alone.
     */
    private static void taper(ServerLevel level, BoundingBox bb, int padTop, BlockState top) {
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        int r = GrowthPlan.TAPER_REACH;
        for (int x = bb.minX() - r; x <= bb.maxX() + r; x++) for (int z = bb.minZ() - r; z <= bb.maxZ() + r; z++) {
            int d = Math.max(Math.max(bb.minX() - x, x - bb.maxX()), Math.max(bb.minZ() - z, z - bb.maxZ()));
            if (d < 1 || !columnLoaded(level, x, z)) continue;
            int nat = groundTop(level, x, z) - 1;   // top solid block y
            q.set(x, nat, z);
            BlockState natState = level.getBlockState(q);
            if (!level.getBlockState(q.set(x, nat + 1, z)).getFluidState().isEmpty() || !natState.getFluidState().isEmpty() || !buildableGround(natState)) continue;
            int want = GrowthPlan.taperTop(nat, padTop, d);
            if (want == nat) continue;
            if (!columnIsNatural(level, q, x, z, Math.min(nat, want), Math.max(nat, want) + 3)) continue;   // never touch a column holding anyone's build
            BlockState surface = natState;
            if (want > nat) {
                for (int y = nat; y < want; y++) level.setBlock(q.set(x, y, z), Blocks.DIRT.defaultBlockState(), 2);
                level.setBlock(q.set(x, want, z), surface, 2);
            } else {
                for (int y = nat; y > want; y--) level.setBlock(q.set(x, y, z), Blocks.AIR.defaultBlockState(), 2);
                level.setBlock(q.set(x, want, z), surface, 2);
            }
            for (int y = want + 1; y <= want + 3; y++) { q.set(x, y, z); BlockState s = level.getBlockState(q); if (!s.isAir() && s.getFluidState().isEmpty() && !s.isSolidRender(level, q)) level.setBlock(q, Blocks.AIR.defaultBlockState(), 2); }
        }
    }

    /** Every block in the column's y range is natural terrain / landscaping ({@link GrowthPlan#columnTaperable}); path, planks, fences, doors, torches, glass, beds, workstations... are not. */
    private static boolean columnIsNatural(ServerLevel level, BlockPos.MutableBlockPos q, int x, int z, int yLo, int yHi) {
        List<String> ids = new ArrayList<>();
        for (int y = Math.max(yLo, level.getMinBuildHeight()); y <= Math.min(yHi, level.getMaxBuildHeight() - 1); y++) {
            q.set(x, y, z);
            ids.add(idOf(level.getBlockState(q)));
        }
        return GrowthPlan.columnTaperable(ids);
    }

    private static boolean columnLoaded(ServerLevel level, int x, int z) { return level.getChunkSource().getChunkNow(x >> 4, z >> 4) != null; }

    /** The best plot for a template on rings round the centre, or null. See the class comment for the rules. */
    static Part findPlot(ServerLevel level, BlockPos centre, TemplateInfo t, List<int[]> occupied, Set<Long> props, long seed, Map<String, Integer> why, int minR) {
        int big = Math.max(t.sx(), t.sz());
        Part best = null; double bestScore = Double.MAX_VALUE; int valid = 0;
        for (int[] c : GrowthPlan.candidates(centre.getX(), centre.getZ(), minR, RING_MAX, RING_STEP, PER_RING, seed)) {
            if (valid >= VALID_WANTED) break;
            // first a square probe box to find the path, then the real rotated box
            int[] probe = GrowthPlan.boxAround(c[0], c[1], big, big);
            if (!GrowthPlan.clear(probe, occupied, GrowthPlan.GAP)) { why.merge("occupied", 1, Integer::sum); continue; }
            if (!columnLoaded(level, probe[0] - 4, probe[1] - 4) || !columnLoaded(level, probe[2] + 4, probe[3] + 4)
                    || !columnLoaded(level, probe[0] - 4, probe[3] + 4) || !columnLoaded(level, probe[2] + 4, probe[1] - 4)) { why.merge("unloaded", 1, Integer::sum); continue; }
            int[] path = nearestPath(level, probe, GrowthPlan.PATH_REACH);
            int toward = path != null ? GrowthPlan.facing(path[0] - c[0], path[1] - c[1]) : GrowthPlan.facing(centre.getX() - c[0], centre.getZ() - c[1]);
            int rot = GrowthPlan.rotationSteps(t.front(), toward);
            int[] sz = GrowthPlan.rotatedSize(t.sx(), t.sz(), rot);
            int[] box = GrowthPlan.boxAround(c[0], c[1], sz[0], sz[1]);
            if (!GrowthPlan.clear(box, occupied, GrowthPlan.GAP)) { why.merge("occupied", 1, Integer::sum); continue; }
            // ground
            int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE; long sum = 0; int n = 0; boolean ok = true;
            for (int x = box[0]; x <= box[2] && ok; x++) for (int z = box[1]; z <= box[3] && ok; z++) {
                if (!columnLoaded(level, x, z)) { ok = false; break; }
                int y = groundTop(level, x, z);
                BlockState below = level.getBlockState(new BlockPos(x, y - 1, z));
                if (!buildableGround(below) || !level.getBlockState(new BlockPos(x, y, z)).getFluidState().isEmpty()) ok = false;
                lo = Math.min(lo, y); hi = Math.max(hi, y); sum += y; n++;
            }
            if (!ok) { why.merge("ground/water/unloaded", 1, Integer::sum); continue; }
            if (waterNear(level, GrowthPlan.waterBox(box))) { why.merge("water/river within 2 blocks", 1, Integer::sum); continue; }
            if (!GrowthPlan.siteOk(false, lo, hi, GrowthConfig.maxGroundRange())) { why.merge("slope", 1, Integer::sum); continue; }
            int floor = (int) Math.round(sum / (double) n);
            if (Math.abs(floor - centre.getY()) > 12) { why.merge("height vs centre", 1, Integer::sum); continue; }
            // player-built protection
            if (!clearOfPlayerBuilds(level, box, floor, t.sy(), occupied, props)) { why.merge("player-built block near", 1, Integer::sum); continue; }
            valid++;
            double score = GrowthPlan.score(Math.hypot(c[0] - centre.getX(), c[1] - centre.getZ()), path == null ? Double.NaN : path[2], hi - lo);
            if (score < bestScore) {
                bestScore = score;
                best = new Part(t.id(), box[0], floor - 1, box[1], sz[0], t.sy(), sz[1], rot, floor);
            }
        }
        return best;
    }

    /**
     * Player-built protection (heuristic). Scans the plot grown by {@link GrowthPlan#PLAYER_MARGIN} from two below the
     * ground to the building's height: any block that is not natural terrain ({@link GrowthPlan#isNatural}), not inside
     * a recorded structure piece or earlier growth building ({@code occupied}) and not a growth prop counts as
     * player-built, and the plot is refused. Limits: edits inside a village's piece boxes are invisible (they read as
     * worldgen), underground builds below the scan are ignored, a player's own wood/leaves/flowers pass as natural.
     */
    static boolean clearOfPlayerBuilds(ServerLevel level, int[] box, int floor, int height, List<int[]> occupied, Set<Long> props) {
        int m = GrowthPlan.PLAYER_MARGIN;
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        int yLo = Math.max(level.getMinBuildHeight(), floor - 2), yHi = Math.min(level.getMaxBuildHeight() - 1, floor + Math.max(height, 4) + m);
        for (int x = box[0] - m; x <= box[2] + m; x++) for (int z = box[1] - m; z <= box[3] + m; z++) {
            if (!columnLoaded(level, x, z)) return false;
            boolean inPiece = false;
            for (int[] o : occupied) if (x >= o[0] && x <= o[2] && z >= o[1] && z <= o[3]) { inPiece = true; break; }
            if (inPiece) continue;
            for (int y = yLo; y <= yHi; y++) {
                q.set(x, y, z);
                if (props.contains(q.asLong())) continue;
                BlockState s = level.getBlockState(q);
                if (s.isAir()) continue;
                if (!GrowthPlan.isNatural(idOf(s))) return false;
            }
        }
        return true;
    }

    // ---- the site ----

    /** Lays the construction site of one part: cleared plot, foundation outline, scaffolding, fence posts and lantern, material piles. */
    static void layProps(ServerLevel level, Part p, List<Long> props) {
        int f = p.floorY;
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        for (int x = p.x; x < p.x + p.sx; x++) for (int z = p.z; z < p.z + p.sz; z++) {
            // minimal clearing: trees, bushes, hill tops up to the height of the scaffolding
            for (int y = f; y <= f + 5; y++) { q.set(x, y, z); BlockState s = level.getBlockState(q); if (!s.isAir() && s.getFluidState().isEmpty()) level.setBlock(q, Blocks.AIR.defaultBlockState(), 2); }
            boolean edge = x == p.x || x == p.x + p.sx - 1 || z == p.z || z == p.z + p.sz - 1;
            // ground layer f-1: fill holes, then the foundation outline (cobblestone) or cleared dirt
            for (int y = f - 2; y >= f - 6; y--) { q.set(x, y, z); BlockState s = level.getBlockState(q); if (s.isSolidRender(level, q) && s.getFluidState().isEmpty()) break; level.setBlock(q, Blocks.DIRT.defaultBlockState(), 2); }
            q.set(x, f - 1, z);
            if (edge) { level.setBlock(q, Blocks.COBBLESTONE.defaultBlockState(), 2); props.add(q.asLong()); }
            else level.setBlock(q, Blocks.COARSE_DIRT.defaultBlockState(), 2);
            if (edge) { q.set(x, f, z); level.setBlock(q, Blocks.COBBLESTONE_SLAB.defaultBlockState(), 2); props.add(q.asLong()); }
        }
        int x0 = p.x, x1 = p.x + p.sx - 1, z0 = p.z, z1 = p.z + p.sz - 1;
        // scaffolding towers on two opposite corners, fence posts with a lantern on the other two
        for (int h = 1; h <= 4; h++) { put(level, props, x0, f + h, z0, Blocks.SCAFFOLDING.defaultBlockState()); put(level, props, x1, f + h, z1, Blocks.SCAFFOLDING.defaultBlockState()); }
        for (int h = 1; h <= 2; h++) { put(level, props, x1, f + h, z0, Blocks.OAK_FENCE.defaultBlockState()); put(level, props, x0, f + h, z1, Blocks.OAK_FENCE.defaultBlockState()); }
        put(level, props, x1, f + 3, z0, Blocks.LANTERN.defaultBlockState());
        put(level, props, x0, f + 3, z1, Blocks.LANTERN.defaultBlockState());
        // material piles on interior cells (plots are >= 3 wide, so there may be one cell only)
        int ix0 = x0 + 1, ix1 = x1 - 1, iz0 = z0 + 1, iz1 = z1 - 1;
        if (ix1 < ix0 || iz1 < iz0) return;
        BlockState logX = Blocks.OAK_LOG.defaultBlockState().setValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS, Direction.Axis.X);
        put(level, props, ix0, f, iz0, logX);
        if (ix1 > ix0) put(level, props, ix0 + 1, f, iz0, logX);
        if (ix1 > ix0) put(level, props, ix0, f + 1, iz0, logX);
        if (iz1 > iz0) { put(level, props, ix1, f, iz1, Blocks.COBBLESTONE.defaultBlockState()); put(level, props, ix1, f + 1, iz1, Blocks.COBBLESTONE_SLAB.defaultBlockState()); }
        if (iz1 > iz0 && ix1 > ix0) { put(level, props, ix1, f, iz0, Blocks.BARREL.defaultBlockState()); put(level, props, ix0, f, iz1, Blocks.CRAFTING_TABLE.defaultBlockState()); }
    }

    private static void put(ServerLevel level, List<Long> props, int x, int y, int z, BlockState s) {
        BlockPos p = new BlockPos(x, y, z);
        level.setBlock(p, s, 2);
        props.add(p.asLong());
    }
}
