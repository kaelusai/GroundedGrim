package ac.grim.grimac.checks.impl.movement;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.nmsutil.CollisionBounds;
import ac.grim.grimac.utils.nmsutil.Collisions;
import ac.grim.grimac.utils.nmsutil.GetBoundingBox;
import ac.grim.grimac.utils.nmsutil.Materials;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateType;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

public final class StallDescentEngine {
    private static final double MIN_STEP_EPS = 0.01;
    private static final double SIDE_CLIP_SHRINK = 0.02;

    public enum DescentStatus {
        FOUND,
        GROUNDED,
        FLOOR_PENETRATION,
        DEEP_CLIP,
        NO_CHUNKS,
        NO_DROP
    }

    public record DescentRequest(double maxDrop, boolean requireLanding, boolean allowVoidDescent) {}

    public record DescentResult(@Nullable Vector3d destination, boolean hitGround,
                                boolean safeFluidOrStuckLanding, DescentStatus status) {
        public static DescentResult none(DescentStatus status) {
            return new DescentResult(null, false, false, status);
        }
    }

    public record ScheduleRequest(Vector3d startPos, DescentResult result, int expectedWorldEpoch,
                                  FallDistancePolicy policy, @Nullable Runnable onFallDistanceReset,
                                  @Nullable Runnable onFloorAborted, @Nullable Vector3d alternateServerStart) {
        public ScheduleRequest(Vector3d startPos, DescentResult result, int expectedWorldEpoch,
                               FallDistancePolicy policy, @Nullable Runnable onFallDistanceReset,
                               @Nullable Runnable onFloorAborted) {
            this(startPos, result, expectedWorldEpoch, policy, onFallDistanceReset, onFloorAborted, null);
        }
    }

    private record HazardStop(double targetY, boolean safeFluidOrStuck) {}

    private StallDescentEngine() {
    }

    public static boolean hasGroundSupport(GrimPlayer player) {
        return hasGroundSupportAt(player, player.x, player.y, player.z);
    }

    public static boolean hasGroundSupportAt(GrimPlayer player, double x, double y, double z) {
        return hasBoxGroundSupport(player, GetBoundingBox.getPlayerBoundingBox(player, x, y, z));
    }

    public static boolean hasBoxGroundSupport(GrimPlayer player, SimpleCollisionBox box) {
        if (!hasAcknowledgedChunks(player, box)) return false;

        List<SimpleCollisionBox> collisions = new ArrayList<>();
        Collisions.getCollisionBoxes(player, box.copy().expandToCoordinate(0, -0.03, 0), collisions, false);
        if (collisions.stream().anyMatch(obstacle -> obstacle.collideY(box, -0.03) > -0.03)) {
            return true;
        }
        SimpleCollisionBox entitySupport = box.copy().expandToCoordinate(0, -0.05, 0).expand(0.03, 0, 0.03);
        return player.compensatedWorld.isNearHardEntity(entitySupport);
    }

    public static boolean isInStuckBlock(GrimPlayer player) {
        return StallExemptions.isInStuckBlock(player);
    }

    public static boolean isBoxInFluid(GrimPlayer player, SimpleCollisionBox box, boolean lava) {
        return lava ? StallExemptions.isBoxInLava(player, box) : StallExemptions.isBoxInWater(player, box);
    }

    public static boolean isOnClimbableVerified(GrimPlayer player) {
        return StallExemptions.isOnClimbableVerified(player);
    }

    public static double maxDrop(long elapsedMs, double gravity) {
        if (elapsedMs <= 0L || gravity <= 0.0) return 0.0;
        double drop = 0.0;
        double velocityY = 0.0;
        int ticks = (int) Math.min(elapsedMs / 50L, 200L);
        for (int i = 0; i < ticks; i++) {
            velocityY = (velocityY - gravity) * 0.98;
            drop -= velocityY;
        }
        return Math.min(drop, 256.0);
    }

    public static boolean hasAcknowledgedChunks(GrimPlayer player, SimpleCollisionBox box) {
        if (!CollisionBounds.isWithinLimits(player, box, true)) {
            return false;
        }
        int minChunkX = (int) Math.floor(box.minX - SimpleCollisionBox.COLLISION_EPSILON) >> 4;
        int maxChunkX = (int) Math.floor(box.maxX + SimpleCollisionBox.COLLISION_EPSILON) >> 4;
        int minChunkZ = (int) Math.floor(box.minZ - SimpleCollisionBox.COLLISION_EPSILON) >> 4;
        int maxChunkZ = (int) Math.floor(box.maxZ + SimpleCollisionBox.COLLISION_EPSILON) >> 4;
        int lastTx = player.lastTransactionReceived.get();
        for (int x = minChunkX; x <= maxChunkX; x++) {
            for (int z = minChunkZ; z <= maxChunkZ; z++) {
                Column column = player.compensatedWorld.getChunk(x, z);
                if (column == null || column.transaction() >= lastTx) return false;
            }
        }
        return true;
    }

    public static @Nullable Vector3d findLanding(GrimPlayer player, double maxDrop) {
        DescentResult result = findDescent(player, new Vector3d(player.x, player.y, player.z),
                new DescentRequest(maxDrop, true, false));
        return result.destination();
    }

