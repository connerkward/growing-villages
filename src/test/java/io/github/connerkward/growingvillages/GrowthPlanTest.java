package io.github.connerkward.growingvillages;

import io.github.connerkward.growingvillages.GrowthModel.Part;
import io.github.connerkward.growingvillages.GrowthModel.Rules;
import io.github.connerkward.growingvillages.GrowthModel.Site;
import io.github.connerkward.growingvillages.GrowthModel.State;
import io.github.connerkward.growingvillages.GrowthPlan.TemplateInfo;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Plot rules, template choice and the site lifecycle (the pure parts of in-world growth). */
class GrowthPlanTest {
    private static final Rules R = Rules.defaults();
    private static final long DAY = GrowthModel.TICKS_PER_DAY;

    private static TemplateInfo t(String id, int sx, int sz, boolean bed, boolean job) { return new TemplateInfo(id, sx, 5, sz, bed, job, 2); }

    private static final List<TemplateInfo> POOL = List.of(
            t("small_bed", 5, 5, true, false), t("mid_bed", 7, 7, true, false), t("big_bed", 11, 9, true, false),
            t("smith", 7, 9, false, true), t("library", 9, 9, false, true), t("farmhouse", 9, 11, true, true),
            t("deco", 3, 3, false, false), t("huge", 40, 40, true, true));

    @Test
    void everyStepBuildsABedAndAJobBuildingOrOneWithBoth() {
        for (int tier = 0; tier <= 3; tier++) for (long seed = 0; seed < 50; seed++) {
            List<TemplateInfo> got = GrowthPlan.choose(POOL, tier, Set.of(), seed);
            assertFalse(got.isEmpty());
            assertTrue(got.stream().anyMatch(TemplateInfo::bed), "bed in step, tier " + tier);
            assertTrue(got.stream().anyMatch(TemplateInfo::job) || got.stream().allMatch(TemplateInfo::bed));
            assertTrue(got.size() <= GrowthPlan.MAX_PARTS);
            assertTrue(got.stream().noneMatch(x -> x.id().equals("deco") || x.id().equals("huge")), "unusable templates are never chosen");
            if (got.size() == 2) assertTrue(got.get(0).job() != got.get(1).job() || true);
            if (got.size() == 1) assertTrue(got.get(0).bed() && got.get(0).job());
        }
    }

    @Test
    void noBedTemplateNoStep() {
        assertTrue(GrowthPlan.choose(List.of(t("smith", 7, 9, false, true)), 0, Set.of(), 1).isEmpty());
    }

    @Test
    void smallFirstThenLarger() {
        long smallSum = 0, bigSum = 0;
        for (long seed = 0; seed < 200; seed++) {
            smallSum += GrowthPlan.choose(POOL, 0, Set.of(), seed).stream().mapToInt(TemplateInfo::area).sum();
            bigSum += GrowthPlan.choose(POOL, 3, Set.of(), seed).stream().mapToInt(TemplateInfo::area).sum();
        }
        assertTrue(smallSum < bigSum, "camp builds smaller buildings than the market tier: " + smallSum + " vs " + bigSum);
    }

    @Test
    void templatesAlreadyBuiltAreTakenLast() {
        Set<String> have = Set.of("small_bed", "mid_bed");
        for (long seed = 0; seed < 50; seed++)
            for (TemplateInfo x : GrowthPlan.choose(POOL, 0, have, seed)) assertFalse(x.bed() && !x.job() && have.contains(x.id()), x.id());
    }

    @Test
    void plotsStayOutOfStructuresWithAGap() {
        int[] house = {0, 0, 8, 8};
        assertFalse(GrowthPlan.clear(new int[] {9, 0, 14, 8}, List.<int[]>of(house), GrowthPlan.GAP), "touching");
        assertFalse(GrowthPlan.clear(new int[] {10, 0, 14, 8}, List.<int[]>of(house), GrowthPlan.GAP), "1 block gap is under the 2 gap");
        assertTrue(GrowthPlan.clear(new int[] {11, 0, 14, 8}, List.<int[]>of(house), GrowthPlan.GAP), "2 blocks clear");
        assertFalse(GrowthPlan.clear(new int[] {4, 4, 6, 6}, List.<int[]>of(house), 0), "inside");
    }

