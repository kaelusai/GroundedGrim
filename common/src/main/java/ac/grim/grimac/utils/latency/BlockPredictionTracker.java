package ac.grim.grimac.utils.latency;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.checks.impl.prediction.Phase;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.collisions.CollisionData;
import ac.grim.grimac.utils.collisions.datatypes.CollisionBox;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.BlockPrediction;
import ac.grim.grimac.utils.data.BlockTraversalState;
import ac.grim.grimac.utils.nmsutil.GetBoundingBox;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

final class BlockPredictionTracker {
    private static final int MAX_PENDING_PREDICTIONS = 128;
    private static final int MAX_RECENT_SERVER_CHANGES = 64;
    private static final int RECENT_SERVER_CHANGE_TTL_TICKS = 2;
    private static final double MAX_SWEEP_DISTANCE_SQ = 100.0;

    private final GrimPlayer player;
    private final CompensatedWorld world;
    private final LegacyBlockPredictionTracker legacyTracker;
    private final Long2ObjectOpenHashMap<BlockPrediction> originalServerBlocks = new Long2ObjectOpenHashMap<>();
    private @NotNull List<@NotNull Vector3i> currentlyChangedBlocks = new LinkedList<>();
    // Multiple batches may share a sequence when BadPacketsH is disabled.
    private final Int2ObjectLinkedOpenHashMap<List<List<Vector3i>>> serverPendingPredictions = new Int2ObjectLinkedOpenHashMap<>();
    private final AtomicBoolean hasPendingPredictions = new AtomicBoolean(false);
    private final Long2IntOpenHashMap recentServerBlockChanges = new Long2IntOpenHashMap();
    private boolean isCurrentlyPredicting = false;
    private boolean hasDeferredConfirmation = false;
    private int deferredConfirmedSequence = 0;
    private int movementTickCounter = 0;

    BlockPredictionTracker(@NotNull GrimPlayer player, @NotNull CompensatedWorld world) {
        this.player = player;
        this.world = world;
        this.legacyTracker = new LegacyBlockPredictionTracker(player, world, this);
    }

    boolean isPredicting() {
        return isCurrentlyPredicting || legacyTracker.isPredicting();
    }

    void startPredicting() {
        if (player.getClientVersion().isOlderThanOrEquals(ClientVersion.V_1_18_2)) {
            legacyTracker.startPredicting();
            return;
        }
        this.isCurrentlyPredicting = true;
    }

    void stopPredicting(PacketWrapper<?> wrapper) {
        if (player.getClientVersion().isOlderThanOrEquals(ClientVersion.V_1_18_2)) {
            legacyTracker.stopPredicting();
            return;
        }
        this.isCurrentlyPredicting = false;

        if (this.currentlyChangedBlocks.isEmpty()) return;

        List<Vector3i> toApplyBlocks = this.currentlyChangedBlocks;
        this.currentlyChangedBlocks = new LinkedList<>();

        if (PacketEvents.getAPI().getServerManager().getVersion().isNewerThanOrEquals(ServerVersion.V_1_19)) {
            int confirmationId = extractSequence(wrapper);
            if (hasDeferredConfirmation && confirmationId <= deferredConfirmedSequence) {
                revertPredictions(toApplyBlocks);
                return;
            }

            serverPendingPredictions.computeIfAbsent(confirmationId, k -> new ArrayList<>(1)).add(toApplyBlocks);
            hasPendingPredictions.set(true);
            trimPendingPredictions();
        } else {
            // ViaVersion confirms on the main server thread for pre-1.19 servers.
            GrimAPI.INSTANCE.getScheduler().getGlobalRegionScheduler().run(GrimAPI.INSTANCE.getGrimPlugin(), () ->
                    player.runSafely(() -> applyBlockChanges(toApplyBlocks)));
        }
    }

    void clearDeferredConfirmationIfQueueEmpty() {
        if (player.placeUseItemPackets == null || player.placeUseItemPackets.isEmpty()) {
            hasDeferredConfirmation = false;
        }
    }

