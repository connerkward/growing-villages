package io.github.connerkward.growingvillages;

import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.ICancellableEvent;

/**
 * Posted on {@code NeoForge.EVENT_BUS} (server thread) whenever a source asks to add growth to a village through
 * {@link GrowingVillagesApi#addGrowth}, before the per-source daily cap is applied. A listener can cancel it or change
 * the amount (a mod that wants to scale or veto growth). Growing Villages' own villager-trade source goes through here too.
 */
public class VillageGrowthEvent extends Event implements ICancellableEvent {
    private final String townId;
    private final String sourceId;
    private double amount;

    public VillageGrowthEvent(String townId, String sourceId, double amount) {
        this.townId = townId; this.sourceId = sourceId; this.amount = amount;
    }

    public String getTownId() { return townId; }
    public String getSourceId() { return sourceId; }
    /** Growth points about to be added (a delivery is 1.0). */
    public double getAmount() { return amount; }
    public void setAmount(double amount) { this.amount = amount; }
}
