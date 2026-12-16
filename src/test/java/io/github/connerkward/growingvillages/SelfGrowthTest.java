package io.github.connerkward.growingvillages;

import static org.junit.jupiter.api.Assertions.*;

import io.github.connerkward.growingvillages.GrowthModel.NetworkPosition;
import io.github.connerkward.growingvillages.GrowthModel.Rules;
import io.github.connerkward.growingvillages.GrowthModel.State;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SelfGrowthTest {
    static final Rules R = Rules.defaults(); // 0.5 points per self day, 3 pending, 4 per source per day
    static final long DAY = GrowthModel.TICKS_PER_DAY;

    @Test void aVillageGrowsByItselfWithNoNetwork() {
        State s = new State();
        for (long t = 0; t < 2 * DAY; t += 1200) GrowthModel.tickSelf(s, R, 1200, 0);
        assertEquals(1.0, s.points(R, 0), 1e-6);                       // one point after two days
        assertEquals(1, GrowthModel.backgroundSteps(s, R, 0, GrowthModel.defaultPool(), 5).size());
        assertTrue(s.beds > 0);                                         // every step builds a bed
    }

    @Test void selfGrowthOffAddsNothing() {
        Rules off = R.withSelfGrowth(0, 3, 4);
        State s = new State();
        GrowthModel.tickSelf(s, off, 10 * DAY, 0);
        assertEquals(0, s.points(off, 0), 1e-9);
    }

    @Test void configuredDaysPerStep() {
        Rules r = R.withSelfGrowth(4, 3, 4);
        State s = new State();
        GrowthModel.tickSelf(s, r, 4 * DAY, 0);
        assertEquals(1.0, s.points(r, 0), 1e-6);
    }

    @Test void frozenAndRazedDoNotGrow() {
        State f = new State(); f.frozen = true;
        GrowthModel.tickSelf(f, R, 5 * DAY, 0);
        assertEquals(0, f.selfTicks);
        State z = new State(); z.razed = true;
        GrowthModel.tickSelf(z, R, 5 * DAY, 0);
        assertEquals(0, z.selfTicks);
    }

    @Test void longAbsenceCatchesUpOnlyToTheCap() {
        State s = new State();
        GrowthModel.tickSelf(s, R, 100 * DAY, 0);                      // 50 points of time in one go
        assertEquals(3.0, s.points(R, 0), 1e-3);                        // capped at 3 pending steps
        int taken = GrowthModel.backgroundSteps(s, R, 0, GrowthModel.defaultPool(), 10).size();
        assertEquals(3, taken);
        GrowthModel.tickSelf(s, R, 1200, 0);                            // and it keeps growing at the normal rate afterwards
        assertTrue(s.points(R, 0) > 3.0 && s.points(R, 0) < 3.1);
    }

    @Test void sourceCapPerDay() {
        State s = new State();
        long t0 = 5 * DAY + 100;
        assertEquals(3.0, GrowthModel.credit(s, R, 3, "crates", t0), 1e-9);
        assertEquals(1.0, GrowthModel.credit(s, R, 3, "crates", t0 + 50), 1e-9);   // only 1 of the 4 left
        assertEquals(0.0, GrowthModel.credit(s, R, 1, "crates", t0 + 60), 1e-9);
        assertEquals(2.0, GrowthModel.credit(s, R, 2, "other_mod", t0 + 60), 1e-9); // another source has its own cap
        assertEquals(1.0, GrowthModel.credit(s, R, 1, "crates", 6 * DAY + 1), 1e-9); // next day resets
        assertEquals(7.0, s.bonusPoints, 1e-9);
    }

    @Test void sourceCapZeroMeansNoCapAndBadInputIsRefused() {
        Rules nocap = R.withSelfGrowth(2, 3, 0);
        State s = new State();
        assertEquals(50, GrowthModel.credit(s, nocap, 50, "x", 0), 1e-9);
        assertEquals(0, GrowthModel.credit(s, R, -1, "x", 0), 1e-9);
        assertEquals(0, GrowthModel.credit(s, R, 1, "", 0), 1e-9);
        assertEquals(0, GrowthModel.credit(s, R, 1, null, 0), 1e-9);
        s.frozen = true;
        assertEquals(0, GrowthModel.credit(s, R, 1, "x", 0), 1e-9);
    }

    // ---- graph providers ----

    static final Town A = new Town("a", "overworld", 0, 64, 0, "A", "");
    static final Town B = new Town("b", "overworld", 100, 64, 0, "B", "");
    static final NetworkPosition FALLBACK = new NetworkPosition(1, 2, 0, false, false);

    static java.util.function.Function<Collection<Town>, Map<String, NetworkPosition>> provider(Map<String, NetworkPosition> m) { return ts -> m; }

    @Test void noProviderFallsBackToProximity() {
        Map<String, NetworkPosition> r = Network.resolve(List.of(A, B), List.of(), Map.of("a", FALLBACK, "b", FALLBACK));
        assertEquals(FALLBACK, r.get("a"));
        assertEquals(FALLBACK, r.get("b"));
    }

    @Test void providerWinsForTheTownsItKnowsAndOthersFallThrough() {
        NetworkPosition road = new NetworkPosition(3, 8, 0, true, false);
        Map<String, NetworkPosition> r = Network.resolve(List.of(A, B), List.of(provider(Map.of("a", road))), Map.of("a", FALLBACK, "b", FALLBACK));
        assertEquals(road, r.get("a"));
        assertEquals(FALLBACK, r.get("b"));
    }

    @Test void firstProviderInOrderWins() {
        NetworkPosition p1 = new NetworkPosition(2, 4, 0, false, false), p2 = new NetworkPosition(5, 9, 0, false, false);
        Map<String, NetworkPosition> r = Network.resolve(List.of(A), List.of(provider(Map.of("a", p1)), provider(Map.of("a", p2))), Map.of());
        assertEquals(p1, r.get("a"));
    }

    @Test void aBrokenOrEmptyProviderIsSkipped() {
        Map<String, NetworkPosition> r = Network.resolve(List.of(A), List.of(ts -> { throw new IllegalStateException("boom"); }, ts -> null, provider(Map.of())), Map.of("a", FALLBACK));
        assertEquals(FALLBACK, r.get("a"));
    }
}
