package com.minecraftearth.world.gen;

import com.minecraftearth.GeoCoordinates;
import com.minecraftearth.data.SrtmElevationSampler;
import com.minecraftearth.data.SrtmService;
import com.minecraftearth.data.SrtmTileStore;
import com.minecraftearth.data.WaterMaskProvider;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.util.Util;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.ChunkRegion;
import net.minecraft.world.HeightLimitView;
import net.minecraft.world.Heightmap;
import net.minecraft.world.biome.source.BiomeAccess;
import net.minecraft.world.biome.source.BiomeSource;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.StructureAccessor;
import net.minecraft.world.gen.chunk.Blender;
import net.minecraft.world.gen.chunk.ChunkGenerator;
import net.minecraft.world.gen.chunk.VerticalBlockSample;
import net.minecraft.world.gen.noise.NoiseConfig;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

public class EarthChunkGenerator extends ChunkGenerator {

    public static final MapCodec<EarthChunkGenerator> CODEC = RecordCodecBuilder.mapCodec(instance ->
            instance.group(
                    BiomeSource.CODEC.fieldOf("biome_source").forGetter(ChunkGenerator::getBiomeSource)
            ).apply(instance, EarthChunkGenerator::new)
    );

    private final ConcurrentHashMap<Long, ChunkElevationData> activeGeneratingChunks = new ConcurrentHashMap<>();
    
