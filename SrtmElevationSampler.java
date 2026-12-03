package com.minecraftearth.data;

import com.minecraftearth.GeoCoordinates;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public class SrtmElevationSampler {
    private final SrtmTileStore tileStore;
    
    private static final int SEA_LEVEL_Y = 62;

    public enum ElevationStatus {
        FOUND_LAND,
        FOUND_OCEAN_FLOOR,
        WATER_CONFIRMED_NO_DEPTH,
        FOUND_ELEVATION_SURFACE_UNKNOWN,
        LOADING,
        MISSING_FILE,
        READ_ERROR,
        NO_DATA,
        CLOSED,
        UNKNOWN
    }

    public static class ElevationResult {
        private final ElevationStatus status;
        private final int height;
        private final WaterMaskProvider.SurfaceType surfaceType;

        public ElevationResult(ElevationStatus status, int height, WaterMaskProvider.SurfaceType surfaceType) {
            this.status = status;
            this.height = height;
            this.surfaceType = surfaceType;
        }

        public ElevationStatus getStatus() { return status; }
        public int getHeight() { return height; }
        public WaterMaskProvider.SurfaceType getSurfaceType() { return surfaceType; }
    }

    public static class EvaluatedTileContext {
        private final SrtmTileStore.TileLoadResult loadResult;
        private final int targetBaseLat;
        private final int targetBaseLon;

        public EvaluatedTileContext(SrtmTileStore.TileLoadResult loadResult, int targetBaseLat, int targetBaseLon) {
            this.loadResult = loadResult;
            this.targetBaseLat = targetBaseLat;
            this.targetBaseLon = targetBaseLon;
        }

        public SrtmTileStore.TileLoadResult getLoadResult() { return loadResult; }
        public int getTargetBaseLat() { return targetBaseLat; }
        public int getTargetBaseLon() { return targetBaseLon; }
    }

    public interface BathymetryProvider {
        boolean hasData(double latitude, double longitude);
        int getBathymetryMeters(double latitude, double longitude);
    }

    private static volatile BathymetryProvider bathymetryProvider = new BathymetryProvider() {
        @Override
        public boolean hasData(double latitude, double longitude) { return false; }
        @Override
        public int getBathymetryMeters(double latitude, double longitude) { return 0; }
    };

    private static volatile WaterMaskProvider waterMaskProvider = null;

    public static void setBathymetryProvider(BathymetryProvider provider) {
        if (provider != null) {
            bathymetryProvider = provider;
        }
    }

    public static void setWaterMaskProvider(WaterMaskProvider provider) {
        if (provider != null) {
            waterMaskProvider = provider;
        }
    }

    public SrtmElevationSampler(SrtmTileStore tileStore) {
        this.tileStore = tileStore;
    }

    public static int metersToY(double meters, int minY, int maxY) {
        int calculated;
        if (meters >= 0) {
            calculated = SEA_LEVEL_Y + (int) Math.round(meters * (319.0 - SEA_LEVEL_Y) / 8850.0);
        } else {
            calculated = SEA_LEVEL_Y + (int) Math.round(meters * (SEA_LEVEL_Y - (-64.0)) / 11000.0);
        }
        return Math.max(minY, Math.min(maxY, calculated));
    }

    private static ElevationResult classifyCoordinates(double lat, double lon, List<EvaluatedTileContext> contexts, int minY, int maxY) {
        BathymetryProvider bathyLocal = bathymetryProvider;
        WaterMaskProvider maskLocal = waterMaskProvider;

        if (bathyLocal.hasData(lat, lon)) {
            int bm = bathyLocal.getBathymetryMeters(lat, lon);
            if (bm < 0) {
                return new ElevationResult(ElevationStatus.FOUND_OCEAN_FLOOR, metersToY(bm, minY, maxY), WaterMaskProvider.SurfaceType.WATER);
            }
        }

        WaterMaskProvider.SurfaceType maskType = WaterMaskProvider.SurfaceType.UNKNOWN;
        boolean maskAvailable = (maskLocal != null && maskLocal.isAvailable());
        if (maskAvailable) {
            maskType = maskLocal.getSurfaceType(lat, lon);
        }

        boolean hasLoading = false;
        boolean hasError = false;
        boolean hasMissing = false;
        boolean hasClosed = false;
        
        boolean primaryTileLoadedAndCovering = false;
        boolean foundValidElevation = false;
        int bestElevationHeight = minY;

        int expectedBaseLat = (int) Math.floor(lat);
        int expectedBaseLon = (int) Math.floor(lon);

        if (contexts != null) {
            for (int i = 0; i < contexts.size(); i++) {
                EvaluatedTileContext ctx = contexts.get(i);
                if (ctx == null || ctx.getLoadResult() == null) continue;

                SrtmTileStore.TileLoadResult res = ctx.getLoadResult();
                boolean isPrimaryContext = (ctx.getTargetBaseLat() == expectedBaseLat && ctx.getTargetBaseLon() == expectedBaseLon);

                if (isPrimaryContext) {
                    if (res.getStatus() == SrtmTileStore.LoadStatus.LOADING) hasLoading = true;
                    if (res.getStatus() == SrtmTileStore.LoadStatus.READ_ERROR) hasError = true;
                    if (res.getStatus() == SrtmTileStore.LoadStatus.MISSING_FILE) hasMissing = true;
                    if (res.getStatus() == SrtmTileStore.LoadStatus.CLOSED) hasClosed = true;
                    if (res.getStatus() == SrtmTileStore.LoadStatus.FOUND) primaryTileLoadedAndCovering = true;
                }

                if (res.getStatus() == SrtmTileStore.LoadStatus.FOUND && res.getTile() != null) {
                    HgtTile tile = res.getTile();
                    if (lat >= tile.getBaseLat() && lat <= tile.getBaseLat() + 1.0 &&
                        lon >= tile.getBaseLon() && lon <= tile.getBaseLon() + 1.0) {
                        short meters = tile.getElevation(lat, lon);
                        if (meters != -32768) {
                            foundValidElevation = true;
                            bestElevationHeight = metersToY(meters, minY, maxY);
                        }
                    }
                }
            }
        }

        if (hasLoading && !primaryTileLoadedAndCovering && !foundValidElevation) {
            return new ElevationResult(ElevationStatus.LOADING, minY, WaterMaskProvider.SurfaceType.UNKNOWN);
        }
        if (hasError && !foundValidElevation) return new ElevationResult(ElevationStatus.READ_ERROR, minY, WaterMaskProvider.SurfaceType.UNKNOWN);
        if (hasClosed && !foundValidElevation) return new ElevationResult(ElevationStatus.CLOSED, minY, WaterMaskProvider.SurfaceType.UNKNOWN);

        if (maskType == WaterMaskProvider.SurfaceType.WATER) {
            return new ElevationResult(ElevationStatus.WATER_CONFIRMED_NO_DEPTH, minY, WaterMaskProvider.SurfaceType.WATER);
        }

        if (foundValidElevation) {
            if (!maskAvailable) {
                return new ElevationResult(ElevationStatus.FOUND_ELEVATION_SURFACE_UNKNOWN, bestElevationHeight, WaterMaskProvider.SurfaceType.UNKNOWN);
            }
            if (maskType == WaterMaskProvider.SurfaceType.LAND) {
                return new ElevationResult(ElevationStatus.FOUND_LAND, bestElevationHeight, WaterMaskProvider.SurfaceType.LAND);
            }
            return new ElevationResult(ElevationStatus.FOUND_ELEVATION_SURFACE_UNKNOWN, bestElevationHeight, WaterMaskProvider.SurfaceType.UNKNOWN);
        }

        if (hasMissing) {
            return new ElevationResult(ElevationStatus.MISSING_FILE, minY, maskType);
        }

        return new ElevationResult(ElevationStatus.UNKNOWN, minY, maskType);
    }

    public static ElevationResult sampleHeightFromPinned(List<EvaluatedTileContext> contexts, int blockX, int blockZ, int minY, int maxY) {
        GeoCoordinates geo = GeoCoordinates.fromBlockPos(blockX, blockZ);
        return classifyCoordinates(geo.latitude(), geo.longitude(), contexts, minY, maxY);
    }

    public CompletableFuture<ElevationResult> sampleHeightAsync(int blockX, int blockZ, int minY, int maxY) {
        GeoCoordinates geo = GeoCoordinates.fromBlockPos(blockX, blockZ);
        double lat = geo.latitude();
        double lon = geo.longitude();

        double normLat = Math.max(-90.0, Math.min(90.0, lat));
        double normLon = Math.max(-180.0, Math.min(180.0, lon));
        if (normLat == 90.0) normLat = 89.0;
        if (normLon == 180.0) normLon = 179.0;

        int baseLat = (int) Math.floor(normLat);
        int baseLon = (int) Math.floor(normLon);

        CompletableFuture<SrtmTileStore.TileLoadResult> primaryFuture = tileStore.getTileResultAsync(normLat, normLon);

        return primaryFuture.thenCompose(primaryRes -> {
            BathymetryProvider bathyLocal = bathymetryProvider;
            if (bathyLocal.hasData(normLat, normLon)) {
                int bm = bathyLocal.getBathymetryMeters(normLat, normLon);
                if (bm < 0) {
                    return CompletableFuture.completedFuture(new ElevationResult(ElevationStatus.FOUND_OCEAN_FLOOR, metersToY(bm, minY, maxY), WaterMaskProvider.SurfaceType.WATER));
                }
            }

            WaterMaskProvider maskLocal = waterMaskProvider;
            boolean maskAvailable = (maskLocal != null && maskLocal.isAvailable());
            WaterMaskProvider.SurfaceType maskType = maskAvailable ? maskLocal.getSurfaceType(normLat, normLon) : WaterMaskProvider.SurfaceType.UNKNOWN;

            boolean primaryValid = false;
            int primaryHeight = minY;
            if (primaryRes != null && primaryRes.getStatus() == SrtmTileStore.LoadStatus.FOUND && primaryRes.getTile() != null) {
                HgtTile tile = primaryRes.getTile();
                if (normLat >= tile.getBaseLat() && normLat <= tile.getBaseLat() + 1.0 &&
                    normLon >= tile.getBaseLon() && normLon <= tile.getBaseLon() + 1.0) {
                    short meters = tile.getElevation(normLat, normLon);
                    if (meters != -32768) {
                        primaryValid = true;
                        primaryHeight = metersToY(meters, minY, maxY);
                    }
                }
            }

            if (primaryValid) {
                if (maskType == WaterMaskProvider.SurfaceType.WATER) {
                    return CompletableFuture.completedFuture(new ElevationResult(ElevationStatus.WATER_CONFIRMED_NO_DEPTH, minY, WaterMaskProvider.SurfaceType.WATER));
                }
                ElevationStatus status;
                if (maskAvailable && maskType == WaterMaskProvider.SurfaceType.LAND) {
                    status = ElevationStatus.FOUND_LAND;
                } else {
                    status = ElevationStatus.FOUND_ELEVATION_SURFACE_UNKNOWN;
                }
                return CompletableFuture.completedFuture(new ElevationResult(status, primaryHeight, maskType));
            }

            List<CompletableFuture<SrtmTileStore.TileLoadResult>> futures = new ArrayList<>();
            futures.add(CompletableFuture.completedFuture(primaryRes));
            List<int[]> coords = new ArrayList<>();
            coords.add(new int[]{baseLat, baseLon});

            int[][] neighbors = {
                {baseLat + 1, baseLon}, {baseLat, baseLon + 1},
                {baseLat - 1, baseLon}, {baseLat, baseLon - 1},
                {baseLat - 1, baseLon - 1}, {baseLat - 1, baseLon + 1},
                {baseLat + 1, baseLon - 1}, {baseLat + 1, baseLon + 1}
            };

            for (int[] n : neighbors) {
                if (n[0] >= -90 && n[0] <= 90 && n[1] >= -180 && n[1] <= 180) {
                    futures.add(tileStore.getTileResultAsync(n[0], n[1]));
                    coords.add(n);
                }
            }

            CompletableFuture<?>[] allFutures = futures.toArray(new CompletableFuture[0]);

            return CompletableFuture.allOf(allFutures).thenApply(v -> {
                List<EvaluatedTileContext> results = new ArrayList<>();
                for (int i = 0; i < futures.size(); i++) {
                    SrtmTileStore.TileLoadResult r = futures.get(i).join();
                    int[] c = coords.get(i);
                    results.add(new EvaluatedTileContext(r, c[0], c[1]));
                }
                return classifyCoordinates(normLat, normLon, results, minY, maxY);
            });
        });
    }
}
