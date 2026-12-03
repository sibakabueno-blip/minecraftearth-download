package com.minecraftearth.data;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

public class HgtTile {
    private final int baseLat;
    private final int baseLon;
    private final int resolution;
    private final short[] elevations;

    public static final short NODATA = -32768;

    public HgtTile(int baseLat, int baseLon, int resolution, short[] elevations) {
        this.baseLat = baseLat;
        this.baseLon = baseLon;
        this.resolution = resolution;
        this.elevations = elevations;
    }

    public static HgtTile load(Path filePath, int baseLat, int baseLon) throws IOException {
        byte[] bytes = Files.readAllBytes(filePath);
        int size = bytes.length;
        
        int res;
        if (size == 1201 * 1201 * 2) {
            res = 1201;
        } else if (size == 3601 * 3601 * 2) {
            res = 3601;
        } else {
            throw new IOException("Invalid HGT file size: " + size + " for file " + filePath);
        }

        short[] elevs = new short[res * res];
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        for (int i = 0; i < elevs.length; i++) {
            elevs[i] = buf.getShort();
        }

        return new HgtTile(baseLat, baseLon, res, elevs);
    }

    public int getBaseLat() { return baseLat; }
    public int getBaseLon() { return baseLon; }
    public int getResolution() { return resolution; }

    public short getElevation(double lat, double lon) {
        if (elevations == null || resolution <= 0) return NODATA;

        double relLat = lat - baseLat;
        double relLon = lon - baseLon;

        if (relLat < 0.0 || relLat > 1.0 || relLon < 0.0 || relLon > 1.0) {
            return NODATA;
        }

        int row = (int) Math.round((1.0 - relLat) * (resolution - 1));
        int col = (int) Math.round(relLon * (resolution - 1));

        row = Math.max(0, Math.min(resolution - 1, row));
        col = Math.max(0, Math.min(resolution - 1, col));

        int idx = row * resolution + col;
        if (idx < 0 || idx >= elevations.length) {
            return NODATA;
        }

        return elevations[idx];
    }
}
