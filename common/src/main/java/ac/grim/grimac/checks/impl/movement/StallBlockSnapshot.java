package ac.grim.grimac.checks.impl.movement;

import ac.grim.grimac.platform.api.player.BlockTranslator;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.api.world.PlatformChunk;
import ac.grim.grimac.platform.api.world.PlatformWorld;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.collisions.CollisionData;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.latency.CompensatedWorld;
import ac.grim.grimac.utils.nmsutil.Materials;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateType;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3d;

public final class StallBlockSnapshot {
    static final int MAX_SNAPSHOT_BLOCKS = 512;

    public enum MatchResult {
        MATCH,
        SHAFT_BLOCKED,
        FLOOR_CHANGED,
        CHUNK_UNAVAILABLE
    }

    private record Bounds(int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        int sizeZ() {
            return maxZ - minZ + 1;
        }

        int sizeY() {
            return maxY - minY + 1;
        }
    }

    private record Slice(int startX, int endX, int startZ, int endZ) {}

    private final Bounds bounds;
    private final int destFloorY;
    private final boolean hitGround;
    private final boolean safeFluidOrStuckLanding;
    private final boolean oversized;
    private final int[] expectedIds;

    private StallBlockSnapshot(Bounds bounds, int destFloorY, boolean hitGround,
                               boolean safeFluidOrStuckLanding, boolean oversized, int[] expectedIds) {
        this.bounds = bounds;
        this.destFloorY = destFloorY;
        this.hitGround = hitGround;
        this.safeFluidOrStuckLanding = safeFluidOrStuckLanding;
        this.oversized = oversized;
        this.expectedIds = expectedIds;
    }

    public static StallBlockSnapshot capture(GrimPlayer player, SimpleCollisionBox startBox,
                                             Vector3d destination, boolean hitGround) {
        return capture(player, startBox, destination, hitGround, false);
    }