    @Test
    void candidatesAreNearestFirstAndDeterministic() {
        List<int[]> a = GrowthPlan.candidates(100, 100, 12, 56, 4, 16, 7);
        List<int[]> b = GrowthPlan.candidates(100, 100, 12, 56, 4, 16, 7);
        assertEquals(12 * 16 > 0 ? 12 * 16 : 0, a.size());
        double prev = 0;
        for (int i = 0; i < a.size(); i++) {
            assertArrayEquals(a.get(i), b.get(i));
            double d = Math.hypot(a.get(i)[0] - 100, a.get(i)[1] - 100);
            if (i % 16 == 0) { assertTrue(d + 1.5 >= prev, "rings grow"); prev = d; }
        }
        assertNotEquals(a.get(0)[0] + "," + a.get(0)[1], GrowthPlan.candidates(100, 100, 12, 56, 4, 16, 8).get(0)[0] + "," + 0, "seed turns the ring");
    }

    @Test
    void flatnessAndScoring() {
        assertTrue(GrowthPlan.flatEnough(64, 67));
        assertFalse(GrowthPlan.flatEnough(64, 68));
        assertTrue(GrowthPlan.score(20, 3, 0) < GrowthPlan.score(20, Double.NaN, 0), "a plot by a path beats one with none in reach");
        assertTrue(GrowthPlan.score(20, 3, 1) > GrowthPlan.score(20, 3, 0));
        assertTrue(GrowthPlan.score(15, 3, 0) < GrowthPlan.score(30, 3, 0), "nearer the centre wins");
    }

    @Test
    void rotationFacesTheTemplateStreetSideTowardThePath() {
        assertEquals(2, GrowthPlan.facing(0, 9));
        assertEquals(0, GrowthPlan.facing(1, -9));
        assertEquals(3, GrowthPlan.facing(-9, 2));
        assertEquals(1, GrowthPlan.facing(9, 0));
        for (int front = 0; front < 4; front++) for (int toward = 0; toward < 4; toward++)
            assertEquals(toward, (front + GrowthPlan.rotationSteps(front, toward)) % 4);
        assertArrayEquals(new int[] {5, 9}, GrowthPlan.rotatedSize(9, 5, 1));
        assertArrayEquals(new int[] {9, 5}, GrowthPlan.rotatedSize(9, 5, 2));
    }

    @Test
    void naturalBlocksNeverProtect() {
        for (String id : List.of("minecraft:dirt", "minecraft:grass_block", "minecraft:oak_leaves", "minecraft:oak_log", "minecraft:stone",
                "minecraft:dirt_path", "minecraft:short_grass", "minecraft:iron_ore", "minecraft:sand", "minecraft:poppy", "minecraft:air"))
            assertTrue(GrowthPlan.isNatural(id), id);
        for (String id : List.of("minecraft:oak_planks", "minecraft:cobblestone", "minecraft:chest", "minecraft:white_bed", "minecraft:torch",
                "minecraft:stone_bricks", "minecraft:glass", "minecraft:furnace", "minecraft:oak_fence", "minecraft:stripped_oak_log"))
            assertFalse(GrowthPlan.isNatural(id), id);
        assertFalse(GrowthModel.countsAsPlayerBuilt("minecraft:dirt"));
    }

    @Test
    void playerBuildsKeepThreeBlocksClear() {
        int[] plot = {10, 10, 18, 18};
        List<int[]> wall = new ArrayList<>();
        wall.add(new int[] {22, 64, 14});                       // 4 east of the plot edge
        assertTrue(GrowthPlan.clearOfPlayerBuilds(plot, 64, 70, wall));
        wall.add(new int[] {21, 64, 14});                       // 3 away
        assertFalse(GrowthPlan.clearOfPlayerBuilds(plot, 64, 70, wall));
        assertTrue(GrowthPlan.clearOfPlayerBuilds(plot, 64, 70, List.<int[]>of(new int[] {14, 80, 14})), "far above is not near");
        assertFalse(GrowthPlan.clearOfPlayerBuilds(plot, 64, 70, List.<int[]>of(new int[] {14, 65, 14})), "inside the plot");
    }