    private final Map<Long, ChunkElevationData> completedChunkCache = new LinkedHashMap<Long, ChunkElevationData>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, ChunkElevationData> eldest) {
            return size() > 4096;
        }
    };
    private final ReentrantReadWriteLock cacheLock = new ReentrantReadWriteLock();

    public static class ChunkElevationData {
        private final int[] heights = new int[256];
        private final WaterMaskProvider.SurfaceType[] surfaceTypes = new WaterMaskProvider.SurfaceType[256];
        private final SrtmElevationSampler.ElevationStatus[] statuses = new SrtmElevationSampler.ElevationStatus[256];

        public void set(int x, int z, int height, WaterMaskProvider.SurfaceType surfaceType, SrtmElevationSampler.ElevationStatus status) {
            int idx = (x & 15) << 4 | (z & 15);
            heights[idx] = height;
            surfaceTypes[idx] = surfaceType;
            statuses[idx] = status;
        }

        public int getHeight(int x, int z) { return heights[(x & 15) << 4 | (z & 15)]; }
        public WaterMaskProvider.SurfaceType getSurfaceType(int x, int z) { return surfaceTypes[(x & 15) << 4 | (z & 15)]; }
        public SrtmElevationSampler.ElevationStatus getStatus(int x, int z) { return statuses[(x & 15) << 4 | (z & 15)]; }
    }

    public EarthChunkGenerator(BiomeSource biomeSource) {
        super(biomeSource);
    }

    private SrtmTileStore getActiveStore() {
        return SrtmService.getInstance();
    }

    @Override
    protected MapCodec<? extends ChunkGenerator> getCodec() { return CODEC; }

    @Override
    public void carve(ChunkRegion chunkRegion, long seed, NoiseConfig noiseConfig, BiomeAccess biomeAccess, StructureAccessor structureAccessor, Chunk chunk) {}

    private long getChunkKey(int chunkX, int chunkZ) {
        return (((long) chunkX) << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    @Override
    public CompletableFuture<Chunk> populateNoise(Blender blender, NoiseConfig noiseConfig, StructureAccessor structureAccessor, Chunk chunk) {
        int startX = chunk.getPos().getStartX();
        int startZ = chunk.getPos().getStartZ();
        long chunkKey = getChunkKey(chunk.getPos().x, chunk.getPos().z);

        SrtmTileStore activeStore = getActiveStore();
        int minY = chunk.getBottomY();
        int maxY = chunk.getTopYInclusive();

        GeoCoordinates nw = GeoCoordinates.fromBlockPos(startX, startZ);
        GeoCoordinates ne = GeoCoordinates.fromBlockPos(startX + 15, startZ);
        GeoCoordinates sw = GeoCoordinates.fromBlockPos(startX, startZ + 15);
        GeoCoordinates se = GeoCoordinates.fromBlockPos(startX + 15, startZ + 15);

        double minLat = Math.min(Math.min(nw.latitude(), ne.latitude()), Math.min(sw.latitude(), se.latitude()));
        double maxLat = Math.max(Math.max(nw.latitude(), ne.latitude()), Math.max(sw.latitude(), se.latitude()));
        double minLon = Math.min(Math.min(nw.longitude(), ne.longitude()), Math.min(sw.longitude(), se.longitude()));
        double maxLon = Math.max(Math.max(nw.longitude(), ne.longitude()), Math.max(sw.longitude(), se.longitude()));

        int minTileLat = (int) Math.floor(minLat);
        int maxTileLat = (int) Math.floor(maxLat);
        int minTileLon = (int) Math.floor(minLon);
        int maxTileLon = (int) Math.floor(maxLon);

        List<CompletableFuture<SrtmTileStore.TileLoadResult>> tileFutures = new ArrayList<>();
        List<int[]> tileCoords = new ArrayList<>();

        for (int tLat = minTileLat - 1; tLat <= maxTileLat + 1; tLat++) {
            for (int tLon = minTileLon - 1; tLon <= maxTileLon + 1; tLon++) {
                if (tLat >= -90 && tLat <= 90 && tLon >= -180 && tLon <= 180) {
                    tileFutures.add(activeStore.getTileResultAsync(tLat, tLon));
                    tileCoords.add(new int[]{tLat, tLon});
                }
            }
        }

        CompletableFuture<?>[] allTileFutures = tileFutures.toArray(new CompletableFuture[0]);

        return CompletableFuture.allOf(allTileFutures).thenApplyAsync(v -> {
            List<SrtmElevationSampler.EvaluatedTileContext> evaluatedContexts = new ArrayList<>();
            for (int i = 0; i < tileFutures.size(); i++) {
                SrtmTileStore.TileLoadResult res = tileFutures.get(i).join();
                int[] c = tileCoords.get(i);
                evaluatedContexts.add(new SrtmElevationSampler.EvaluatedTileContext(res, c[0], c[1]));
            }

            ChunkElevationData elevationData = new ChunkElevationData();

            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    int worldX = startX + x;
                    int worldZ = startZ + z;
                    SrtmElevationSampler.ElevationResult res = SrtmElevationSampler.sampleHeightFromPinned(
                            evaluatedContexts,
                            worldX, worldZ, minY, maxY
                    );
                    elevationData.set(x, z, res.getHeight(), res.getSurfaceType(), res.getStatus());
                }
            }

            activeGeneratingChunks.put(chunkKey, elevationData);

            BlockState stone = Blocks.STONE.getDefaultState();
            BlockState water = Blocks.WATER.getDefaultState();
            int seaLevel = getSeaLevel();
            BlockPos.Mutable mutablePos = new BlockPos.Mutable();

            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    SrtmElevationSampler.ElevationStatus status = elevationData.getStatus(x, z);
                    if (status != SrtmElevationSampler.ElevationStatus.FOUND_LAND && 
                        status != SrtmElevationSampler.ElevationStatus.FOUND_OCEAN_FLOOR &&
                        status != SrtmElevationSampler.ElevationStatus.FOUND_ELEVATION_SURFACE_UNKNOWN &&
                        status != SrtmElevationSampler.ElevationStatus.WATER_CONFIRMED_NO_DEPTH) {
                        continue; 
                    }

                    int surfaceHeight = elevationData.getHeight(x, z);
                    WaterMaskProvider.SurfaceType surfaceType = elevationData.getSurfaceType(x, z);
                    int clampedSurface = Math.min(Math.max(surfaceHeight, minY), maxY);

                    if (status == SrtmElevationSampler.ElevationStatus.FOUND_LAND || 
                        status == SrtmElevationSampler.ElevationStatus.FOUND_OCEAN_FLOOR ||
                        status == SrtmElevationSampler.ElevationStatus.FOUND_ELEVATION_SURFACE_UNKNOWN) {
                        for (int y = minY; y <= clampedSurface; y++) {
                            mutablePos.set(startX + x, y, startZ + z);
                            chunk.setBlockState(mutablePos, stone, false);
                        }
                    }

                    if (surfaceType == WaterMaskProvider.SurfaceType.WATER || status == SrtmElevationSampler.ElevationStatus.WATER_CONFIRMED_NO_DEPTH) {
                        int waterBase = (status == SrtmElevationSampler.ElevationStatus.WATER_CONFIRMED_NO_DEPTH) ? minY - 1 : clampedSurface;
                        for (int y = waterBase + 1; y <= Math.min(seaLevel, maxY); y++) {
                            mutablePos.set(startX + x, y, startZ + z);
                            chunk.setBlockState(mutablePos, water, false);
                        }
                    }
                }
            }
            return chunk;
        }, Util.getMainWorkerExecutor());
    }

    @Override
    public void buildSurface(ChunkRegion region, StructureAccessor structures, NoiseConfig noiseConfig, Chunk chunk) {
        long chunkKey = getChunkKey(chunk.getPos().x, chunk.getPos().z);
        
        ChunkElevationData elevationData = activeGeneratingChunks.remove(chunkKey);
        if (elevationData != null) {
            cacheLock.writeLock().lock();
            try {
                completedChunkCache.put(chunkKey, elevationData);
            } finally {
                cacheLock.writeLock().unlock();
            }
        } else {
            cacheLock.writeLock().lock();
            try {
                elevationData = completedChunkCache.get(chunkKey);
            } finally {
                cacheLock.writeLock().unlock();
            }
        }

        int startX = chunk.getPos().getStartX();
        int startZ = chunk.getPos().getStartZ();
        int minY = chunk.getBottomY();
        int maxY = chunk.getTopYInclusive();

        BlockState grass = Blocks.GRASS_BLOCK.getDefaultState();
        BlockState dirt = Blocks.DIRT.getDefaultState();
        BlockState sand = Blocks.SAND.getDefaultState();
        BlockPos.Mutable mutablePos = new BlockPos.Mutable();

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int worldX = startX + x;
                int worldZ = startZ + z;
                
                if (elevationData == null) {
                    continue;
                }

                int surfaceHeight = elevationData.getHeight(x, z);
                WaterMaskProvider.SurfaceType surfaceType = elevationData.getSurfaceType(x, z);
                SrtmElevationSampler.ElevationStatus status = elevationData.getStatus(x, z);

                if (status != SrtmElevationSampler.ElevationStatus.FOUND_LAND && 
                    status != SrtmElevationSampler.ElevationStatus.FOUND_OCEAN_FLOOR) {
                    continue;
                }

                if (surfaceHeight >= minY && surfaceHeight <= maxY) {
                    mutablePos.set(worldX, surfaceHeight, worldZ);
                    boolean isWater = (surfaceType == WaterMaskProvider.SurfaceType.WATER);
                    BlockState topBlock = isWater ? sand : grass;
                    chunk.setBlockState(mutablePos, topBlock, false);

                    for (int d = 1; d < 4; d++) {
                        int subY = surfaceHeight - d;
                        if (subY >= minY) {
                            mutablePos.set(worldX, subY, worldZ);
                            chunk.setBlockState(mutablePos, dirt, false);
                        }
                    }
                }
            }
        }
    }

    @Override
    public int getSeaLevel() { return 62; }
    @Override
    public int getMinimumY() { return -64; }
    @Override
    public int getWorldHeight() { return 384; }

    @Override
    public int getHeight(int x, int z, Heightmap.Type heightmap, HeightLimitView world, NoiseConfig noiseConfig) {
        long chunkKey = getChunkKey(x >> 4, z >> 4);
        ChunkElevationData data;
        cacheLock.writeLock().lock();
        try {
            data = activeGeneratingChunks.get(chunkKey);
            if (data == null) {
                data = completedChunkCache.get(chunkKey);
            }
        } finally {
            cacheLock.writeLock().unlock();
        }

        int minY = world.getBottomY();
        int seaLevel = getSeaLevel();

        if (data == null) {
            return minY;
        }

        int baseHeight = data.getHeight(x & 15, z & 15);
        WaterMaskProvider.SurfaceType surfaceType = data.getSurfaceType(x & 15, z & 15);
        SrtmElevationSampler.ElevationStatus status = data.getStatus(x & 15, z & 15);

        if (status != SrtmElevationSampler.ElevationStatus.FOUND_LAND && 
            status != SrtmElevationSampler.ElevationStatus.FOUND_OCEAN_FLOOR &&
            status != SrtmElevationSampler.ElevationStatus.FOUND_ELEVATION_SURFACE_UNKNOWN &&
            status != SrtmElevationSampler.ElevationStatus.WATER_CONFIRMED_NO_DEPTH) {
            return minY;
        }

        if (heightmap == Heightmap.Type.OCEAN_FLOOR || heightmap == Heightmap.Type.OCEAN_FLOOR_WG) {
            if (status == SrtmElevationSampler.ElevationStatus.WATER_CONFIRMED_NO_DEPTH) {
                return minY;
            }
            return baseHeight + 1;
        }
        
        if (heightmap == Heightmap.Type.WORLD_SURFACE || heightmap == Heightmap.Type.WORLD_SURFACE_WG ||
            heightmap == Heightmap.Type.MOTION_BLOCKING || heightmap == Heightmap.Type.MOTION_BLOCKING_NO_LEAVES) {
            boolean isWater = (surfaceType == WaterMaskProvider.SurfaceType.WATER || status == SrtmElevationSampler.ElevationStatus.WATER_CONFIRMED_NO_DEPTH);
            int surfaceY = isWater ? Math.max(baseHeight, seaLevel) : baseHeight;
            return surfaceY + 1;
        }
        
        return baseHeight + 1;
    }

    @Override
    public VerticalBlockSample getColumnSample(int x, int z, HeightLimitView world, NoiseConfig noiseConfig) {
        int minY = world.getBottomY();
        int maxY = world.getTopYInclusive();
        int size = maxY - minY + 1;
        BlockState[] states = new BlockState[size];

        long chunkKey = getChunkKey(x >> 4, z >> 4);
        ChunkElevationData data;
        cacheLock.writeLock().lock();
        try {
            data = activeGeneratingChunks.get(chunkKey);
            if (data == null) {
                data = completedChunkCache.get(chunkKey);
            }
        } finally {
            cacheLock.writeLock().unlock();
        }

        if (data == null) {
            Arrays.fill(states, Blocks.AIR.getDefaultState());
            return new VerticalBlockSample(minY, states);
        }

        int surfaceHeight = data.getHeight(x & 15, z & 15);
        WaterMaskProvider.SurfaceType surfaceType = data.getSurfaceType(x & 15, z & 15);
        SrtmElevationSampler.ElevationStatus status = data.getStatus(x & 15, z & 15);

        if (status != SrtmElevationSampler.ElevationStatus.FOUND_LAND && 
            status != SrtmElevationSampler.ElevationStatus.FOUND_OCEAN_FLOOR &&
            status != SrtmElevationSampler.ElevationStatus.FOUND_ELEVATION_SURFACE_UNKNOWN &&
            status != SrtmElevationSampler.ElevationStatus.WATER_CONFIRMED_NO_DEPTH) {
            Arrays.fill(states, Blocks.AIR.getDefaultState());
            return new VerticalBlockSample(minY, states);
        }

        int seaLevel = getSeaLevel();
        int clampedSurface = Math.min(Math.max(surfaceHeight, minY), maxY);

        for (int i = 0; i < size; i++) {
            int currentY = minY + i;
            if (status == SrtmElevationSampler.ElevationStatus.WATER_CONFIRMED_NO_DEPTH) {
                if (currentY <= seaLevel) {
                    states[i] = Blocks.WATER.getDefaultState();
                } else {
                    states[i] = Blocks.AIR.getDefaultState();
                }
            } else {
                if (currentY < clampedSurface - 3) {
                    states[i] = Blocks.STONE.getDefaultState();
                } else if (currentY >= clampedSurface - 3 && currentY < clampedSurface) {
                    if (status == SrtmElevationSampler.ElevationStatus.FOUND_LAND || 
                        status == SrtmElevationSampler.ElevationStatus.FOUND_OCEAN_FLOOR) {
                        states[i] = Blocks.DIRT.getDefaultState();
                    } else {
                        states[i] = Blocks.STONE.getDefaultState();
                    }
                } else if (currentY == clampedSurface) {
                    if (status == SrtmElevationSampler.ElevationStatus.FOUND_ELEVATION_SURFACE_UNKNOWN) {
                        states[i] = Blocks.STONE.getDefaultState();
                    } else {
                        boolean isWater = (surfaceType == WaterMaskProvider.SurfaceType.WATER);
                        states[i] = isWater ? Blocks.SAND.getDefaultState() : Blocks.GRASS_BLOCK.getDefaultState();
                    }
                } else if (currentY <= seaLevel && surfaceType == WaterMaskProvider.SurfaceType.WATER) {
                    states[i] = Blocks.WATER.getDefaultState();
                } else {
                    states[i] = Blocks.AIR.getDefaultState();
                }
            }
        }
        return new VerticalBlockSample(minY, states);
    }

    @Override
    public void appendDebugHudText(List<String> text, NoiseConfig noiseConfig, BlockPos pos) {
        text.add("Minecraft Earth Chunk Generator (1.21.4)");
    }
}
