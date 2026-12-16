package io.github.connerkward.growingvillages;

import io.github.connerkward.growingvillages.GrowthModel.Kind;
import io.github.connerkward.growingvillages.GrowthModel.Part;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FarmBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.util.List;

/**
 * The mod's own procedural additions, built entirely from vanilla blocks: watchtowers, fields, campfire rings, and the
 * palisade / stone wall rings with their gates. Additive only: every placement checks the target is air or natural
 * and skips the column otherwise, so nothing a player or an earlier tier built is replaced.
 */
final class Extras {
    private Extras() {}

    /** Blocks of one style. */
    record Mat(Block log, Block planks, Block slab, Block fence) {
        static Mat of(String prefix) {
            String p = prefix == null ? "" : prefix;
            if (p.contains("desert") || p.contains("savanna")) return new Mat(Blocks.ACACIA_LOG, Blocks.ACACIA_PLANKS, Blocks.ACACIA_SLAB, Blocks.ACACIA_FENCE);
            if (p.contains("taiga") || p.contains("snowy")) return new Mat(Blocks.SPRUCE_LOG, Blocks.SPRUCE_PLANKS, Blocks.SPRUCE_SLAB, Blocks.SPRUCE_FENCE);
            return new Mat(Blocks.OAK_LOG, Blocks.OAK_PLANKS, Blocks.OAK_SLAB, Blocks.OAK_FENCE);
        }
    }

    static String templateFor(String additionId) {
        return "@" + (additionId.contains("#") ? additionId.substring(0, additionId.indexOf('#')) : additionId);
    }

    /** Footprint of an extra: sx, sy, sz. */
    static int[] size(Kind k) {
        return switch (k) {
            case TOWER -> new int[] {5, 10, 5};
            case FIELD -> new int[] {9, 2, 9};
            case CAMPFIRE -> new int[] {5, 2, 5};
            case RING -> new int[] {3, 4, 3};
            default -> new int[] {5, 5, 5};
        };
    }

    // ---- single-plot pieces ----

    static void placePlot(ServerLevel level, Part p, String prefix, net.minecraft.world.level.block.state.BlockState surface) {
        String t = p.template.substring(1);
        Mat m = Mat.of(prefix);
        pad(level, p, surface);
        switch (GrowthModel.kindOf(t)) {
            case TOWER -> tower(level, p, t.equals("tower_stone"), m);
            case FIELD -> field(level, p);
            case CAMPFIRE -> campfire(level, p, m);
            default -> { }
        }
    }

    /** Level the footprint: clear above the floor, ground block at floor-1, dirt below down to solid. */
    private static void pad(ServerLevel level, Part p, BlockState surface) {
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        int f = p.floorY;
        for (int x = p.x; x < p.x + p.sx; x++) for (int z = p.z; z < p.z + p.sz; z++) {
            for (int y = f; y <= f + p.sy; y++) { q.set(x, y, z); if (!level.getBlockState(q).isAir()) level.setBlock(q, Blocks.AIR.defaultBlockState(), 2); }
            level.setBlock(q.set(x, f - 1, z), surface, 2);
            for (int y = f - 2; y >= f - 7; y--) {
                q.set(x, y, z);
                BlockState s = level.getBlockState(q);
                if (s.isSolidRender(level, q) && s.getFluidState().isEmpty()) break;
                level.setBlock(q, Blocks.DIRT.defaultBlockState(), 2);
            }
        }
    }

