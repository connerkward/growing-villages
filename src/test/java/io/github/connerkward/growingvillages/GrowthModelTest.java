package io.github.connerkward.growingvillages;

import io.github.connerkward.growingvillages.GrowthModel.Addition;
import io.github.connerkward.growingvillages.GrowthModel.NetworkPosition;
import io.github.connerkward.growingvillages.GrowthModel.Rules;
import io.github.connerkward.growingvillages.GrowthModel.State;
import io.github.connerkward.growingvillages.GrowthModel.Step;
import io.github.connerkward.growingvillages.GrowthModel.Tier;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GrowthModelTest {
    static final Rules R = Rules.defaults();
    static final List<Addition> POOL = GrowthModel.defaultPool();
    static final long DAY = GrowthModel.TICKS_PER_DAY;

    @Test
    void tiersAtSpecThresholds() {
        assertEquals(Tier.CAMP, GrowthModel.tierFor(R, 2.99));
        assertEquals(Tier.PALISADE, GrowthModel.tierFor(R, 3));
        assertEquals(Tier.STONE, GrowthModel.tierFor(R, 8));
        assertEquals(Tier.MARKET, GrowthModel.tierFor(R, 20));
    }

    @Test
    void importanceZeroWhenUnconnectedAndRisesWithPosition() {
        assertEquals(0, GrowthModel.importance(new NetworkPosition(0, 10, 0, false, false), 3));
        double hamlet = GrowthModel.importance(new NetworkPosition(1, 2, 0, false, false), 3);
        double hub = GrowthModel.importance(new NetworkPosition(4, 16, 6, true, false), 3);
        double mine = GrowthModel.importance(new NetworkPosition(1, 2, 0, false, true), 3);
        assertTrue(hamlet >= 1 && hamlet < hub, hamlet + " " + hub);
        assertTrue(mine > hamlet);
        assertEquals(3, GrowthModel.importance(new NetworkPosition(40, 4096, 100, true, true), 3));
    }

    @Test
    void deliveryLaysSiteThatFinishesAfterOneDay() {
        State s = new State();
        Step st = GrowthModel.deliver(s, R, 1, POOL, 100);
        assertNotNull(st);
        assertTrue(st.viaDelivery());
        assertEquals("house_camp", st.addition().id());
        assertEquals(1, s.sites.size());
        assertFalse(s.sites.get(0).laid, "a delivery plans a site; the glue lays it");
        assertTrue(GrowthModel.finishSites(s, R, 100 + DAY * 5).isEmpty(), "a planned site never finishes");
        s.sites.get(0).lay(100);
        assertTrue(GrowthModel.finishSites(s, R, 100 + DAY - 1).isEmpty());
        assertEquals(1, GrowthModel.finishSites(s, R, 100 + DAY).size());
        assertTrue(s.sites.isEmpty());
    }

    @Test
    void siteFinishesEarlyWhenPlayersLeaveAndReturn() {
        State s = new State();
        GrowthModel.deliver(s, R, 1, POOL, 0);
        GrowthModel.Site site = s.sites.get(0);
        site.lay(0);
        site.observe(true, 10, R);
        site.observe(false, 20, R);
        site.observe(true, 20 + R.siteAwayTicks() - 1, R); // back too soon
        assertFalse(site.finished(2000, R));
        site.observe(false, 3000, R);
        site.observe(true, 3000 + R.siteAwayTicks(), R);
        assertTrue(site.finished(3000 + R.siteAwayTicks(), R));
    }

    @Test
    void everyStepHasABed() {
        State s = new State();
        for (int i = 0; i < 40; i++) {
            Step st = GrowthModel.deliver(s, R, 1, POOL, i);
            if (st == null) break;
            assertTrue(st.beds() >= 1, st.addition().id() + " has no bed and no house");
        }
    }

    @Test
    void fillsOutTierBeforeJumpingAndTiersAccumulate() {
        State s = new State();
        Tier last = Tier.CAMP;
        for (int i = 0; i < 20; i++) {
            Step st = GrowthModel.deliver(s, R, 1, POOL, i);
            assertNotNull(st, "delivery " + i + " got no visible response");
            assertTrue(st.addition().tier().ordinal() >= last.ordinal(), "went back a tier at " + st.addition().id());
            last = st.addition().tier();
        }
        // additive: every earlier tier's additions are still in the built list (wood watchtower kept beside the stone tower)
        assertTrue(s.built.containsAll(List.of("palisade", "watchtower_wood", "wall_stone", "tower_stone", "market")));
        assertEquals(Tier.MARKET, s.peak);
        // stone filled out at 13 points, 7 short of market: extra stone houses fill the gap, capped per tier
        assertTrue(s.built.contains("house_stone#1"), s.built.toString());
        long extraStone = s.built.stream().filter(id -> id.startsWith("house_stone#")).count();
        assertTrue(extraStone <= R.extraHousesPerTier());
        for (int i = 0; i < 40; i++) GrowthModel.deliver(s, R, 1, POOL, i);
        assertEquals(POOL.size() + extraStone + R.extraHousesPerTier(), s.built.size()); // + market's extra houses
        assertNull(GrowthModel.deliver(s, R, 1, POOL, 99), "nothing left to build");
    }

    @Test
    void campCannotBuildStoneBeforeThreshold() {
        State s = new State();
        GrowthModel.deliver(s, R, 1, POOL, 0);
        GrowthModel.deliver(s, R, 1, POOL, 0);
        assertFalse(s.built.stream().anyMatch(id -> id.contains("stone") || id.equals("palisade")), s.built.toString());
    }

    @Test
    void backgroundGrowthFollowsConnectionAndImportance() {
        State a = new State(), b = new State();
        for (int d = 0; d < 20; d++) {
            GrowthModel.tickConnected(a, R, DAY, 1.0);
            GrowthModel.tickConnected(b, R, DAY, 2.0);
        }
        int sa = GrowthModel.backgroundSteps(a, R, 1.0, POOL, 100).size();
        int sb = GrowthModel.backgroundSteps(b, R, 2.0, POOL, 100).size();
        assertEquals(5, sa); // 20 days x 0.25
        assertEquals(10, sb);
        assertTrue(GrowthModel.backgroundSteps(a, R, 1.0, POOL, 100).isEmpty(), "no double spend");
        State off = new State();
        GrowthModel.tickConnected(off, R, 100 * DAY, 0);
        assertTrue(GrowthModel.backgroundSteps(off, R, 0, POOL, 100).isEmpty(), "unconnected town does not grow");
    }

    @Test
    void rebuildIsFasterAndRazedDoesNotGrow() {
        State s = new State();
        s.peak = Tier.STONE; // remembered from before a raid
        GrowthModel.raided(s, 4, false);
        GrowthModel.tickConnected(s, R, DAY, 1.0);
        assertEquals((long) (DAY * R.rebuildMultiplier()), s.connectedTicks);
        assertEquals(4, s.survivors);

        State z = new State();
        GrowthModel.deliver(z, R, 1, POOL, 0);
        GrowthModel.raided(z, 0, true);
        assertTrue(z.razed);
        assertTrue(z.sites.isEmpty());
        assertNull(GrowthModel.deliver(z, R, 1, POOL, 1));
        GrowthModel.tickConnected(z, R, 50 * DAY, 3);
        assertTrue(GrowthModel.backgroundSteps(z, R, 3, POOL, 10).isEmpty());
    }

    @Test
    void playerBlocksProtectThreeBlocksDirtDoesNot() {
        List<int[]> player = List.of(new int[] {0, 64, 0});
        assertFalse(GrowthModel.placeable(3, 64, -3, player, 3));
        assertTrue(GrowthModel.placeable(4, 64, 0, player, 3));
        assertTrue(GrowthModel.placeable(0, 68, 0, player, 3));
        assertFalse(GrowthModel.countsAsPlayerBuilt("minecraft:dirt"));
        assertFalse(GrowthModel.countsAsPlayerBuilt("minecraft:grass_block"));
        assertTrue(GrowthModel.countsAsPlayerBuilt("minecraft:oak_planks"));
    }

    @Test
    void fieldsGoOutsideTheWalls() {
        assertTrue(POOL.stream().filter(a -> a.id().startsWith("field")).allMatch(Addition::fieldOutside));
        assertTrue(POOL.stream().filter(a -> !a.id().startsWith("field")).noneMatch(Addition::fieldOutside));
    }

    @Test
    void frozenTownGainsNothing() {
        State s = new State();
        s.frozen = true;
        GrowthModel.tickConnected(s, R, DAY * 10, 1.0);
        assertEquals(0, s.connectedTicks);
        assertNull(GrowthModel.deliver(s, R, 1.0, POOL, 0));
        assertEquals(0, s.deliveries);
        assertTrue(s.sites.isEmpty());
        s.bonusPoints = 5;
        assertTrue(GrowthModel.backgroundSteps(s, R, 1.0, POOL, 5).isEmpty());
        assertEquals(0, s.steps);
        s.frozen = false;
        assertNotNull(GrowthModel.deliver(s, R, 1.0, POOL, 0));
    }
}
