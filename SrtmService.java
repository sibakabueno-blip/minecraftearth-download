package com.minecraftearth.data;

import java.nio.file.Path;

public class SrtmService {
    private static volatile SrtmTileStore instance = null;

    public static synchronized void initialize(Path dataDirectory) {
        if (instance != null) {
            instance.shutdown();
        }
        instance = new SrtmTileStore(dataDirectory);
    }

    public static SrtmTileStore getInstance() {
        if (instance == null) {
            synchronized (SrtmService.class) {
                if (instance == null) {
                    instance = new SrtmTileStore(null);
                }
            }
        }
        return instance;
    }

    public static synchronized void shutdown() {
        if (instance != null) {
            instance.shutdown();
            instance = null;
        }
    }
}
