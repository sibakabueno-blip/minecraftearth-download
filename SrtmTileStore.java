package com.minecraftearth.data;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class SrtmTileStore {

    public enum LoadStatus {
        FOUND,
        LOADING,
        MISSING_FILE,
        READ_ERROR,
        CLOSED,
        NO_DATA
    }

    public static class TileLoadResult {
        private final LoadStatus status;
        private final HgtTile tile;

        public TileLoadResult(LoadStatus status, HgtTile tile) {
            this.status = status;
            this.tile = tile;
        }

        public LoadStatus getStatus() { return status; }
        public HgtTile getTile() { return tile; }
    }

    private final Path dataDirectory;
    private final Map<String, CompletableFuture<TileLoadResult>> inFlight = new ConcurrentHashMap<>();
    
    private final Map<String, TileLoadResult> completedCache = new LinkedHashMap<String, TileLoadResult>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, TileLoadResult> eldest) {
            return size() > 256;
        }
    };

    private final ExecutorService ioExecutor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "SRTM-IO-Thread");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean isClosed = new AtomicBoolean(false);

    public SrtmTileStore(Path dataDirectory) {
        this.dataDirectory = dataDirectory;
    }

    private String getTileKey(int baseLat, int baseLon) {
        char latDir = baseLat >= 0 ? 'N' : 'S';
        char lonDir = baseLon >= 0 ? 'E' : 'W';
        return String.format("%c%02d%c%03d.hgt", latDir, Math.abs(baseLat), lonDir, Math.abs(baseLon));
    }

    private Path getTilePath(int baseLat, int baseLon) {
        if (dataDirectory == null) return null;
        return dataDirectory.resolve(getTileKey(baseLat, baseLon));
    }

    public CompletableFuture<TileLoadResult> getTileResultAsync(double latitude, double longitude) {
        if (isClosed.get()) {
            return CompletableFuture.completedFuture(new TileLoadResult(LoadStatus.CLOSED, null));
        }

        int baseLat = (int) Math.floor(latitude);
        int baseLon = (int) Math.floor(longitude);

        if (latitude == 90.0) baseLat = 89;
        if (longitude == 180.0) baseLon = 179;

        final int normalizedBaseLat = baseLat;
        final int normalizedBaseLon = baseLon;
        String key = getTileKey(normalizedBaseLat, normalizedBaseLon);

        synchronized (this) {
            if (isClosed.get()) {
                return CompletableFuture.completedFuture(new TileLoadResult(LoadStatus.CLOSED, null));
            }

            TileLoadResult cachedResult = completedCache.get(key);
            if (cachedResult != null) {
                return CompletableFuture.completedFuture(cachedResult);
            }

            CompletableFuture<TileLoadResult> existingFuture = inFlight.get(key);
            if (existingFuture != null) {
                return existingFuture;
            }

            CompletableFuture<TileLoadResult> future = new CompletableFuture<>();
            inFlight.put(key, future);

            try {
                ioExecutor.submit(() -> {
                    if (isClosed.get()) {
                        synchronized (this) {
                            inFlight.remove(key);
                        }
                        future.complete(new TileLoadResult(LoadStatus.CLOSED, null));
                        return;
                    }

                    Path path = getTilePath(normalizedBaseLat, normalizedBaseLon);
                    TileLoadResult result;
                    if (path == null || !Files.exists(path) || !Files.isRegularFile(path)) {
                        result = new TileLoadResult(LoadStatus.MISSING_FILE, null);
                    } else {
                        try {
                            HgtTile tile = HgtTile.load(path, normalizedBaseLat, normalizedBaseLon);
                            result = new TileLoadResult(LoadStatus.FOUND, tile);
                        } catch (IOException e) {
                            result = new TileLoadResult(LoadStatus.READ_ERROR, null);
                        }
                    }

                    synchronized (this) {
                        inFlight.remove(key);
                        if (isClosed.get()) {
                            future.complete(new TileLoadResult(LoadStatus.CLOSED, null));
                        } else {
                            completedCache.put(key, result);
                            future.complete(result);
                        }
                    }
                });
            } catch (Exception e) {
                synchronized (this) {
                    inFlight.remove(key);
                }
                future.complete(new TileLoadResult(LoadStatus.CLOSED, null));
            }

            return future;
        }
    }

    public void shutdown() {
        if (isClosed.compareAndSet(false, true)) {
            ioExecutor.shutdownNow();
            synchronized (this) {
                for (CompletableFuture<TileLoadResult> future : inFlight.values()) {
                    future.complete(new TileLoadResult(LoadStatus.CLOSED, null));
                }
                inFlight.clear();
                completedCache.clear();
            }
        }
    }
}
