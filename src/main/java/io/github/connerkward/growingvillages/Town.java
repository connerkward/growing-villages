package io.github.connerkward.growingvillages;

/**
 * A town the mod knows: a generated village (found near a player) or a camp another mod registered through
 * {@link GrowingVillagesApi}. {@code style} is the template-pool set it builds from ("minecraft:village/plains/"), or
 * empty to read it from the village structure at the town centre.
 */
public record Town(String id, String dim, int x, int y, int z, String name, String style, String founder) {
    public Town(String id, String dim, int x, int y, int z, String name, String style) { this(id, dim, x, y, z, name, style, ""); }
    public boolean founded() { return founder != null && !founder.isEmpty(); }
    public boolean hasStyle() { return style != null && !style.isEmpty(); }
}
