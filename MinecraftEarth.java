package com.minecraftearth;

import com.minecraftearth.data.SrtmElevationSampler;
import com.minecraftearth.data.SrtmService;
import com.minecraftearth.data.WaterMaskProvider;
import com.minecraftearth.world.gen.EarthChunkGenerator;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class MinecraftEarth implements ModInitializer {
    public static final String MOD_ID = "minecraftearth";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        EarthPaths.ensureDirectories();
        SrtmService.initialize(EarthPaths.getSrtmDir());
        SrtmElevationSampler.setWaterMaskProvider(new WaterMaskProvider(EarthPaths.getWaterMaskFile()));

        Registry.register(
                Registries.CHUNK_GENERATOR,
                Identifier.of(MOD_ID, "earth"),
                EarthChunkGenerator.CODEC
        );

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> SrtmService.shutdown());
        LOGGER.info("Minecraft Earth mod initialized for 1.21.4");
    }
}
