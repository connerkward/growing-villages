package io.github.connerkward.growingvillages;

import io.github.connerkward.growingvillages.GrowthModel.Addition;
import io.github.connerkward.growingvillages.GrowthModel.Kind;
import io.github.connerkward.growingvillages.GrowthModel.Rules;
import io.github.connerkward.growingvillages.GrowthModel.State;
import io.github.connerkward.growingvillages.GrowthModel.Step;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ExtrasPlanTest {
    @Test
    void ringCellsLieOnTheCircleWithoutDuplicates() {
        List<int[]> cells = ExtrasPlan.ringCells(100, -50, 30);
        Set<String> seen = new HashSet<>();
        for (int[] c : cells) {
            assertTrue(seen.add(c[0] + "," + c[1]), "duplicate cell");
            assertEquals(30, Math.hypot(c[0] - 100, c[1] + 50), 0.8);
        }
        assertTrue(cells.size() > 2 * Math.PI * 30 * 0.9, "ring is closed: " + cells.size());
    }

    @Test
    void ringHasAGateGapOfAboutThreeCells() {
        double a = ExtrasPlan.gateAngle("town@1,2");
        long inGate = ExtrasPlan.ringCells(0, 0, 30).stream().filter(c -> ExtrasPlan.inGate(c[0], c[1], 0, 0, 30, a)).count();
        assertTrue(inGate >= 3 && inGate <= 9, "gate cells " + inGate);
    }

    @Test
    void gateAngleIsStablePerTownSoRingsLineUp() {
        assertEquals(ExtrasPlan.gateAngle("a@1,2"), ExtrasPlan.gateAngle("a@1,2"));
        assertNotEquals(ExtrasPlan.gateAngle("a@1,2"), ExtrasPlan.gateAngle("b@9,9"));
    }

    @Test
    void radiusFollowsTheFarthestBuildingAndIsClamped() {
        assertEquals(ExtrasPlan.MIN_RADIUS, ExtrasPlan.ringRadius(0, 0, List.of(new int[] {-3, -3, 3, 3}), 6));
        assertEquals(37, ExtrasPlan.ringRadius(0, 0, List.of(new int[] {20, 0, 30, 5}), 6)); // corner (30,5) is 30.4 away: 31 + 6
    }

    @Test
    void radiusIgnoresDistantStructuresAndCaps() {
        assertEquals(ExtrasPlan.MAX_RADIUS, ExtrasPlan.ringRadius(0, 0, List.of(new int[] {28, 28, 38, 38}), 6));
        assertEquals(ExtrasPlan.MIN_RADIUS, ExtrasPlan.ringRadius(0, 0, List.of(new int[] {900, 900, 910, 910}), 6), "another village is not ours");
    }

    @Test
    void wallColumnsOfTheTownsOwnRingsAreNotPlayerBuilds() {
        assertTrue(ExtrasPlan.onRing(30, 0, 0, 0, 30, 0));
        assertTrue(ExtrasPlan.onRing(0, 34, 0, 0, 0, 34));
        assertFalse(ExtrasPlan.onRing(0, 20, 0, 0, 30, 34));
        assertFalse(ExtrasPlan.onRing(30, 0, 0, 0, 0, 0));
    }

    @Test
    void wallsSkipBuildingBoxes() {
        List<int[]> boxes = List.of(new int[] {10, -3, 14, 3});
        assertTrue(ExtrasPlan.insideAny(12, 0, boxes));
        assertFalse(ExtrasPlan.insideAny(15, 0, boxes));
    }

    @Test
    void additionKindsFollowTheIds() {
        assertEquals(Kind.BUILDING, GrowthModel.kindOf("house_camp"));
        assertEquals(Kind.BUILDING, GrowthModel.kindOf("house_camp#3"));
        assertEquals(Kind.FIELD, GrowthModel.kindOf("field_stone"));
        assertEquals(Kind.TOWER, GrowthModel.kindOf("watchtower_wood"));
        assertEquals(Kind.TOWER, GrowthModel.kindOf("tower_stone"));
        assertEquals(Kind.RING, GrowthModel.kindOf("palisade"));
        assertEquals(Kind.RING, GrowthModel.kindOf("gate_stone"));
        assertEquals(Kind.CAMPFIRE, GrowthModel.kindOf("campfire_ring"));
        for (Addition a : GrowthModel.defaultPool()) assertNotNull(GrowthModel.kindOf(a.id()));
    }

    @Test
    void everyPoolAdditionWithoutABedComesWithAHouse() {
        Rules r = Rules.defaults();
        State s = new State();
        s.bonusPoints = 40; // market tier
        List<Addition> pool = GrowthModel.defaultPool();
        for (int i = 0; i < 40; i++) {
            Step st = GrowthModel.nextStep(s, r, 1, pool, true);
            if (st == null) break;
            assertTrue(st.beds() >= 1, st.addition().id() + " built no bed");
        }
        assertTrue(s.built.contains("palisade") && s.built.contains("tower_stone") && s.built.contains("market"));
    }

    @Test
    void networkProximityLinksNearbyTownsAndSizesTheNetwork() {
        // dim 0: A(0,0) B(400,0) C(800,0) are a chain at range 500; D is far away; E is in another dimension
        List<int[]> pts = List.of(new int[] {0, 0, 0}, new int[] {0, 400, 0}, new int[] {0, 800, 0}, new int[] {0, 9000, 0}, new int[] {1, 0, 0});
        int[][] r = Network.proximity(pts, 500);
        assertEquals(1, r[0][0]); assertEquals(2, r[1][0]); assertEquals(1, r[2][0]);
        assertEquals(3, r[0][1]); assertEquals(3, r[2][1]);
        assertEquals(0, r[3][0]); assertEquals(1, r[3][1]);
        assertEquals(0, r[4][0], "other dimension is not a link");
    }

    @Test
    void aLoneTownEarnsNoBackgroundGrowthButAPairDoes() {
        int[][] lone = Network.proximity(List.of(new int[] {0, 0, 0}), 600);
        assertEquals(0, GrowthModel.importance(new GrowthModel.NetworkPosition(lone[0][0], lone[0][1], 0, false, false), 3));
        int[][] pair = Network.proximity(List.of(new int[] {0, 0, 0}, new int[] {0, 300, 0}), 600);
        assertTrue(GrowthModel.importance(new GrowthModel.NetworkPosition(pair[0][0], pair[0][1], 0, false, false), 3) >= 1);
    }

    @Test
    void numbersMatchTheSpecOverDays() {
        // a connected hamlet (importance 1) earns 0.25 points per day: tier 2 (3 points) after 12 days of connection,
        // each delivery is one point at once
        Rules r = Rules.defaults();
        State s = new State();
        GrowthModel.tickConnected(s, r, 12 * GrowthModel.TICKS_PER_DAY, 1.0);
        assertEquals(3.0, s.points(r, 1.0), 1e-9);
        assertEquals(GrowthModel.Tier.PALISADE, s.tier(r, 1.0));
        s.deliveries = 5;
        assertEquals(GrowthModel.Tier.STONE, s.tier(r, 1.0));
    }

    @Test
    void everyGrowthStepAddsItsBedsToTheTownTally() {
        Rules r = Rules.defaults();
        State s = new State();
        s.bonusPoints = 40;
        int expected = 0;
        for (int i = 0; i < 12; i++) {
            Step st = GrowthModel.nextStep(s, r, 1, GrowthModel.defaultPool(), true);
            if (st == null) break;
            expected += st.beds();
        }
        assertEquals(expected, s.beds);
        assertTrue(s.beds >= s.steps, "at least one bed per step");
    }
}
