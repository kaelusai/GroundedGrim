package ac.grim.grimac.utils.nmsutil;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import org.jetbrains.annotations.Nullable;

public final class CollisionBounds {
    public static final double MAX_COORDINATE = 2.0E9;
    public static final int MAX_COLLISION_CHUNKS = 4096;
    public static final int MAX_COLLISION_HEIGHT = 4096;
    public static final int MAX_COLLISION_BLOCKS = 1 << 20;

    private CollisionBounds() {
    }

    public record ScanBounds(
            int minBlockX, int maxBlockX,
            int minBlockY, int maxBlockY,
            int minBlockZ, int maxBlockZ,
            int minChunkX, int maxChunkX,
            int minChunkZ, int maxChunkZ,
            int minSection, int minYIterate, int maxYIterate
    ) {
    }

    public static boolean validCoordinate(double value) {
        // Leave room for floor, one-block padding and section rounding. Also rejects NaN and infinities.
        return Math.abs(value) <= MAX_COORDINATE;
    }

    public static boolean isValidBox(SimpleCollisionBox box) {
        return validCoordinate(box.minX) && validCoordinate(box.maxX)
                && validCoordinate(box.minY) && validCoordinate(box.maxY)
                && validCoordinate(box.minZ) && validCoordinate(box.maxZ)
                && box.minX <= box.maxX && box.minY <= box.maxY && box.minZ <= box.maxZ;
    }

    public static @Nullable ScanBounds resolve(GrimPlayer player, SimpleCollisionBox box, boolean padded) {
        if (!isValidBox(box)) {
            disconnectAndAbort(player, "Invalid movement collision query coordinates");
        }

        int minBlockX, maxBlockX, minBlockY, maxBlockY, minBlockZ, maxBlockZ;
        if (padded) {
            minBlockX = (int) Math.floor(box.minX - Collisions.COLLISION_EPSILON) - 1;
            maxBlockX = (int) Math.floor(box.maxX + Collisions.COLLISION_EPSILON) + 1;
            minBlockY = (int) Math.floor(box.minY - Collisions.COLLISION_EPSILON) - 1;
            maxBlockY = (int) Math.floor(box.maxY + Collisions.COLLISION_EPSILON) + 1;
            minBlockZ = (int) Math.floor(box.minZ - Collisions.COLLISION_EPSILON) - 1;
            maxBlockZ = (int) Math.floor(box.maxZ + Collisions.COLLISION_EPSILON) + 1;
        } else {
            minBlockX = (int) Math.floor(box.minX);
            maxBlockX = (int) Math.floor(box.maxX);
            minBlockY = (int) Math.floor(box.minY);
            maxBlockY = (int) Math.floor(box.maxY);
            minBlockZ = (int) Math.floor(box.minZ);
            maxBlockZ = (int) Math.floor(box.maxZ);
        }

        int minChunkX = minBlockX >> 4;
        int maxChunkX = maxBlockX >> 4;
        int minChunkZ = minBlockZ >> 4;
        int maxChunkZ = maxBlockZ >> 4;

        long width = (long) maxBlockX - minBlockX + 1;
        long depth = (long) maxBlockZ - minBlockZ + 1;
        long chunkCount = ((long) maxChunkX - minChunkX + 1) * ((long) maxChunkZ - minChunkZ + 1);
        if (width <= 0 || depth <= 0 || chunkCount > MAX_COLLISION_CHUNKS) {
            disconnectAndAbort(player, "Oversized movement collision query");
        }

        final int minSection = player.compensatedWorld.getMinHeight() >> 4;
        final int minBlock = minSection << 4;
        final int maxBlock = player.compensatedWorld.getMaxHeight() - 1;

        int minYIterate = Math.max(minBlock, minBlockY);
        int maxYIterate = Math.min(maxBlock, maxBlockY);

        if (minYIterate > maxYIterate) {
            return null;
        }

        long height = (long) maxYIterate - minYIterate + 1;
        if (height > MAX_COLLISION_HEIGHT) {
            disconnectAndAbort(player, "Oversized movement collision query height");
        }

        // Finite high-velocity moves (e.g. stacked explosions or TNT cannons) stay under the chunk and
        // height limits but can exceed the cell budget. Abort the tick safely without force-disconnecting.
        if (width * depth * height > MAX_COLLISION_BLOCKS) {
            throw new CollisionQueryAbortedException("Movement collision volume limit exceeded", false);
        }

        return new ScanBounds(minBlockX, maxBlockX, minBlockY, maxBlockY, minBlockZ, maxBlockZ,
                minChunkX, maxChunkX, minChunkZ, maxChunkZ, minSection, minYIterate, maxYIterate);
    }

    public static boolean isWithinLimits(GrimPlayer player, SimpleCollisionBox box, boolean padded) {
        if (!isValidBox(box)) return false;

        int minBlockX = padded ? (int) Math.floor(box.minX - Collisions.COLLISION_EPSILON) - 1 : (int) Math.floor(box.minX);
        int maxBlockX = padded ? (int) Math.floor(box.maxX + Collisions.COLLISION_EPSILON) + 1 : (int) Math.floor(box.maxX);
        int minBlockY = padded ? (int) Math.floor(box.minY - Collisions.COLLISION_EPSILON) - 1 : (int) Math.floor(box.minY);
        int maxBlockY = padded ? (int) Math.floor(box.maxY + Collisions.COLLISION_EPSILON) + 1 : (int) Math.floor(box.maxY);
        int minBlockZ = padded ? (int) Math.floor(box.minZ - Collisions.COLLISION_EPSILON) - 1 : (int) Math.floor(box.minZ);
        int maxBlockZ = padded ? (int) Math.floor(box.maxZ + Collisions.COLLISION_EPSILON) + 1 : (int) Math.floor(box.maxZ);

        long width = (long) maxBlockX - minBlockX + 1;
        long depth = (long) maxBlockZ - minBlockZ + 1;
        long chunkCount = ((long) (maxBlockX >> 4) - (minBlockX >> 4) + 1) * ((long) (maxBlockZ >> 4) - (minBlockZ >> 4) + 1);
        if (width <= 0 || depth <= 0 || chunkCount > MAX_COLLISION_CHUNKS) return false;

        int minSection = player.compensatedWorld.getMinHeight() >> 4;
        int minYIterate = Math.max(minSection << 4, minBlockY);
        int maxYIterate = Math.min(player.compensatedWorld.getMaxHeight() - 1, maxBlockY);
        if (minYIterate > maxYIterate) return true;

        long height = (long) maxYIterate - minYIterate + 1;
        return height <= MAX_COLLISION_HEIGHT && width * depth * height <= MAX_COLLISION_BLOCKS;
    }

    private static void disconnectAndAbort(GrimPlayer player, String reason) {
        if (player != null) {
            try {
                player.timedOut();
            } catch (RuntimeException failure) {
                if (player.user != null) {
                    try {
                        player.user.closeConnection();
                    } catch (RuntimeException closeFailure) {
                        failure.addSuppressed(closeFailure);
                    }
                }
                throw failure;
            }
        }
        throw new CollisionQueryAbortedException(reason, true);
    }
}
