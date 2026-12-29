package ac.grim.grimac.utils.latency;

import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.BlockTraversalState;
import ac.grim.grimac.utils.data.Pair;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import org.jetbrains.annotations.NotNull;

import java.util.Iterator;
import java.util.List;

final class LegacyBlockPredictionTracker {
    private static final int MAX_LEGACY_PREDICTIONS = 64;
    private static final int MAX_UNACKED_ACTIONS = 50;
    private static final int LEGACY_TTL_TICKS = 80;
    private static final int LEGACY_ENTERED_TTL_TICKS = 200;

    private final GrimPlayer player;
    private final CompensatedWorld world;
    private final BlockPredictionTracker parent;
    // Accessed from both the server send thread (handleBlockBreakAck) and Netty.
    private final Object unackedLock = new Object();
    private final Object2ObjectLinkedOpenHashMap<Pair<Vector3i, DiggingAction>, Vector3d> unackedActions = new Object2ObjectLinkedOpenHashMap<>();
    private final Long2ObjectLinkedOpenHashMap<LegacyBlockPrediction> predictedChanges = new Long2ObjectLinkedOpenHashMap<>();
    private boolean predicting = false;

    LegacyBlockPredictionTracker(@NotNull GrimPlayer player, @NotNull CompensatedWorld world,
                                 @NotNull BlockPredictionTracker parent) {
        this.player = player;
        this.world = world;
        this.parent = parent;
    }

    boolean isPredicting() {
        return predicting;
    }

    void startPredicting() {
        this.predicting = true;
    }

    void stopPredicting() {
        this.predicting = false;
    }

