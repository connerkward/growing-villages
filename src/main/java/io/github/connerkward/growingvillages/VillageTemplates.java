package io.github.connerkward.growingvillages;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.JsonOps;
import io.github.connerkward.growingvillages.GrowthPlan.TemplateInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The building pool of a town's OWN village style: the template pools next to the village structure's start
 * pool ({@code somemod:village/plains/town_centers} gives {@code somemod:village/plains/*}; vanilla and village mods
 * built on jigsaw pools all work the same way), minus streets, decor, terminators, trees and zombie
 * variants. Each single-template element is classified from its NBT (a bed block, a villager job block, its street
 * jigsaw side). Placement later goes through {@link StructurePoolElement#place}, so the element's own processors and
 * jigsaw replacement apply and no hand-written palette is needed.
 */
public final class VillageTemplates {
    private static final Logger LOG = LogUtils.getLogger();

    private static final Set<String> JOB_BLOCKS = Set.of("minecraft:composter", "minecraft:smoker", "minecraft:barrel", "minecraft:blast_furnace",
            "minecraft:brewing_stand", "minecraft:cartography_table", "minecraft:cauldron", "minecraft:fletching_table", "minecraft:grindstone",
            "minecraft:lectern", "minecraft:loom", "minecraft:smithing_table", "minecraft:stonecutter");
    private static final String[] SKIP = {"street", "road", "terminator", "deco", "tree", "villager", "zombie", "animal", "center", "centre", "path", "bridge", "plate"};

    /** The pool of one style: classified templates and the live elements they came from. */
    public static final class Style {
        public final String prefix;
        public final List<TemplateInfo> infos = new ArrayList<>();
        final Map<String, StructurePoolElement> elements = new LinkedHashMap<>();
        Style(String prefix) { this.prefix = prefix; }
        public StructurePoolElement element(String id) { return elements.get(id); }
    }

    private static final Map<String, Style> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, TemplateInfo> CLASSIFIED = new HashMap<>();

    private VillageTemplates() {}

    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();

    private static void logOnce(String key, String msg, Object... args) {
        if (LOGGED.add(key)) LOG.info(msg, args);
    }

    /**
     * Style of the town at pos: only the set of the village structure the town was generated from . Null when
     * that structure cannot be determined or has no usable template: the town does not grow, there is no fallback to
     * another style, biome or vanilla plains.
     */
    public static Style styleAt(ServerLevel level, BlockPos pos, String forced) {
        String prefix = forced != null && !forced.isEmpty() ? forced : prefixFromStructure(level, pos);
        if (prefix == null) {
            logOnce("nostruct|" + level.dimension().location() + "|" + (pos.getX() >> 6) + "," + (pos.getZ() >> 6),
                    "[growingvillages] town near {}: its village structure/style is unknown; the town does not grow", pos.toShortString());
            return null;
        }
        String key = level.dimension().location() + "|" + prefix;
        Style cached = CACHE.get(key);
        if (cached == null) {
            cached = build(level, prefix);
            CACHE.put(key, cached);
        }
        if (cached.infos.isEmpty()) {
            logOnce("empty|" + key, "[growingvillages] no usable templates in the set {}; towns of this style do not grow", prefix);
            return null;
        }
        return cached;
    }

    /** Forget cached styles (data reload). */
    public static void clear() { CACHE.clear(); CLASSIFIED.clear(); }

    /** "ns:village/plains/" from the start pool of the village structure with a piece within ~48 blocks, or null. */
    static String prefixFromStructure(ServerLevel level, BlockPos pos) {
        try {
            var reg = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
            TagKey<Structure> tag = TagKey.create(Registries.STRUCTURE, ResourceLocation.withDefaultNamespace("village"));
            int[][] ring = {{0, 0}, {24, 0}, {-24, 0}, {0, 24}, {0, -24}, {48, 0}, {-48, 0}, {0, 48}, {0, -48}, {24, 24}, {-24, -24}, {24, -24}, {-24, 24}};
            RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, level.registryAccess());
            for (int[] o : ring) {
                BlockPos at = pos.offset(o[0], 0, o[1]);
                for (var holder : reg.getTagOrEmpty(tag)) {
                    if (!level.structureManager().getStructureWithPieceAt(at, holder.value()).isValid()) continue;
                    JsonElement j = Structure.DIRECT_CODEC.encodeStart(ops, holder.value()).result().orElse(null);
                    if (j == null || !j.isJsonObject()) continue;
                    JsonObject jo = j.getAsJsonObject();
                    if (!jo.has("start_pool")) continue;
                    String prefix = GrowthPlan.setPrefix(jo.get("start_pool").getAsString());
                    if (prefix != null) return prefix;
                }
            }
        } catch (RuntimeException e) {
            LOG.debug("[growingvillages] village pool lookup failed: {}", e.toString());
        }
        return null;
    }

    private static Style build(ServerLevel level, String prefix) {
        Style style = new Style(prefix);
        var pools = level.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL);
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, level.registryAccess());
        var manager = level.getServer().getStructureManager();
        for (ResourceLocation poolId : pools.keySet()) {
            String full = poolId.toString();
            if (!full.startsWith(prefix)) continue;
            String rest = full.substring(prefix.length());
            boolean skip = false;
            for (String s : SKIP) if (rest.contains(s)) { skip = true; break; }
            if (skip) continue;
            StructureTemplatePool pool = pools.get(poolId);
            if (pool == null) continue;
            for (StructurePoolElement el : pool.getShuffledTemplates(RandomSource.create(1L))) {
                if (!(el instanceof SinglePoolElement)) continue;
                JsonElement j = StructurePoolElement.CODEC.encodeStart(ops, el).result().orElse(null);
                if (j == null || !j.isJsonObject() || !j.getAsJsonObject().has("location")) continue;
                String loc = j.getAsJsonObject().get("location").getAsString();
                if (!GrowthPlan.inSet(prefix, loc)) {
                    logOnce("leak|" + prefix + "|" + loc, "[growingvillages] template {} of pool {} is outside the set {}; ignored", loc, full, prefix);
                    continue;
                }
                if (style.elements.containsKey(loc)) continue;
                ResourceLocation tid = ResourceLocation.parse(loc);
                var tpl = manager.get(tid);
                if (tpl.isEmpty()) continue;
                TemplateInfo info;
                synchronized (CLASSIFIED) { info = CLASSIFIED.computeIfAbsent(loc, k -> classify(k, tpl.get())); }
                style.elements.put(loc, el);
                style.infos.add(info);
            }
        }
        LOG.info("[growingvillages] style {}: {} templates ({} with a bed, {} with a job block)", prefix, style.infos.size(),
                style.infos.stream().filter(TemplateInfo::bed).count(), style.infos.stream().filter(TemplateInfo::job).count());
        return style;
    }

    /** Bed / job block / street side of a template, read from its saved NBT form. */
    static TemplateInfo classify(String id, StructureTemplate tpl) {
        CompoundTag tag = tpl.save(new CompoundTag());
        ListTag palette = tag.contains("palette") ? tag.getList("palette", Tag.TAG_COMPOUND)
                : tag.getList("palettes", Tag.TAG_LIST).isEmpty() ? new ListTag() : tag.getList("palettes", Tag.TAG_LIST).getList(0);
        Set<Integer> beds = new java.util.HashSet<>(), jobs = new java.util.HashSet<>(), jigsaws = new java.util.HashSet<>();
        Map<Integer, Integer> jigFront = new HashMap<>();
        for (int i = 0; i < palette.size(); i++) {
            CompoundTag e = palette.getCompound(i);
            String name = e.getString("Name");
            if (name.endsWith("_bed")) beds.add(i);
            if (JOB_BLOCKS.contains(name)) jobs.add(i);
            if (name.equals("minecraft:jigsaw")) {
                jigsaws.add(i);
                String o = e.getCompound("Properties").getString("orientation");
                int us = o.indexOf('_');
                int f = switch (us < 0 ? o : o.substring(0, us)) { case "north" -> 0; case "east" -> 1; case "south" -> 2; case "west" -> 3; default -> -1; };
                jigFront.put(i, f);
            }
        }
        boolean bed = false, job = false;
        int front = -1;
        for (Tag b : tag.getList("blocks", Tag.TAG_COMPOUND)) {
            int st = ((CompoundTag) b).getInt("state");
            if (beds.contains(st)) bed = true;
            if (jobs.contains(st)) job = true;
            if (front < 0 && jigsaws.contains(st)) front = jigFront.getOrDefault(st, -1);
        }
        var size = tpl.getSize();
        return new TemplateInfo(id, size.getX(), size.getY(), size.getZ(), bed, job, front);
    }
}