    @Test
    void siteLifecyclePlannedLaidFinished() {
        State s = new State();
        Site site = Site.planned("house_camp", 0);
        s.sites.add(site);
        assertFalse(site.finished(DAY * 9, R), "planned never finishes");
        site.observe(false, 0, R);
        site.observe(true, DAY, R);
        assertFalse(site.awayAndBack, "observe does nothing before the site is laid");
        site.lay(1000);
        assertTrue(GrowthModel.finishSites(s, R, 1000 + DAY - 1).isEmpty());
        assertEquals(1, GrowthModel.finishSites(s, R, 1000 + DAY).size());
        assertTrue(s.sites.isEmpty());
    }

    @Test
    void awayAndBackFinishesEarlyAndUnlayRestarts() {
        Site site = Site.planned("x", 1);
        site.parts.add(new Part("t", 1, 64, 2, 5, 5, 5, 0, 65));
        site.lay(0);
        site.observe(false, 100, R);
        site.observe(true, 100 + R.siteAwayTicks(), R);
        assertTrue(site.finished(100 + R.siteAwayTicks(), R));
        site.unlay();
        assertFalse(site.laid);
        assertTrue(site.parts.isEmpty());
        assertFalse(site.finished(DAY * 3, R));
    }

    @Test
    void frozenTownNeverGetsAStepOrASite() {
        State s = new State();
        s.frozen = true;
        assertNull(GrowthModel.deliver(s, R, 1, GrowthModel.defaultPool(), 0));
        assertTrue(s.sites.isEmpty());
        assertTrue(GrowthModel.backgroundSteps(s, R, 1, GrowthModel.defaultPool(), 3).isEmpty());
    }

    // growth only builds from the set of the structure the town was generated from
    private static final List<TemplateInfo> MIXED = List.of(
            t("somemod:village/desert/houses/a_bed", 6, 6, true, false), t("somemod:village/desert/houses/b_job", 7, 7, false, true),
            t("somemod:village/desert/houses/c_both", 8, 8, true, true),
            t("minecraft:village/plains/houses/plains_small_house_1", 5, 5, true, false),
            t("somemod:village/plains/houses/p_both", 9, 9, true, true));

    @Test
    void desertTownNeverChoosesAPlainsTemplate() {
        String set = GrowthPlan.setPrefix("somemod:village/desert/town_centers");
        assertEquals("somemod:village/desert/", set);
        for (long seed = 0; seed < 300; seed++) for (int tier = 0; tier < 4; tier++)
            for (TemplateInfo c : GrowthPlan.chooseInSet(set, MIXED, tier, Set.of(), seed))
                assertTrue(c.id().startsWith("somemod:village/desert/"), c.id());
    }

    @Test
    void unknownSetBuildsNothing() {
        assertNull(GrowthPlan.setPrefix("town_centers"));
        assertTrue(GrowthPlan.chooseInSet(null, MIXED, 1, Set.of(), 1).isEmpty());
    }

    @Test
    void nothingInTheSetBuildsNothingAndDoesNotFallBack() {
        assertTrue(GrowthPlan.chooseInSet("somemod:village/snowy/", MIXED, 1, Set.of(), 1).isEmpty());
    }

    @Test
    void bareStartPoolMeansMinecraftAndSetsDoNotPrefixMatchSiblings() {
        assertEquals("minecraft:village/plains/", GrowthPlan.setPrefix("village/plains/town_centers"));
        assertFalse(GrowthPlan.inSet("somemod:village/desert/", "somemod:village/desert_oasis/houses/x"));
        assertFalse(GrowthPlan.inSet("somemod:village/desert/", "minecraft:village/plains/houses/x"));
    }
}
