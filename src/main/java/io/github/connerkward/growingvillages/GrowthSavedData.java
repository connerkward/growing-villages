package io.github.connerkward.growingvillages;

import io.github.connerkward.growingvillages.GrowthModel.Part;
import io.github.connerkward.growingvillages.GrowthModel.Site;
import io.github.connerkward.growingvillages.GrowthModel.State;
import io.github.connerkward.growingvillages.GrowthModel.Tier;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.Map;
import java.util.LinkedHashMap;

/**
 * {@code growingvillages_growth} (overworld): the known {@link Town}s and one {@link GrowthModel.State} per town id.
 * Fields map one to one to NBT.
 */
public final class GrowthSavedData extends SavedData {
    public static final String NAME = "growingvillages_growth";
    public static final SavedData.Factory<GrowthSavedData> FACTORY = new SavedData.Factory<>(GrowthSavedData::new, GrowthSavedData::load, null);

    public final Map<String, State> states = new LinkedHashMap<>();
    public final Map<String, Town> towns = new LinkedHashMap<>();

    public static GrowthSavedData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, NAME);
    }

    /** The state of node {@code id}, created on first use. */
    public State state(String id) {
        return states.computeIfAbsent(id, k -> new State());
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag nodes = new ListTag();
        for (Map.Entry<String, State> e : states.entrySet()) {
            State s = e.getValue();
            CompoundTag c = new CompoundTag();
            c.putString("id", e.getKey());
            c.putLong("connectedTicks", s.connectedTicks);
            c.putInt("deliveries", s.deliveries);
            c.putDouble("bonusPoints", s.bonusPoints);
            c.putInt("steps", s.steps);
            ListTag built = new ListTag();
            for (String id : s.built) {
                CompoundTag b = new CompoundTag();
                b.putString("id", id);
                built.add(b);
            }
            c.put("built", built);
            ListTag sites = new ListTag();
            for (Site site : s.sites) {
                CompoundTag st = new CompoundTag();
                st.putString("addition", site.addition);
                st.putLong("laidAt", site.laidAt);
                st.putLong("unwatchedSince", site.unwatchedSince);
                st.putBoolean("awayAndBack", site.awayAndBack);
                st.putBoolean("laid", site.laid);
                st.putInt("tier", site.tier);
                st.putInt("attempts", site.attempts);
                st.putLong("retryAt", site.retryAt);
                st.putLongArray("props", site.props);
                ListTag parts = new ListTag();
                for (Part p : site.parts) {
                    CompoundTag pt = new CompoundTag();
                    pt.putString("template", p.template);
                    pt.putIntArray("v", new int[] {p.x, p.y, p.z, p.sx, p.sy, p.sz, p.rot, p.floorY});
                    parts.add(pt);
                }
                st.put("parts", parts);
                sites.add(st);
            }
            c.put("sites", sites);
            c.putString("peak", s.peak.name());
            c.putInt("survivors", s.survivors);
            c.putBoolean("razed", s.razed);
            c.putBoolean("frozen", s.frozen);
            c.putInt("palisadeR", s.palisadeR);
            c.putInt("beds", s.beds); c.putInt("residents", s.residents); c.putInt("guards", s.guards);
            c.putInt("tradeProgress", s.tradeProgress);
            c.putLong("selfTicks", s.selfTicks);
            c.putLong("sourceDay", s.sourceDay);
            ListTag su = new ListTag();
            for (Map.Entry<String, Double> x : s.sourceUsed.entrySet()) { CompoundTag q = new CompoundTag(); q.putString("id", x.getKey()); q.putDouble("v", x.getValue()); su.add(q); }
            c.put("sourceUsed", su);
            c.putInt("stoneR", s.stoneR);
            ListTag plots = new ListTag();
            for (int[] b : s.plots) { CompoundTag pt = new CompoundTag(); pt.putIntArray("v", b); plots.add(pt); }
            c.put("plots", plots);
            ListTag tpl = new ListTag();
            for (String t : s.templates) { CompoundTag tt = new CompoundTag(); tt.putString("id", t); tpl.add(tt); }
            c.put("templates", tpl);
            nodes.add(c);
        }
        tag.put("nodes", nodes);
        ListTag tl = new ListTag();
        for (Town t : towns.values()) {
            CompoundTag c = new CompoundTag();
            c.putString("id", t.id()); c.putString("dim", t.dim()); c.putIntArray("pos", new int[] {t.x(), t.y(), t.z()});
            c.putString("name", t.name()); c.putString("style", t.style() == null ? "" : t.style()); c.putString("founder", t.founder() == null ? "" : t.founder());
            tl.add(c);
        }
        tag.put("towns", tl);
        return tag;
    }

    public static GrowthSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
        GrowthSavedData d = new GrowthSavedData();
        for (Tag raw : tag.getList("nodes", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) raw;
            State s = d.state(c.getString("id"));
            s.connectedTicks = c.getLong("connectedTicks");
            s.deliveries = c.getInt("deliveries");
            s.bonusPoints = c.getDouble("bonusPoints");
            s.steps = c.getInt("steps");
            for (Tag b : c.getList("built", Tag.TAG_COMPOUND)) {
                String id = ((CompoundTag) b).getString("id");
                if (!id.isEmpty()) s.built.add(id);
            }
            for (Tag st : c.getList("sites", Tag.TAG_COMPOUND)) {
                CompoundTag t = (CompoundTag) st;
                Site site = new Site(t.getString("addition"), t.getLong("laidAt"));
                site.unwatchedSince = t.getLong("unwatchedSince");
                site.awayAndBack = t.getBoolean("awayAndBack");
                site.laid = !t.contains("laid") || t.getBoolean("laid"); // absent in the state-only saves = laid, no parts
                site.tier = t.getInt("tier");
                site.attempts = t.getInt("attempts");
                site.retryAt = t.getLong("retryAt");
                site.props = t.getLongArray("props");
                for (Tag pr : t.getList("parts", Tag.TAG_COMPOUND)) {
                    CompoundTag pt = (CompoundTag) pr;
                    int[] v = pt.getIntArray("v");
                    if (v.length < 8) continue;
                    site.parts.add(new Part(pt.getString("template"), v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7]));
                    site.parts.get(site.parts.size() - 1).floorY = v[7];
                }
                s.sites.add(site);
            }
            try {
                s.peak = Tier.valueOf(c.getString("peak"));
            } catch (IllegalArgumentException unknown) {
                s.peak = Tier.CAMP;
            }
            s.survivors = c.contains("survivors") ? c.getInt("survivors") : -1;
            s.razed = c.getBoolean("razed");
            s.frozen = c.getBoolean("frozen");
            s.palisadeR = c.getInt("palisadeR");
            s.beds = c.getInt("beds"); s.residents = c.getInt("residents"); s.guards = c.getInt("guards");
            s.tradeProgress = c.getInt("tradeProgress");
            s.selfTicks = c.getLong("selfTicks");
            s.sourceDay = c.contains("sourceDay") ? c.getLong("sourceDay") : -1;
            for (Tag q : c.getList("sourceUsed", Tag.TAG_COMPOUND)) s.sourceUsed.put(((CompoundTag) q).getString("id"), ((CompoundTag) q).getDouble("v"));
            s.stoneR = c.getInt("stoneR");
            for (Tag pr : c.getList("plots", Tag.TAG_COMPOUND)) { int[] v = ((CompoundTag) pr).getIntArray("v"); if (v.length == 4) s.plots.add(v); }
            for (Tag tt : c.getList("templates", Tag.TAG_COMPOUND)) { String id = ((CompoundTag) tt).getString("id"); if (!id.isEmpty()) s.templates.add(id); }
        }
        for (Tag raw : tag.getList("towns", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) raw;
            int[] p = c.getIntArray("pos");
            if (p.length < 3) continue;
            d.towns.put(c.getString("id"), new Town(c.getString("id"), c.getString("dim"), p[0], p[1], p[2], c.getString("name"), c.getString("style"), c.getString("founder")));
        }
        return d;
    }
}
