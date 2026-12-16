package io.github.connerkward.growingvillages;

import io.github.connerkward.growingvillages.GrowthModel.NetworkPosition;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.fml.ModList;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The "network size / importance" factor, an optional bonus on top of self growth. Standalone it is the towns' own
 * proximity: two towns within {@link GrowthConfig#LINK_RANGE} blocks are linked. Mods register a {@link TradeGraphProvider}
 * for their own graph; Caravan Roads' road graph is one (read by reflection, so there is no compile or load dependency).
 */
final class Network {
    private Network() {}

    static boolean caravanRoads() { return ModList.get().isLoaded("tradewind_caravan_roads"); }

    /** Pure: links and component sizes for towns given as {dimIndex, x, z} points. Returns {links, size} per index. */
    static int[][] proximity(List<int[]> pts, long range) {
        int n = pts.size();
        int[][] out = new int[n][2];
        int[] comp = new int[n];
        for (int i = 0; i < n; i++) comp[i] = -1;
        long r2 = range * range;
        for (int i = 0; i < n; i++) for (int j = 0; j < n; j++) {
            if (i == j || pts.get(i)[0] != pts.get(j)[0]) continue;
            long dx = pts.get(i)[1] - pts.get(j)[1], dz = pts.get(i)[2] - pts.get(j)[2];
            if (dx * dx + dz * dz <= r2) out[i][0]++;
        }
        int c = 0;
        for (int i = 0; i < n; i++) {
            if (comp[i] >= 0) continue;
            ArrayDeque<Integer> q = new ArrayDeque<>();
            List<Integer> members = new java.util.ArrayList<>();
            q.add(i); comp[i] = c;
            while (!q.isEmpty()) {
                int a = q.poll(); members.add(a);
                for (int j = 0; j < n; j++) {
                    if (comp[j] >= 0 || pts.get(a)[0] != pts.get(j)[0]) continue;
                    long dx = pts.get(a)[1] - pts.get(j)[1], dz = pts.get(a)[2] - pts.get(j)[2];
                    if (dx * dx + dz * dz <= r2) { comp[j] = c; q.add(j); }
                }
            }
            for (int m : members) out[m][1] = members.size();
            c++;
        }
        return out;
    }

    // ---- providers ----

    private static final List<TradeGraphProvider> PROVIDERS = new java.util.concurrent.CopyOnWriteArrayList<>();

    static void register(TradeGraphProvider p) {
        PROVIDERS.removeIf(x -> x.id().equals(p.id()));
        PROVIDERS.add(p);
    }

    static List<TradeGraphProvider> providers() {
        List<TradeGraphProvider> l = new java.util.ArrayList<>(PROVIDERS);
        l.sort((x, y) -> Integer.compare(y.priority(), x.priority())); // stable: ties keep registration order
        return l;
    }

    /** Built-in provider: Caravan Roads' road graph, read by reflection. */
    static final TradeGraphProvider CARAVAN_ROADS = new TradeGraphProvider() {
        public String id() { return "caravan_roads"; }
        public Map<String, NetworkPosition> positions(MinecraftServer server, Collection<Town> towns) {
            Map<String, NetworkPosition> out = new HashMap<>();
            try {
                for (Town t : towns) { NetworkPosition p = viaCaravanRoads(server, t); if (p != null) out.put(t.id(), p); }
            } catch (ReflectiveOperationException | RuntimeException e) {
                GrowingVillages.LOG.warn("Caravan Roads graph not readable ({}); using the next graph", e.toString());
                out.clear();
            }
            return out;
        }
    };

    /** Where a failing provider is reported (the mod logger once the mod is up; silent in unit tests). */
    static java.util.function.Consumer<String> onProviderError = m -> {};

    static void registerBuiltIns() {
        onProviderError = GrowingVillages.LOG::warn;
        if (caravanRoads()) register(CARAVAN_ROADS);
    }

    /**
     * Pure: every town's position. Providers are asked in order; a town takes the first position a provider gives it.
     * A provider that throws is skipped. Towns nobody knows get {@code fallback} (the proximity graph).
     */
    static Map<String, NetworkPosition> resolve(Collection<Town> towns, List<java.util.function.Function<Collection<Town>, Map<String, NetworkPosition>>> providers,
                                                Map<String, NetworkPosition> fallback) {
        Map<String, NetworkPosition> out = new HashMap<>();
        for (var p : providers) {
            try {
                Map<String, NetworkPosition> m = p.apply(towns);
                if (m != null) for (Map.Entry<String, NetworkPosition> e : m.entrySet()) if (e.getValue() != null) out.putIfAbsent(e.getKey(), e.getValue());
            } catch (RuntimeException e) {
                onProviderError.accept("trade graph provider failed: " + e);
            }
        }
        for (Town t : towns) if (!out.containsKey(t.id()) && fallback.get(t.id()) != null) out.put(t.id(), fallback.get(t.id()));
        return out;
    }

    /** The built-in graph: towns within the link range of each other. */
    static Map<String, NetworkPosition> proximityPositions(Collection<Town> towns) {
        Map<String, NetworkPosition> out = new HashMap<>();
        List<Town> list = List.copyOf(towns);
        Map<String, Integer> dims = new HashMap<>();
        List<int[]> pts = new java.util.ArrayList<>();
        for (Town t : list) pts.add(new int[] {dims.computeIfAbsent(t.dim(), k -> dims.size()), t.x(), t.z()});
        int[][] r = proximity(pts, GrowthConfig.SPEC.isLoaded() ? GrowthConfig.LINK_RANGE.get() : 600);
        for (int i = 0; i < list.size(); i++) out.put(list.get(i).id(), new NetworkPosition(r[i][0], r[i][1], 0, false, false));
        return out;
    }

    /** Network position of every town, by id. */
    static Map<String, NetworkPosition> positions(MinecraftServer server, Collection<Town> towns) {
        List<java.util.function.Function<Collection<Town>, Map<String, NetworkPosition>>> asks = new java.util.ArrayList<>();
        for (TradeGraphProvider p : providers()) asks.add(ts -> p.positions(server, ts));
        return resolve(towns, asks, proximityPositions(towns));
    }

    // ---- Caravan Roads, by reflection ----

    private static Object graph(ServerLevel level) throws ReflectiveOperationException {
        Class<?> core = Class.forName("dev.connerward.caravanroads.api.CaravanCore");
        return core.getMethod("graph", ServerLevel.class).invoke(null, level);
    }

    private static NetworkPosition viaCaravanRoads(MinecraftServer server, Town t) throws ReflectiveOperationException {
        ServerLevel level = GrowthBuilder.level(server, t.dim());
        if (level == null) return null;
        Object g = graph(level);
        if (g == null) return null;
        Class<?> view = Class.forName("dev.connerward.caravanroads.api.RoadGraphView");
        Method nearest = view.getMethod("nearest", BlockPos.class, double.class);
        Optional<?> node = (Optional<?>) nearest.invoke(g, new BlockPos(t.x(), t.y(), t.z()), 96.0);
        if (node.isEmpty()) return null;
        Method idOf = Class.forName("dev.connerward.caravanroads.api.GraphNode").getMethod("id");
        String id = (String) idOf.invoke(node.get());
        int links = (Integer) view.getMethod("linkCount", String.class).invoke(g, id);
        String comp = (String) view.getMethod("componentOf", String.class).invoke(g, id);
        boolean water = (Boolean) view.getMethod("hasWaterLink", String.class).invoke(g, id);
        int size = 0;
        Method componentOf = view.getMethod("componentOf", String.class);
        for (Object n : (Collection<?>) view.getMethod("nodes").invoke(g)) {
            String nid = (String) idOf.invoke(n);
            if (comp != null && comp.equals(componentOf.invoke(g, nid))) size++;
        }
        return new NetworkPosition(links + (water ? 1 : 0), Math.max(size, 1), 0, water, false);
    }
}