    public static DescentResult findDescent(GrimPlayer player, Vector3d startPos, DescentRequest request) {
        double minHeight = player.compensatedWorld.getMinHeight();
        double minY = request.allowVoidDescent() ? minHeight - 64.0 : minHeight;
        SimpleCollisionBox box = GetBoundingBox.getPlayerBoundingBox(player, startPos.x, startPos.y, startPos.z);

        double maxSnapshotDrop = maxVerifiedSnapshotDrop(box);
        double effectiveDrop = Math.min(Math.min(request.maxDrop(), startPos.y - minY), maxSnapshotDrop);
        if (!Double.isFinite(effectiveDrop) || effectiveDrop <= MIN_STEP_EPS) {
            return DescentResult.none(DescentStatus.NO_DROP);
        }

        SimpleCollisionBox sweep = box.copy().expandToCoordinate(0, -effectiveDrop, 0);
        if (!hasAcknowledgedChunks(player, sweep)) {
            return DescentResult.none(DescentStatus.NO_CHUNKS);
        }

        List<SimpleCollisionBox> collisions = new ArrayList<>();
        Collisions.getCollisionBoxes(player, sweep, collisions, false);
        DescentRequest effectiveRequest = new DescentRequest(effectiveDrop, request.requireLanding(), request.allowVoidDescent());
        return resolveDescent(player, startPos, box, collisions, effectiveRequest);
    }

    private static double maxVerifiedSnapshotDrop(SimpleCollisionBox box) {
        int minX = (int) Math.floor(box.minX - SimpleCollisionBox.COLLISION_EPSILON);
        int maxX = (int) Math.floor(box.maxX + SimpleCollisionBox.COLLISION_EPSILON);
        int minZ = (int) Math.floor(box.minZ - SimpleCollisionBox.COLLISION_EPSILON);
        int maxZ = (int) Math.floor(box.maxZ + SimpleCollisionBox.COLLISION_EPSILON);
        int footprint = Math.max(1, (maxX - minX + 1) * (maxZ - minZ + 1));
        int headAndFloorLayers = Math.max(1, (int) Math.ceil(box.maxY - box.minY) + 3);
        return Math.max(0, (StallBlockSnapshot.MAX_SNAPSHOT_BLOCKS / footprint) - headAndFloorLayers);
    }

    private static DescentResult resolveDescent(GrimPlayer player, Vector3d startPos, SimpleCollisionBox box,
                                                List<SimpleCollisionBox> collisions, DescentRequest request) {
        double maxDrop = request.maxDrop();
        SimpleCollisionBox shrunk = shrinkHorizontal(box);
        boolean sideClip = false;
        for (SimpleCollisionBox obstacle : collisions) {
            if (!obstacle.isIntersected(box)) continue;
            boolean coreFloorHit = obstacle.maxY > box.minY && obstacle.maxY <= box.minY + 0.5
                    && (shrunk == null || obstacle.isIntersected(shrunk));
            if (coreFloorHit) {
                return DescentResult.none(DescentStatus.FLOOR_PENETRATION);
            }
            sideClip = true;
        }

        SimpleCollisionBox testBox = sideClip ? shrunk : box;
        if (sideClip && (testBox == null || collisions.stream().anyMatch(obstacle -> obstacle.isIntersected(testBox)))) {
            return DescentResult.none(DescentStatus.DEEP_CLIP);
        }

        double movementY = -maxDrop;
        for (SimpleCollisionBox obstacle : collisions) {
            if (sideClip && obstacle.isIntersected(box)) continue;
            movementY = obstacle.collideY(testBox, movementY);
        }

        boolean hitSolid = movementY > -maxDrop + 1e-7;
        double solidTargetY = startPos.y + movementY;

        HazardStop hazard = findFirstFluidOrStuckStop(player, box, startPos.y, solidTargetY);
        boolean stoppedAtHazard = hazard != null && hazard.targetY() > solidTargetY && hazard.targetY() <= startPos.y - MIN_STEP_EPS;

        double finalY = stoppedAtHazard ? hazard.targetY() : solidTargetY;
        boolean safeLanding = (stoppedAtHazard && hazard.safeFluidOrStuck()) || StallExemptions.isSlowFalling(player);
        boolean hitGround = hitSolid && !stoppedAtHazard;

        if (!hitSolid && !stoppedAtHazard && (request.requireLanding()
                || (!request.allowVoidDescent() && finalY < player.compensatedWorld.getMinHeight() + 1.0))) {
            return DescentResult.none(DescentStatus.NO_DROP);
        }
        if (startPos.y - finalY < MIN_STEP_EPS) {
            return DescentResult.none(DescentStatus.GROUNDED);
        }

        SimpleCollisionBox landingBox = box.copy().offset(0, finalY - startPos.y, 0);
        if (collisions.stream().anyMatch(obstacle -> obstacle.isIntersected(landingBox))) {
            return DescentResult.none(DescentStatus.DEEP_CLIP);
        }
        if (!safeLanding && hitGround && StallExemptions.isBoxInWater(player, landingBox)) {
            safeLanding = true;
        }
        return new DescentResult(new Vector3d(startPos.x, finalY, startPos.z), hitGround, safeLanding, DescentStatus.FOUND);
    }

