package com.minecraftearth;

/**
 * Представление географических координат (широта и долгота) 
 * с проецированием блочных координат Minecraft Earth.
 */
public record GeoCoordinates(double latitude, double longitude) {

    private static final double BLOCKS_PER_DEGREE = 111319.9;

    public static GeoCoordinates fromBlockPos(int blockX, int blockZ) {
        double longitude = blockX / BLOCKS_PER_DEGREE;
        double latitude = -blockZ / BLOCKS_PER_DEGREE;
        
        double clampedLat = Math.max(-90.0, Math.min(90.0, latitude));
        double clampedLon = Math.max(-180.0, Math.min(180.0, longitude));
        
        return new GeoCoordinates(clampedLat, clampedLon);
    }
}
