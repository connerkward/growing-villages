package io.github.connerkward.growingvillages;

import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import org.slf4j.Logger;

/** Growing Villages: connected, traded-with villages grow over time, one building at a time. */
@Mod(GrowingVillages.MOD_ID)
public final class GrowingVillages {
    public static final String MOD_ID = "tradewind_growing_villages";
    static final Logger LOG = LogUtils.getLogger();

    public GrowingVillages(IEventBus modBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.COMMON, GrowthConfig.SPEC, "growingvillages-common.toml");
        GrowthGlue.register();
        GrowthCommands.register();
        LOG.info("Growing Villages loaded");
    }
}
