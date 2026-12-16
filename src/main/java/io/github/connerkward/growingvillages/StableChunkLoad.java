package io.github.connerkward.growingvillages;

import java.util.Arrays;
import java.util.function.LongFunction;
import java.util.function.LongPredicate;

/**
 * Pure part of {@link RoadStableAddon}'s chunk loading round a road gate . The addon used to read each chunk's
 * saved header with a blocking {@code read(...).join()} and then pull the chunks in with a blocking
 * {@code getChunk(FULL, true)} on the server thread; promoting an edge chunk made its neighbours generate behind Country
 * Roads' far-site scan and stalled the server for ~105 s. Now the headers are read asynchronously, the chunks to load
 * are held by region tickets, and the stable is placed on a later sweep once every held chunk is in memory. Which
 * chunks are loaded, and the "the gate must be generated" rule, are unchanged; they live here.
 *
 * <p>Chunk keys are packed like {@code ChunkPos.asLong}: x in the low 32 bits, z in the high 32.
 */
public final class StableChunkLoad {

    /** What is known about one chunk of the box. */
    public enum Header {
        /** Already a loaded LevelChunk: no disk read needed. */
        IN_MEMORY,
        /** Saved with status {@code minecraft:full}. */
        FULL,
        /** Not saved, saved below full, or the read failed. */
        NOT_FULL
    }

    private StableChunkLoad() {}

    public static long pack(int x, int z) {
        return (x & 0xFFFFFFFFL) | ((z & 0xFFFFFFFFL) << 32);
    }

    public static int x(long key) {
        return (int) key;
    }

    public static int z(long key) {
        return (int) (key >>> 32);
    }

    /** Every chunk whose blocks lie within {@code r} blocks (square) of block column (bx, bz), x-major. */
    public static long[] box(int bx, int bz, int r) {
        int x0 = (bx - r) >> 4, x1 = (bx + r) >> 4, z0 = (bz - r) >> 4, z1 = (bz + r) >> 4;
        long[] out = new long[(x1 - x0 + 1) * (z1 - z0 + 1)];
        int i = 0;
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) out[i++] = pack(x, z);
        return out;
    }

    /** True for the gate's own chunk and the 8 round it: these must exist before anything is loaded. */
    public static boolean isGateChunk(long key, int bx, int bz) {
        return Math.abs(x(key) - (bx >> 4)) <= 1 && Math.abs(z(key) - (bz >> 4)) <= 1;
    }

    /** A saved chunk's {@code Status} string counts as fully generated. */
    public static boolean isFullStatus(String status) {
        return "minecraft:full".equals(status);
    }

    /**
     * The chunks of {@code box} to hold for the stable: those in memory and those fully generated on disk. Null when a
     * gate chunk is neither (a gate whose chunks are not generated yet, e.g. a PLANNED road, must never make this addon
     * generate terrain), in which case nothing is loaded.
     */
    public static long[] toHold(long[] box, int bx, int bz, LongFunction<Header> header) {
        long[] out = new long[box.length];
        int n = 0;
        for (long c : box) {
            Header h = header.apply(c);
            if (h == Header.IN_MEMORY || h == Header.FULL) out[n++] = c;
            else if (isGateChunk(c, bx, bz)) return null;
        }
        return Arrays.copyOf(out, n);
    }

    /** Every held chunk is in memory, so the stable can be sited exactly as if they had all been loaded at once. */
    public static boolean allLoaded(long[] held, LongPredicate loaded) {
        for (long c : held) if (!loaded.test(c)) return false;
        return true;
    }
}