    private static @Nullable SimpleCollisionBox shrinkHorizontal(SimpleCollisionBox box) {
        SimpleCollisionBox shrunk = new SimpleCollisionBox(
                box.minX + SIDE_CLIP_SHRINK, box.minY, box.minZ + SIDE_CLIP_SHRINK,
                box.maxX - SIDE_CLIP_SHRINK, box.maxY, box.maxZ - SIDE_CLIP_SHRINK);
        return shrunk.minX < shrunk.maxX && shrunk.minZ < shrunk.maxZ ? shrunk : null;
    }

    private static @Nullable HazardStop findFirstFluidOrStuckStop(GrimPlayer player, SimpleCollisionBox box,
                                                                  double startY, double solidTargetY) {
        int minX = (int) Math.floor(box.minX - SimpleCollisionBox.COLLISION_EPSILON);
        int maxX = (int) Math.floor(box.maxX + SimpleCollisionBox.COLLISION_EPSILON);
        int minZ = (int) Math.floor(box.minZ - SimpleCollisionBox.COLLISION_EPSILON);
        int maxZ = (int) Math.floor(box.maxZ + SimpleCollisionBox.COLLISION_EPSILON);

        int topY = Math.min(player.compensatedWorld.getMaxHeight() - 1,
                (int) Math.floor(startY - SimpleCollisionBox.COLLISION_EPSILON));
        int bottomY = Math.max(player.compensatedWorld.getMinHeight(),
                (int) Math.floor(solidTargetY - SimpleCollisionBox.COLLISION_EPSILON));
        if (topY < bottomY) return null;

        for (int y = topY; y >= bottomY; y--) {
            HazardStop bestInLayer = null;
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    WrappedBlockState state = player.compensatedWorld.getBlock(x, y, z);
                    if (state == null) continue;
                    HazardStop stop = classifyHazardLayer(player, state, y, startY);
                    if (stop != null && (bestInLayer == null || stop.targetY() > bestInLayer.targetY())) {
                        bestInLayer = stop;
                    }
                }
            }
            if (bestInLayer != null) return bestInLayer;
        }
        return null;
    }

    private static @Nullable HazardStop classifyHazardLayer(GrimPlayer player, WrappedBlockState state,
                                                            int blockY, double startY) {
        StateType type = state.getType();
        if (type == StateTypes.LAVA) {
            return startY > blockY + 1.1
                    ? new HazardStop(blockY + 1.01, false)
                    : new HazardStop(Math.min(startY - 0.05, blockY + 0.5), true);
        }
        if (type == StateTypes.COBWEB || type == StateTypes.POWDER_SNOW || type == StateTypes.SWEET_BERRY_BUSH) {
            return new HazardStop(Math.min(startY - 0.05, blockY + 0.5), true);
        }
        if (Materials.isWater(player.getClientVersion(), state)) {
            return new HazardStop(Math.min(startY - 0.05, blockY + 0.1), true);
        }
        return null;
    }

    public static @Nullable Double findLandingY(SimpleCollisionBox box, double maxDrop, List<SimpleCollisionBox> collisions) {
        return findLandingY(box, maxDrop, collisions, true);
    }

    public static @Nullable Double findLandingY(SimpleCollisionBox box, double maxDrop,
                                                List<SimpleCollisionBox> collisions, boolean requireLanding) {
        SimpleCollisionBox shrunk = shrinkHorizontal(box);
        boolean sideClip = false;
        for (SimpleCollisionBox obstacle : collisions) {
            if (!obstacle.isIntersected(box)) continue;
            boolean coreFloorHit = obstacle.maxY > box.minY && obstacle.maxY <= box.minY + 0.5
                    && (shrunk == null || obstacle.isIntersected(shrunk));
            if (coreFloorHit) return null;
            sideClip = true;
        }
        SimpleCollisionBox testBox = sideClip ? shrunk : box;
        if (sideClip && (testBox == null || collisions.stream().anyMatch(obstacle -> obstacle.isIntersected(testBox)))) {
            return null;
        }
        double movementY = -maxDrop;
        for (SimpleCollisionBox obstacle : collisions) {
            if (sideClip && obstacle.isIntersected(box)) continue;
            movementY = obstacle.collideY(testBox, movementY);
        }
        if ((requireLanding && movementY <= -maxDrop) || movementY >= -MIN_STEP_EPS) return null;
        SimpleCollisionBox landing = box.copy().offset(0, movementY, 0);
        if (collisions.stream().anyMatch(obstacle -> obstacle.isIntersected(landing))) return null;
        return landing.minY;
    }

    public static @Nullable StallDescentTicket scheduleDescent(GrimPlayer player, ScheduleRequest request,
                                                               IntSupplier currentWorldEpoch, BooleanSupplier atomicGate) {
        return StallDescentScheduler.schedule(player, request, currentWorldEpoch, atomicGate);
    }
}
