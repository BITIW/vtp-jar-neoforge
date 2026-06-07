package io.github.vrawtex;

import com.mojang.logging.LogUtils;
import net.minecraft.server.packs.PackType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.event.AddPackFindersEvent;
import org.slf4j.Logger;

@Mod(VrawtexMod.MOD_ID)
public final class VrawtexMod {
    public static final String MOD_ID = "vrawtex";
    public static final Logger LOGGER = LogUtils.getLogger();

    public VrawtexMod(IEventBus modBus) {
        modBus.addListener(this::addPackFinders);
    }

    private void addPackFinders(AddPackFindersEvent event) {
        if (event.getPackType() == PackType.CLIENT_RESOURCES) {
            event.addRepositorySource(new VrawtexPackSource());
        }
    }
}