    void handleBlockBreakPrediction(@NotNull WrapperPlayClientPlayerDigging digging) {
        // 1.14.4 intentional and correct, do not change it to 1.14
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_14_4)
                && player.getClientVersion().isOlderThanOrEquals(ClientVersion.V_1_18_2)) {
            synchronized (unackedLock) {
                unackedActions.put(new Pair<>(digging.getBlockPosition(), digging.getAction()), new Vector3d(player.x, player.y, player.z));
            }
        }
    }

    void handleBlockBreakAck(@NotNull Vector3i blockPos, int blockState, DiggingAction action, boolean accepted) {
        Pair<Vector3i, DiggingAction> key = new Pair<>(blockPos, action);
        boolean shouldSchedule;
        synchronized (unackedLock) {
            if (!accepted || action != DiggingAction.START_DIGGING || !unackedActions.containsKey(key)) {
                shouldSchedule = true;
            } else {
                unackedActions.remove(key);
                shouldSchedule = false;
            }
        }

        if (shouldSchedule) {
            player.sendTransaction();
            player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> {
                Vector3d playerPos;
                synchronized (unackedLock) {
                    playerPos = unackedActions.remove(key);
                }
                LegacyBlockPrediction legacy = predictedChanges.remove(blockPos.getSerializedPosition());
                boolean changed = world.revertBlock(blockPos, blockState);
                if (playerPos == null) {
                    boolean reverted = legacy != null && (changed || legacy.revertedByBlockChange || legacy.traversal.isEntered())
                            && !parent.hasSameCollision(blockPos, blockState, legacy.firstPredictedBlockId);
                    if (reverted) {
                        parent.applyRevertedBlockCheck(blockPos, blockState, legacy.playerX, legacy.playerY, legacy.playerZ, legacy.traversal, false);
                    }
                    return;
                }

                boolean revertedEarlier = !changed && legacy != null
                        && (legacy.revertedByBlockChange || legacy.traversal.isEntered())
                        && !parent.hasSameCollision(blockPos, blockState, legacy.firstPredictedBlockId);
                boolean rejectedSolid = !changed && !accepted
                        && !WrappedBlockState.getByGlobalId(CompensatedWorld.blockVersion, blockState).getType().isAir();
                if (changed || revertedEarlier || rejectedSolid) {
                    // 1.16.2-1.18.2 skips absMoveTo when BLOCK_CHANGE already matched state before dig ack.
                    boolean clientSelfTeleports = changed || player.getClientVersion().isOlderThan(ClientVersion.V_1_16_2);
                    BlockTraversalState traversal = legacy != null ? legacy.traversal : null;
                    parent.applyRevertedBlockCheck(blockPos, blockState, playerPos.getX(), playerPos.getY(), playerPos.getZ(), traversal, clientSelfTeleports);
                }
            });
        }

        player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), this::trimUnackedActions);
    }

    void recordPrediction(@NotNull Vector3i pos, int newBlockId, int currentTick) {
        if (!predicting) return;
        int currentBlockId = world.getBlock(pos).getGlobalId();
        if (currentBlockId == newBlockId) return;

        long key = pos.getSerializedPosition();
        LegacyBlockPrediction existing = predictedChanges.get(key);
        if (existing == null) {
            predictedChanges.putAndMoveToLast(key, new LegacyBlockPrediction(
                    pos, currentBlockId, newBlockId, player.x, player.y, player.z, currentTick));
        } else {
            existing.predictedBlockId = newBlockId;
            existing.secondPlayerX = player.x;
            existing.secondPlayerY = player.y;
            existing.secondPlayerZ = player.z;
            existing.revertedByBlockChange = false;
            existing.createdTick = currentTick;
            predictedChanges.getAndMoveToLast(key);
        }
        trimLegacyPredictions();
    }

    void afterServerBlockUpdate(@NotNull Vector3i pos, int serverBlockId, int currentTick) {
        if (predicting || predictedChanges.isEmpty()) return;

        long key = pos.getSerializedPosition();
        LegacyBlockPrediction legacy = predictedChanges.get(key);
        if (legacy == null) return;

        if (parent.hasSameCollision(pos, serverBlockId, legacy.firstPredictedBlockId)) {
            predictedChanges.remove(key);
            if (!parent.hasSameCollision(pos, serverBlockId, legacy.predictedBlockId)) {
                predictedChanges.putAndMoveToLast(key, new LegacyBlockPrediction(
                        pos, serverBlockId, legacy.predictedBlockId,
                        legacy.secondPlayerX, legacy.secondPlayerY, legacy.secondPlayerZ, currentTick));
            }
            return;
        }

        if (expectsNativeDigAck(pos)) {
            legacy.revertedByBlockChange = true;
            WrappedBlockState state = WrappedBlockState.getByGlobalId(CompensatedWorld.blockVersion, serverBlockId);
            if (legacy.traversal.isCrossedThrough() && !parent.isCollidingWithState(pos, state)) {
                predictedChanges.remove(key);
                parent.applyRevertedBlockCheck(pos, serverBlockId, legacy.playerX, legacy.playerY, legacy.playerZ, legacy.traversal, false);
            }
            return;
        }

        predictedChanges.remove(key);
        parent.applyRevertedBlockCheck(pos, serverBlockId, legacy.playerX, legacy.playerY, legacy.playerZ, legacy.traversal, false);
    }

    void onMovementTick(@NotNull SimpleCollisionBox prevBB, @NotNull SimpleCollisionBox currBB, int currentTick) {
        if (predictedChanges.isEmpty()) return;
        for (Iterator<Long2ObjectMap.Entry<LegacyBlockPrediction>> it = predictedChanges.long2ObjectEntrySet().iterator(); it.hasNext(); ) {
            LegacyBlockPrediction legacy = it.next().getValue();
            int age = currentTick - legacy.createdTick;
            int limit = legacy.traversal.isEntered() ? LEGACY_ENTERED_TTL_TICKS : LEGACY_TTL_TICKS;
            if (age > limit) {
                it.remove();
                continue;
            }
            if (legacy.traversal.isCrossedThrough()) continue;
            if (!BlockPredictionTracker.maySweepBlock(prevBB, currBB, legacy.pos)) continue;
            List<SimpleCollisionBox> boxes = parent.collisionBoxesFor(legacy.pos, legacy.originalBlockId);
            legacy.traversal.step(prevBB, currBB, boxes);
        }
    }

    void clear() {
        synchronized (unackedLock) {
            unackedActions.clear();
        }
        predictedChanges.clear();
        predicting = false;
    }

    private void trimLegacyPredictions() {
        while (predictedChanges.size() > MAX_LEGACY_PREDICTIONS) {
            boolean removed = false;
            for (Iterator<Long2ObjectMap.Entry<LegacyBlockPrediction>> it = predictedChanges.long2ObjectEntrySet().iterator(); it.hasNext(); ) {
                if (!it.next().getValue().traversal.isEntered()) {
                    it.remove();
                    removed = true;
                    break;
                }
            }
            if (!removed) {
                LegacyBlockPrediction oldest = predictedChanges.removeFirst();
                if (oldest.traversal.isCrossedThrough()) {
                    SetbackTeleportUtil setback = player.getSetbackTeleportUtil();
                    if (setback != null) {
                        setback.executeBlockRevertResync(oldest.playerX, oldest.playerY, oldest.playerZ);
                    }
                }
            }
        }
    }

    private void trimUnackedActions() {
        synchronized (unackedLock) {
            while (unackedActions.size() >= MAX_UNACKED_ACTIONS) {
                boolean removed = false;
                for (Iterator<Pair<Vector3i, DiggingAction>> it = unackedActions.keySet().iterator(); it.hasNext(); ) {
                    Pair<Vector3i, DiggingAction> candidate = it.next();
                    LegacyBlockPrediction legacy = predictedChanges.get(candidate.first().getSerializedPosition());
                    if (legacy == null || !legacy.traversal.isEntered()) {
                        it.remove();
                        removed = true;
                        break;
                    }
                }
                if (!removed) {
                    unackedActions.removeFirst();
                }
            }
        }
    }

    private boolean expectsNativeDigAck(@NotNull Vector3i pos) {
        ClientVersion client = player.getClientVersion();
        if (client.isOlderThan(ClientVersion.V_1_14_4) || client.isNewerThan(ClientVersion.V_1_18_2)) {
            return false;
        }
        ServerVersion server = PacketEvents.getAPI().getServerManager().getVersion();
        if (server.isOlderThan(ServerVersion.V_1_14_4) || server.isNewerThanOrEquals(ServerVersion.V_1_19)) {
            return false;
        }
        synchronized (unackedLock) {
            return unackedActions.containsKey(new Pair<>(pos, DiggingAction.FINISHED_DIGGING))
                    || unackedActions.containsKey(new Pair<>(pos, DiggingAction.START_DIGGING));
        }
    }

    private static final class LegacyBlockPrediction {
        final Vector3i pos;
        final int originalBlockId;
        final int firstPredictedBlockId;
        int predictedBlockId;
        final double playerX;
        final double playerY;
        final double playerZ;
        double secondPlayerX;
        double secondPlayerY;
        double secondPlayerZ;
        int createdTick;
        boolean revertedByBlockChange;
        final BlockTraversalState traversal = new BlockTraversalState();

        LegacyBlockPrediction(Vector3i pos, int originalBlockId, int predictedBlockId,
                              double playerX, double playerY, double playerZ, int createdTick) {
            this.pos = pos;
            this.originalBlockId = originalBlockId;
            this.firstPredictedBlockId = predictedBlockId;
            this.predictedBlockId = predictedBlockId;
            this.playerX = playerX;
            this.playerY = playerY;
            this.playerZ = playerZ;
            this.secondPlayerX = playerX;
            this.secondPlayerY = playerY;
            this.secondPlayerZ = playerZ;
            this.createdTick = createdTick;
        }
    }
}
