package io.github.connerkward.growingvillages;

import io.github.connerkward.growingvillages.GrowthModel.NetworkPosition;
import net.minecraft.server.MinecraftServer;

import java.util.Collection;
import java.util.Map;

/**
 * A mod's trade or road graph, offered to Growing Villages through {@link GrowingVillagesApi#registerGraphProvider}.
 * For each village it knows, it says how connected the village is; a better connected village earns a bigger network
 * bonus ({@link GrowthModel#importance}). Villages the provider leaves out fall through to the next provider, and finally
 * to the built-in proximity graph (towns within the configured link range). Called on the server thread about once a minute.
 */
public interface TradeGraphProvider {
    /** A short stable id, for logs ("caravan_roads"). */
    String id();

    /** Higher is asked first. Default 0. */
    default int priority() { return 0; }

    /**
     * The position in the graph of each town this provider knows, keyed by {@link Town#id()}. Leave out the towns it does
     * not know. {@code links} = direct edges, {@code networkSize} = towns/nodes in the connected network, {@code through}
     * = routes passing through, {@code port}/{@code special} = a harbour or a landmark such as a mine.
     */
    Map<String, NetworkPosition> positions(MinecraftServer server, Collection<Town> towns);
}