    private static void tower(ServerLevel level, Part p, boolean stone, Mat m) {
        BlockState post = stone ? Blocks.STONE_BRICKS.defaultBlockState() : m.log().defaultBlockState();
        BlockState floor = stone ? Blocks.STONE_BRICKS.defaultBlockState() : m.planks().defaultBlockState();
        BlockState wall = stone ? Blocks.STONE_BRICKS.defaultBlockState() : m.planks().defaultBlockState();
        BlockState rail = stone ? Blocks.STONE_BRICK_WALL.defaultBlockState() : m.fence().defaultBlockState();
        BlockState slab = (stone ? Blocks.STONE_BRICK_SLAB : m.slab()).defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
        int f = p.floorY, x0 = p.x, x1 = p.x + 4, z0 = p.z, z1 = p.z + 4;
        for (int h = 0; h <= 8; h++) for (int[] c : new int[][] {{x0, z0}, {x1, z0}, {x0, z1}, {x1, z1}}) set(level, c[0], f + h, c[1], post);
        for (int h = 1; h <= 4; h++) for (int x = x0 + 1; x < x1; x++) set(level, x, f + h, z0, wall);   // north wall the ladder leans on
        int lx = x0 + 2, lz = z0 + 1;
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) if (!(x == lx && z == lz)) set(level, x, f + 5, z, floor);
        BlockState ladder = Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.SOUTH);
        for (int h = 1; h <= 5; h++) set(level, lx, f + h, lz, ladder);
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) {
            boolean edge = x == x0 || x == x1 || z == z0 || z == z1;
            if (edge && !((x == x0 || x == x1) && (z == z0 || z == z1))) set(level, x, f + 6, z, rail);
            set(level, x, f + 9, z, slab);
        }
        set(level, p.x + 2, f + 8, p.z + 2, Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true));
        set(level, p.x + 2, f + 9, p.z + 2, slab); // keeps the lantern's support
    }

    private static void field(ServerLevel level, Part p) {
        int f = p.floorY;
        Block[] crops = {Blocks.WHEAT, Blocks.CARROTS, Blocks.POTATOES};
        int cx = p.x + 4, cz = p.z + 4;
        for (int x = p.x; x < p.x + 9; x++) for (int z = p.z; z < p.z + 9; z++) {
            if (x == cx && z == cz) { set(level, x, f - 1, z, Blocks.WATER.defaultBlockState()); continue; }
            set(level, x, f - 1, z, Blocks.FARMLAND.defaultBlockState().setValue(FarmBlock.MOISTURE, 7));
            set(level, x, f, z, crops[Math.floorMod(x - p.x, 3)].defaultBlockState().setValue(CropBlock.AGE, 7));
        }
    }

    private static void campfire(ServerLevel level, Part p, Mat m) {
        int f = p.floorY, cx = p.x + 2, cz = p.z + 2;
        for (int x = p.x; x < p.x + 5; x++) for (int z = p.z; z < p.z + 5; z++)
            if (Math.abs(x - cx) + Math.abs(z - cz) <= 2) set(level, x, f - 1, z, Blocks.COARSE_DIRT.defaultBlockState());
        set(level, cx, f, cz, Blocks.CAMPFIRE.defaultBlockState());
        BlockState across = m.log().defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
        BlockState along = m.log().defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Z);
        set(level, cx - 2, f, cz, along); set(level, cx + 2, f, cz, along);
        set(level, cx, f, cz - 2, across); set(level, cx, f, cz + 2, across);
    }

    private static void set(ServerLevel level, int x, int y, int z, BlockState s) { level.setBlock(new BlockPos(x, y, z), s, 2); }

    // ---- rings ----

    /** Chunks of the ring box are all loaded. */
    static boolean ringLoaded(ServerLevel level, int cx, int cz, int r) {
        for (int x = (cx - r - 1) >> 4; x <= (cx + r + 1) >> 4; x++)
            for (int z = (cz - r - 1) >> 4; z <= (cz + r + 1) >> 4; z++)
                if (level.getChunkSource().getChunkNow(x, z) == null) return false;
        return true;
    }

    /**
     * Builds a ring at radius r: a palisade of log posts or a stone wall, a gap at the gate (a gate arch for
     * {@code gate_stone}). Skips every column that is inside a building box, near water, a road, or whose space is
     * not air/natural, or that lies within the player-build margin. Returns the number of columns built.
     */
    static int ring(ServerLevel level, String additionId, String prefix, int cx, int cz, int r, double gateAngle,
                    List<int[]> occupied, java.util.Set<Long> props, int... ringRadii) {
        Kind k = GrowthModel.kindOf(additionId);
        String base = additionId.contains("#") ? additionId.substring(0, additionId.indexOf('#')) : additionId;
        Mat m = Mat.of(prefix);
        boolean stone = !base.equals("palisade");
        int built = 0;
        if (base.equals("gate_stone")) { gate(level, cx, cz, r, gateAngle); return 1; }
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        for (int[] c : ExtrasPlan.ringCells(cx, cz, r)) {
            int x = c[0], z = c[1];
            if (ExtrasPlan.inGate(x, z, cx, cz, r, gateAngle) || ExtrasPlan.insideAny(x, z, occupied)) continue;
            if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) continue;
            int y = GrowthBuilder.groundTop(level, x, z);
            if (level.getBlockState(q.set(x, y - 1, z)).is(Blocks.SNOW)) y--; // snow layers sit on the ground; build from the ground
            BlockState below = level.getBlockState(q.set(x, y - 1, z));
            if (!below.getFluidState().isEmpty() || below.is(net.minecraft.world.level.block.Blocks.DIRT_PATH) || !GrowthBuilder.buildableGround(below)) continue;
            int h = stone ? 5 : 4;
            boolean free = true;
            for (int dy = 0; dy < h && free; dy++) { BlockState s = level.getBlockState(q.set(x, y + dy, z)); if (!s.isAir() && !GrowthPlan.isNatural(idOf(s))) free = false; }
            if (!free || playerBuiltNear(level, x, z, y, h, cx, cz, occupied, props, ringRadii)) continue;
            for (int dy = 0; dy < h; dy++) {
                BlockState s = stone ? (dy == h - 1 ? Blocks.STONE_BRICK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM) : Blocks.STONE_BRICKS.defaultBlockState())
                        : (dy == h - 1 ? m.fence().defaultBlockState() : m.log().defaultBlockState());
                level.setBlock(q.set(x, y + dy, z), s, 2);
            }
            built++;
        }
        return built;
    }

    /**
     * Player-built protection for one wall column: any block within the margin that is not natural, not inside a
     * recorded building box, not a growth prop and not part of one of the town's own wall rings (columns within one
     * block of a ring radius) is a player's, and the column is skipped.
     */
    private static boolean playerBuiltNear(ServerLevel level, int x, int z, int y, int h, int cx, int cz, List<int[]> occupied,
                                           java.util.Set<Long> props, int[] ringRadii) {
        int m = GrowthPlan.PLAYER_MARGIN;
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        for (int dx = -m; dx <= m; dx++) for (int dz = -m; dz <= m; dz++) {
            int bx = x + dx, bz = z + dz;
            if (level.getChunkSource().getChunkNow(bx >> 4, bz >> 4) == null) return true;
            if (ExtrasPlan.insideAny(bx, bz, occupied) || ExtrasPlan.onRing(bx, bz, cx, cz, ringRadii)) continue;
            for (int by = Math.max(level.getMinBuildHeight(), y - 2); by <= Math.min(level.getMaxBuildHeight() - 1, y + h + m); by++) {
                q.set(bx, by, bz);
                if (props.contains(q.asLong())) continue;
                BlockState s = level.getBlockState(q);
                if (!s.isAir() && !GrowthPlan.isNatural(idOf(s))) return true;
            }
        }
        return false;
    }

    private static void gate(ServerLevel level, int cx, int cz, int r, double gateAngle) {
        int[] g = ExtrasPlan.gateCell(cx, cz, r, gateAngle);
        // two stone posts either side of the gap and a lintel across it, along the wall's tangent
        double tx = -Math.sin(gateAngle), tz = Math.cos(gateAngle);
        int[] a = {g[0] + (int) Math.round(tx * 2), g[1] + (int) Math.round(tz * 2)};
        int[] b = {g[0] - (int) Math.round(tx * 2), g[1] - (int) Math.round(tz * 2)};
        for (int[] c : new int[][] {a, b}) {
            if (level.getChunkSource().getChunkNow(c[0] >> 4, c[1] >> 4) == null) continue;
            int y = GrowthBuilder.groundTop(level, c[0], c[1]);
            for (int h = 0; h < 6; h++) tryPlace(level, c[0], y + h, c[1], Blocks.STONE_BRICKS.defaultBlockState());
            tryPlace(level, c[0], y + 6, c[1], Blocks.LANTERN.defaultBlockState());
        }
        int y = GrowthBuilder.groundTop(level, g[0], g[1]) + 5;
        int n = 2 * 2 + 1;
        for (int i = 0; i < n; i++) {
            int x = a[0] + (int) Math.round((b[0] - a[0]) * (i / (double) (n - 1))), z = a[1] + (int) Math.round((b[1] - a[1]) * (i / (double) (n - 1)));
            tryPlace(level, x, y, z, Blocks.STONE_BRICKS.defaultBlockState());
        }
    }

    private static void tryPlace(ServerLevel level, int x, int y, int z, BlockState s) {
        BlockPos p = new BlockPos(x, y, z);
        BlockState cur = level.getBlockState(p);
        if (cur.isAir() || GrowthPlan.isNatural(idOf(cur))) level.setBlock(p, s, 2);
    }

    private static String idOf(BlockState s) { return s.getBlock().builtInRegistryHolder().key().location().toString(); }
}
