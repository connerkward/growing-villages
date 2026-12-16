package io.github.connerkward.growingvillages;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** growth sites avoid water and follow the land. */
class SiteRuleTest {
    @Test void waterAnywhereInTheMarginBoxRejects() {
        assertFalse(GrowthPlan.siteOk(true, 64, 64, 3));
        assertTrue(GrowthPlan.siteOk(false, 64, 64, 3));
    }
    @Test void marginBoxGrowsByTwo() {
        assertArrayEquals(new int[]{8, 8, 22, 22}, GrowthPlan.waterBox(new int[]{10, 10, 20, 20}));
    }
    @Test void rangeLimitIsConfigurable() {
        assertTrue(GrowthPlan.siteOk(false, 60, 63, 3));
        assertFalse(GrowthPlan.siteOk(false, 60, 64, 3));
        assertTrue(GrowthPlan.siteOk(false, 60, 64, 4));
    }
    @Test void taperNeverMakesAWall() {
        int pad = 64;
        // low ground fills 1:1: next to the pad (d=1) top 63, then 62 ...
        assertEquals(63, GrowthPlan.taperTop(50, pad, 1));
        assertEquals(60, GrowthPlan.taperTop(50, pad, 4));
        assertEquals(60, GrowthPlan.taperTop(55, pad, 4));
    }
    @Test void taperSlopeIsAtMostOneToOne() {
        for (int nat = 40; nat <= 90; nat += 5) {
            int prev = 64;
            for (int d = 1; d <= GrowthPlan.TAPER_REACH; d++) {
                int t = GrowthPlan.taperTop(nat, 64, d);
                assertTrue(Math.abs(t - prev) <= 1 || t == nat, "nat " + nat + " d " + d + " step " + prev + "->" + t);
                prev = t;
            }
        }
    }
    @Test void highGroundIsCutGently() {
        assertEquals(65, GrowthPlan.taperTop(80, 64, 1));
        assertEquals(68, GrowthPlan.taperTop(80, 64, 4));
        assertEquals(66, GrowthPlan.taperTop(66, 64, 4));
    }
    @Test void taperSkipsColumnsWithBuildsOrPath() {
        assertTrue(GrowthPlan.columnTaperable(java.util.List.of("minecraft:dirt", "minecraft:grass_block", "minecraft:air", "minecraft:poppy")));
        for (String b : new String[]{"minecraft:oak_planks", "minecraft:oak_fence", "minecraft:oak_door", "minecraft:torch", "minecraft:glass",
                "minecraft:red_bed", "minecraft:crafting_table", "minecraft:dirt_path"})
            assertFalse(GrowthPlan.columnTaperable(java.util.List.of("minecraft:dirt", b)), b);
    }
}