    public static StallBlockSnapshot capture(GrimPlayer player, SimpleCollisionBox startBox,
                                             Vector3d destination, boolean hitGround,
                                             boolean safeFluidOrStuckLanding) {
        int minX = (int) Math.floor(startBox.minX - SimpleCollisionBox.COLLISION_EPSILON);
        int maxX = (int) Math.floor(startBox.maxX + SimpleCollisionBox.COLLISION_EPSILON);
        int minZ = (int) Math.floor(startBox.minZ - SimpleCollisionBox.COLLISION_EPSILON);
        int maxZ = (int) Math.floor(startBox.maxZ + SimpleCollisionBox.COLLISION_EPSILON);

        int worldMinY = player.compensatedWorld.getMinHeight();
        int worldMaxY = player.compensatedWorld.getMaxHeight() - 1;
        int destFloorY = (int) Math.floor(destination.y - SimpleCollisionBox.COLLISION_EPSILON);

        // Always include destFloorY - 1 so 1.5-block fences/walls placed below mid-air destinations are detected.
        int minY = Math.max(worldMinY, destFloorY - 1);
        int maxY = Math.min(worldMaxY, (int) Math.floor(startBox.maxY + SimpleCollisionBox.COLLISION_EPSILON));
        if (minY > maxY || minX > maxX || minZ > maxZ) {
            return new StallBlockSnapshot(new Bounds(minX, maxX, minY, maxY, minZ, maxZ),
                    destFloorY, hitGround, safeFluidOrStuckLanding, false, new int[0]);
        }

        int footprint = (maxX - minX + 1) * (maxZ - minZ + 1);
        int sizeY = maxY - minY + 1;
        if (footprint > MAX_SNAPSHOT_BLOCKS || (long) footprint * sizeY > MAX_SNAPSHOT_BLOCKS) {
            return new StallBlockSnapshot(new Bounds(minX, maxX, minY, maxY, minZ, maxZ),
                    destFloorY, hitGround, safeFluidOrStuckLanding, true, new int[0]);
        }

        int[] ids = new int[footprint * sizeY];
        int idx = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int y = minY; y <= maxY; y++) {
                    WrappedBlockState block = player.compensatedWorld.getBlock(x, y, z);
                    ids[idx++] = block == null ? 0 : block.getGlobalId();
                }
            }
        }
        return new StallBlockSnapshot(new Bounds(minX, maxX, minY, maxY, minZ, maxZ),
                destFloorY, hitGround, safeFluidOrStuckLanding, false, ids);
    }

    public MatchResult verify(PlatformWorld world, PlatformPlayer platformPlayer) {
        if (oversized) return MatchResult.SHAFT_BLOCKED;
        if (expectedIds.length == 0) return MatchResult.MATCH;

        BlockTranslator translator = platformPlayer.getBlockTranslator();
        int minChunkX = bounds.minX() >> 4;
        int maxChunkX = bounds.maxX() >> 4;
        int minChunkZ = bounds.minZ() >> 4;
        int maxChunkZ = bounds.maxZ() >> 4;

        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            int chunkMinX = Math.max(bounds.minX(), cx << 4);
            int chunkMaxX = Math.min(bounds.maxX(), (cx << 4) | 15);
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                if (!world.isOwnedByCurrentRegion(cx, cz) || !world.isChunkLoaded(cx, cz)) {
                    return MatchResult.CHUNK_UNAVAILABLE;
                }
                PlatformChunk chunk = world.getChunkAt(cx, cz);
                Slice slice = new Slice(chunkMinX, chunkMaxX,
                        Math.max(bounds.minZ(), cz << 4), Math.min(bounds.maxZ(), (cz << 4) | 15));
                MatchResult result = verifyChunkSlice(world, chunk, translator, slice);
                if (result != MatchResult.MATCH) return result;
            }
        }
        return MatchResult.MATCH;
    }

    private MatchResult verifyChunkSlice(PlatformWorld world, PlatformChunk chunk,
                                         BlockTranslator translator, Slice slice) {
        int sizeZ = bounds.sizeZ();
        int sizeY = bounds.sizeY();
        boolean protectLandingHazard = hitGround || safeFluidOrStuckLanding;
        int landingCheckMaxY = safeFluidOrStuckLanding ? destFloorY + 1 : destFloorY;
        for (int x = slice.startX(); x <= slice.endX(); x++) {
            int xBase = (x - bounds.minX()) * sizeZ;
            for (int z = slice.startZ(); z <= slice.endZ(); z++) {
                int colBase = (xBase + (z - bounds.minZ())) * sizeY;
                for (int y = bounds.minY(); y <= bounds.maxY(); y++) {
                    int actualId;
                    if (chunk != null) {
                        int rawId = chunk.getBlockID(x & 15, y, z & 15);
                        actualId = translator != null ? translator.translate(rawId) : rawId;
                    } else {
                        WrappedBlockState state = world.getBlockAt(x, y, z);
                        if (state == null) return MatchResult.CHUNK_UNAVAILABLE;
                        actualId = state.getGlobalId();
                    }

                    int expectedId = expectedIds[colBase + (y - bounds.minY())];
                    if (actualId == expectedId) continue;

                    if (y <= landingCheckMaxY) {
                        if ((protectLandingHazard && isShaftHazard(expectedId)) || isShaftHazard(actualId)) {
                            return MatchResult.FLOOR_CHANGED;
                        }
                    } else if (isShaftHazard(actualId)) {
                        return MatchResult.SHAFT_BLOCKED;
                    }
                }
            }
        }
        return MatchResult.MATCH;
    }

    // Pure static StateType check for entity/region thread, never reads GrimPlayer or Netty maps.
    static boolean isShaftHazard(int translatedGlobalId) {
        if (translatedGlobalId == 0) return false;
        WrappedBlockState state = WrappedBlockState.getByGlobalId(CompensatedWorld.blockVersion, translatedGlobalId);
        if (state == null) return true;
        StateType type = state.getType();
        if (type.isAir()) return false;
        if (type == StateTypes.WATER || type == StateTypes.LAVA
                || type == StateTypes.COBWEB || type == StateTypes.POWDER_SNOW
                || type == StateTypes.SWEET_BERRY_BUSH
                || Materials.isWater(CompensatedWorld.blockVersion, state)) {
            return true;
        }
        return CollisionData.getData(type) != CollisionData.NO_COLLISION;
    }

    public boolean isOversized() {
        return oversized;
    }

    public int blockCount() {
        return expectedIds.length;
    }

    public int minY() {
        return bounds.minY();
    }

    public int maxY() {
        return bounds.maxY();
    }
}
