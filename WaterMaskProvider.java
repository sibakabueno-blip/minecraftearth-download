package com.minecraftearth.data;

import java.nio.file.Files;
import java.nio.file.Path;

public class WaterMaskProvider {
    public enum SurfaceType {
        LAND,
        WATER,
        UNKNOWN
    }

    private final Path dataFilePath;
    private boolean available = false;

    public WaterMaskProvider(Path dataFilePath) {
        this.dataFilePath = dataFilePath;
        checkAvailability();
    }

    private synchronized void checkAvailability() {
        if (dataFilePath != null && Files.exists(dataFilePath) && Files.isRegularFile(dataFilePath)) {
            this.available = false; 
        } else {
            this.available = false;
        }
    }

    public SurfaceType getSurfaceType(double latitude, double longitude) {
        if (Double.isNaN(latitude) || Double.isNaN(longitude) || 
            Double.isInfinite(latitude) || Double.isInfinite(longitude) ||
            latitude < -90.0 || latitude > 90.0 || 
            longitude < -180.0 || longitude > 180.0) {
            return SurfaceType.UNKNOWN;
        }

        if (!available) {
            return SurfaceType.UNKNOWN;
        }

        return SurfaceType.UNKNOWN;
    }

    public boolean isAvailable() {
        return available;
    }
}
