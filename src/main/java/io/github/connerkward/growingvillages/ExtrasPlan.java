package io.github.connerkward.growingvillages;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Pure geometry of the procedural additions (ring walls, gates, radius). No Minecraft types; see {@code ExtrasPlanTest}. */
public final class ExtrasPlan {
    private ExtrasPlan() {}

    public static final int MIN_RADIUS = 24, MAX_RADIUS = 56, GATE_WIDTH = 3;

    /** Wall radius: the farthest building corner from the centre plus a margin, clamped. */
    public static int ringRadius(int cx, int cz, Iterable<int[]> boxes, int margin) {
        double far = 0;
        for (int[] b : boxes) {
            double mx = (b[0] + b[2]) / 2.0 - cx, mz = (b[1] + b[3]) / 2.0 - cz;
            if (Math.hypot(mx, mz) > 48) continue; // another village or a distant structure
            for (int x : new int[] {b[0], b[2]}) for (int z : new int[] {b[1], b[3]}) far = Math.max(far, Math.hypot(x - cx, z - cz));
        }
        return Math.max(MIN_RADIUS, Math.min(MAX_RADIUS, (int) Math.ceil(far) + margin));
    }

    /** Distinct block columns of the circle of radius r round (cx, cz), in angle order. */
    public static List<int[]> ringCells(int cx, int cz, int r) {
        List<int[]> out = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        int steps = (int) Math.ceil(2 * Math.PI * r * 2);
        for (int i = 0; i < steps; i++) {
            double a = i * 2 * Math.PI / steps;
            int x = cx + (int) Math.round(Math.cos(a) * r), z = cz + (int) Math.round(Math.sin(a) * r);
            if (seen.add(((long) x << 32) ^ (z & 0xFFFFFFFFL))) out.add(new int[] {x, z});
        }
        return out;
    }

    /** Gate angle in radians for a town id: the same for every ring of the town, so gates line up. */
    public static double gateAngle(String townId) {
        return Math.floorMod(townId.hashCode(), 360) * Math.PI / 180.0;
    }

    /** Is the cell inside the gate gap (within {@link #GATE_WIDTH}/2 + 0.5 blocks of the gate direction at radius r)? */
    public static boolean inGate(int x, int z, int cx, int cz, int r, double gateAngle) {
        int gx = cx + (int) Math.round(Math.cos(gateAngle) * r), gz = cz + (int) Math.round(Math.sin(gateAngle) * r);
        return Math.hypot(x - gx, z - gz) <= GATE_WIDTH / 2.0 + 0.5;
    }

    /** The gate's middle cell at radius r. */
    public static int[] gateCell(int cx, int cz, int r, double gateAngle) {
        return new int[] {cx + (int) Math.round(Math.cos(gateAngle) * r), cz + (int) Math.round(Math.sin(gateAngle) * r)};
    }

    /** Is the column on one of the town's own wall rings (within one block of a ring radius, 0 = no ring)? */
    public static boolean onRing(int x, int z, int cx, int cz, int... radii) {
        double d = Math.hypot(x - cx, z - cz);
        for (int r : radii) if (r > 0 && Math.abs(d - r) <= 1.5) return true;
        return false;
    }

    /** Is the column inside any box (a building the wall must not run through)? */
    public static boolean insideAny(int x, int z, Iterable<int[]> boxes) {
        for (int[] b : boxes) if (x >= b[0] && x <= b[2] && z >= b[1] && z <= b[3]) return true;
        return false;
    }
}