    void handlePredictionConfirmation(int prediction) {
        if (player.getClientVersion().isOlderThanOrEquals(ClientVersion.V_1_18_2)) return;
        boolean hasQueuedPlaces = player.placeUseItemPackets != null && !player.placeUseItemPackets.isEmpty();
        if (!hasPendingPredictions.get() && !hasQueuedPlaces) return;

        player.sendTransaction();
        player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> {
            if (player.placeUseItemPackets != null && !player.placeUseItemPackets.isEmpty()) {
                deferredConfirmedSequence = hasDeferredConfirmation
                        ? Math.max(deferredConfirmedSequence, prediction)
                        : prediction;
                hasDeferredConfirmation = true;
            }

            for (Iterator<Int2ObjectMap.Entry<List<List<Vector3i>>>> it = serverPendingPredictions.int2ObjectEntrySet().iterator(); it.hasNext(); ) {
                Int2ObjectMap.Entry<List<List<Vector3i>>> entry = it.next();
                if (entry.getIntKey() <= prediction) {
                    for (List<Vector3i> batch : entry.getValue()) {
                        revertPredictions(batch);
                    }
                    it.remove();
                }
            }
            hasPendingPredictions.set(!serverPendingPredictions.isEmpty());
        });
    }

    void handleBlockBreakPrediction(@NotNull WrapperPlayClientPlayerDigging digging) {
        legacyTracker.handleBlockBreakPrediction(digging);
    }

    void handleBlockBreakAck(@NotNull Vector3i blockPos, int blockState, DiggingAction action, boolean accepted) {
        legacyTracker.handleBlockBreakAck(blockPos, blockState, action, accepted);
    }

    boolean isGhostSupport(@NotNull Vector3i pos) {
        BlockPrediction prediction = originalServerBlocks.get(pos.getSerializedPosition());
        if (prediction == null) return false;
        return WrappedBlockState.getByGlobalId(CompensatedWorld.blockVersion, prediction.getOriginalBlockId()).getType().isAir();
    }

    boolean beforeBlockUpdate(@NotNull Vector3i pos, int newBlockId) {
        long key = pos.getSerializedPosition();
        BlockPrediction prediction = originalServerBlocks.get(key);

        if (isCurrentlyPredicting) {
            if (prediction == null) {
                int currentBlockId = world.getBlock(pos).getGlobalId();
                BlockPrediction created = new BlockPrediction(pos, currentlyChangedBlocks, currentBlockId, player.x, player.y, player.z);
                if (currentBlockId != newBlockId) {
                    created.setEverDifferedFromOriginal(true);
                }
                originalServerBlocks.put(key, created);
            } else {
                prediction.setForBlockUpdate(currentlyChangedBlocks);
                if (prediction.getOriginalBlockId() != newBlockId) {
                    prediction.setEverDifferedFromOriginal(true);
                }
            }
            currentlyChangedBlocks.add(pos);
            return false;
        }

        if (prediction != null) {
            prediction.setOriginalBlockId(newBlockId);
            return true;
        }

        legacyTracker.recordPrediction(pos, newBlockId, movementTickCounter);
        return false;
    }

    void recordServerBlockChange(@NotNull Vector3i pos) {
        if (recentServerBlockChanges.size() >= MAX_RECENT_SERVER_CHANGES) {
            recentServerBlockChanges.clear();
        }
        recentServerBlockChanges.put(pos.getSerializedPosition(), movementTickCounter);
    }

    boolean wasRecentlyChangedByServer(int x, int y, int z) {
        if (recentServerBlockChanges.isEmpty()) return false;
        long key = new Vector3i(x, y, z).getSerializedPosition();
        if (!recentServerBlockChanges.containsKey(key)) return false;
        return movementTickCounter - recentServerBlockChanges.get(key) <= RECENT_SERVER_CHANGE_TTL_TICKS;
    }

    void afterServerBlockUpdate(@NotNull Vector3i pos, int serverBlockId) {
        if (isCurrentlyPredicting) return;
        legacyTracker.afterServerBlockUpdate(pos, serverBlockId, movementTickCounter);
    }

    void onMovementTick() {
        movementTickCounter++;
        expireRecentServerChanges();
        clearDeferredConfirmationIfQueueEmpty();

        if (player.boundingBox == null) return;

        SimpleCollisionBox currBB = player.boundingBox;
        SimpleCollisionBox prevBB = buildPreviousTickBox(currBB);

        if (!originalServerBlocks.isEmpty()) {
            for (BlockPrediction prediction : originalServerBlocks.values()) {
                if (prediction.getTraversal().isCrossedThrough()) continue;
                Vector3i pos = prediction.getBlockPosition();
                if (pos == null || !maySweepBlock(prevBB, currBB, pos)) continue;
                List<SimpleCollisionBox> boxes = collisionBoxesFor(pos, prediction.getOriginalBlockId());
                prediction.getTraversal().step(prevBB, currBB, boxes);
            }
        }

        legacyTracker.onMovementTick(prevBB, currBB, movementTickCounter);
    }

    void clear() {
        originalServerBlocks.clear();
        currentlyChangedBlocks = new LinkedList<>();
        serverPendingPredictions.clear();
        hasPendingPredictions.set(false);
        recentServerBlockChanges.clear();
        legacyTracker.clear();
        isCurrentlyPredicting = false;
        hasDeferredConfirmation = false;
        deferredConfirmedSequence = 0;
    }

    void applyRevertedBlockCheck(@NotNull Vector3i blockPos, int originalBlockId,
                                 double playerX, double playerY, double playerZ,
                                 BlockTraversalState traversal, boolean clientSelfTeleports) {
        WrappedBlockState state = WrappedBlockState.getByGlobalId(CompensatedWorld.blockVersion, originalBlockId);

        boolean stuck = clientSelfTeleports
                ? isStuckInRevertedBlock(blockPos, state)
                : isCollidingWithState(blockPos, state);
        boolean crossed = !stuck
                && traversal != null
                && traversal.isCrossedThrough()
                && traversal.isBlockedBy(collisionBoxesFor(blockPos, state));
        if (!stuck && !crossed) return;

        SetbackTeleportUtil setback = player.getSetbackTeleportUtil();
        if (clientSelfTeleports && stuck) {
            player.lastX = player.x;
            player.lastY = player.y;
            player.lastZ = player.z;
            player.x = playerX;
            player.y = playerY;
            player.z = playerZ;
            player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, player.x, player.y, player.z);

            Phase phase = player.checkManager != null ? player.checkManager.get(Phase.class) : null;
            if (phase != null) {
                phase.resetOldBB(player.boundingBox);
            }
            if (setback != null) {
                setback.revertSafePositionIfInsideBlock(blockPos, state, playerX, playerY, playerZ);
            }
            return;
        }

        if (setback != null && setback.executeBlockRevertResync(playerX, playerY, playerZ)) {
            Phase phase = player.checkManager != null ? player.checkManager.get(Phase.class) : null;
            if (phase != null) {
                phase.clearTraversalState();
            }
        }
    }

    boolean isCollidingWithState(@NotNull Vector3i pos, @NotNull WrappedBlockState state) {
        if (player.boundingBox == null) return false;
        final double lastY = player.lastY;
        player.lastY = player.y;
        try {
            return CollisionData.getData(state.getType())
                    .getMovementCollisionBox(player, player.getClientVersion(), state, pos.getX(), pos.getY(), pos.getZ())
                    .isIntersected(player.boundingBox);
        } finally {
            player.lastY = lastY;
        }
    }

    List<SimpleCollisionBox> collisionBoxesFor(@NotNull Vector3i pos, int blockId) {
        return collisionBoxesFor(pos, WrappedBlockState.getByGlobalId(CompensatedWorld.blockVersion, blockId));
    }

    List<SimpleCollisionBox> collisionBoxesFor(@NotNull Vector3i pos, @NotNull WrappedBlockState state) {
        final double lastY = player.lastY;
        player.lastY = player.y;
        CollisionBox box;
        try {
            box = CollisionData.getData(state.getType())
                    .getMovementCollisionBox(player, player.getClientVersion(), state, pos.getX(), pos.getY(), pos.getZ());
        } finally {
            player.lastY = lastY;
        }
        if (box.isNull()) return List.of();
        List<SimpleCollisionBox> parts = new ArrayList<>(2);
        box.downCast(parts);
        return parts;
    }

    boolean hasSameCollision(@NotNull Vector3i pos, int blockIdA, int blockIdB) {
        if (blockIdA == blockIdB) return true;
        List<SimpleCollisionBox> boxesA = collisionBoxesFor(pos, blockIdA);
        List<SimpleCollisionBox> boxesB = collisionBoxesFor(pos, blockIdB);
        if (boxesA.size() != boxesB.size()) return false;
        for (int i = 0; i < boxesA.size(); i++) {
            SimpleCollisionBox a = boxesA.get(i);
            SimpleCollisionBox b = boxesB.get(i);
            if (Math.abs(a.minX - b.minX) > 1e-6 || Math.abs(a.minY - b.minY) > 1e-6
                    || Math.abs(a.minZ - b.minZ) > 1e-6 || Math.abs(a.maxX - b.maxX) > 1e-6
                    || Math.abs(a.maxY - b.maxY) > 1e-6 || Math.abs(a.maxZ - b.maxZ) > 1e-6) {
                return false;
            }
        }
        return true;
    }

    static boolean maySweepBlock(@NotNull SimpleCollisionBox prevBB, @NotNull SimpleCollisionBox currBB,
                                 @NotNull Vector3i pos) {
        double minX = Math.min(prevBB.minX, currBB.minX);
        double maxX = Math.max(prevBB.maxX, currBB.maxX);
        double minY = Math.min(prevBB.minY, currBB.minY);
        double maxY = Math.max(prevBB.maxY, currBB.maxY);
        double minZ = Math.min(prevBB.minZ, currBB.minZ);
        double maxZ = Math.max(prevBB.maxZ, currBB.maxZ);
        return maxX > pos.getX() && minX < pos.getX() + 1.0
                && maxY > pos.getY() && minY < pos.getY() + 1.0
                && maxZ > pos.getZ() && minZ < pos.getZ() + 1.0;
    }

    private void applyBlockChanges(@NotNull List<@NotNull Vector3i> toApplyBlocks) {
        player.sendTransaction();
        player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> revertPredictions(toApplyBlocks));
    }

    private void revertPredictions(@NotNull List<@NotNull Vector3i> toApplyBlocks) {
        for (Vector3i blockPos : toApplyBlocks) {
            BlockPrediction predictionData = originalServerBlocks.get(blockPos.getSerializedPosition());
            if (predictionData != null && predictionData.getForBlockUpdate() == toApplyBlocks) {
                originalServerBlocks.remove(blockPos.getSerializedPosition());
                boolean changed = world.revertBlock(blockPos, predictionData.getOriginalBlockId());
                if (changed || (predictionData.isEverDifferedFromOriginal() && predictionData.getTraversal().isEntered())) {
                    applyRevertedBlockCheck(
                            blockPos,
                            predictionData.getOriginalBlockId(),
                            predictionData.getPlayerX(),
                            predictionData.getPlayerY(),
                            predictionData.getPlayerZ(),
                            predictionData.getTraversal(),
                            changed
                    );
                }
            }
        }
    }

    // 1.16.2+ only goes back if the reverted block leaves the client colliding, older clients always go back.
    private boolean isStuckInRevertedBlock(@NotNull Vector3i pos, @NotNull WrappedBlockState state) {
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_16_2)) return true;
        return isCollidingWithState(pos, state);
    }

    private SimpleCollisionBox buildPreviousTickBox(@NotNull SimpleCollisionBox currBB) {
        double dx = player.x - player.lastX;
        double dy = player.y - player.lastY;
        double dz = player.z - player.lastZ;
        if (dx * dx + dy * dy + dz * dz > MAX_SWEEP_DISTANCE_SQ) {
            return currBB;
        }
        double halfX = (currBB.maxX - currBB.minX) * 0.5;
        double height = currBB.maxY - currBB.minY;
        double halfZ = (currBB.maxZ - currBB.minZ) * 0.5;
        return new SimpleCollisionBox(
                player.lastX - halfX, player.lastY, player.lastZ - halfZ,
                player.lastX + halfX, player.lastY + height, player.lastZ + halfZ,
                false
        );
    }

    private void trimPendingPredictions() {
        while (serverPendingPredictions.size() > MAX_PENDING_PREDICTIONS) {
            int oldestKey = serverPendingPredictions.firstIntKey();
            List<List<Vector3i>> batches = serverPendingPredictions.remove(oldestKey);
            if (batches != null) {
                for (List<Vector3i> batch : batches) {
                    revertPredictions(batch);
                }
            }
        }
        hasPendingPredictions.set(!serverPendingPredictions.isEmpty());
    }

    private void expireRecentServerChanges() {
        if (recentServerBlockChanges.isEmpty()) return;
        for (var it = recentServerBlockChanges.long2IntEntrySet().iterator(); it.hasNext(); ) {
            if (movementTickCounter - it.next().getIntValue() > RECENT_SERVER_CHANGE_TTL_TICKS) {
                it.remove();
            }
        }
    }

    private static int extractSequence(PacketWrapper<?> wrapper) {
        if (wrapper instanceof WrapperPlayClientPlayerBlockPlacement playerBlockPlacement) {
            return playerBlockPlacement.getSequence();
        } else if (wrapper instanceof WrapperPlayClientUseItem useItem) {
            return useItem.getSequence();
        } else if (wrapper instanceof WrapperPlayClientPlayerDigging playerDigging) {
            return playerDigging.getSequence();
        }
        return 0;
    }
}
