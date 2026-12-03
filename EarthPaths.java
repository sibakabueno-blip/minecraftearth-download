package com.minecraftearth;

import net.fabricmc.loader.api.FabricLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class EarthPaths {
    public static Path getRootDir() {
        return FabricLoader.getInstance().getConfigDir().resolve("minecraftearth");
    }

    public static Path getSrtmDir() {
        return getRootDir().resolve("srtm");
    }

    public static Path getWaterMaskFile() {
        return getRootDir().resolve("water_mask.dat");
    }

    public static void ensureDirectories() {
        try {
            Files.createDirectories(getSrtmDir());
        } catch (IOException e) {
            MinecraftEarth.LOGGER.error("Failed to create Minecraft Earth directories", e);
        }
    }
}
