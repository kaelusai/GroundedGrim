package ac.grim.grimac.utils.latency;

import ac.grim.grimac.checks.GrimProcessor;
import ac.grim.grimac.checks.type.PostPredictionListener;
import ac.grim.grimac.checks.type.PrePredictionPacketReceiveListener;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.anticheat.update.PredictionComplete;
import ac.grim.grimac.utils.data.TrackerData;
import ac.grim.grimac.utils.data.packetentity.PacketEntity;
import ac.grim.grimac.utils.nmsutil.WatchableIndexUtil;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public class CompensatedFireworks extends GrimProcessor implements PostPredictionListener, PrePredictionPacketReceiveListener {

    public enum FireworkAttachState {
        UNCHANGED,
        ATTACHED_TO_SELF,
        DETACHED
    }

    // As this is sync to one player, this does not have to be concurrent
    private final Set<Integer> activeFireworks = new HashSet<>();
    private final Set<Integer> fireworksToRemoveNextTick = new HashSet<>();
    // Send-side tracking + epoch so stale maxFireworkBoostPing timers abort across RESPAWN / JOIN_GAME
    private final Set<Integer> serverAttachedFireworks = ConcurrentHashMap.newKeySet();
    private final AtomicInteger serverGeneration = new AtomicInteger();
    private boolean hasExpiredDestroy;
    private int expiredDestroyTransaction;

    public CompensatedFireworks(GrimPlayer player) {
        super(player);
    }

    public static FireworkAttachState parseAttachState(@Nullable List<EntityData<?>> watchableObjects, int selfEntityId) {
        if (watchableObjects == null) {
            return FireworkAttachState.UNCHANGED;
        }
        int offset = 0;
        ServerVersion serverVersion = PacketEvents.getAPI().getServerManager().getVersion();
        if (serverVersion.isOlderThanOrEquals(ServerVersion.V_1_13_2)) {
            offset = 2;
        } else if (serverVersion.isOlderThanOrEquals(ServerVersion.V_1_16_5)) {
            offset = 1;
        }

        EntityData<?> fireworkWatchableObject = WatchableIndexUtil.getIndex(watchableObjects, 9 - offset);
        if (fireworkWatchableObject == null) {
            return FireworkAttachState.UNCHANGED;
        }

        Object value = fireworkWatchableObject.getValue();
        if (value instanceof Integer attachedEntityID) { // Pre 1.14
            return attachedEntityID == selfEntityId ? FireworkAttachState.ATTACHED_TO_SELF : FireworkAttachState.DETACHED;
        }
        if (value instanceof Optional<?> optional) { // 1.14+
            return optional.isPresent()
                    && optional.get() instanceof Integer attachedEntityID
                    && attachedEntityID == selfEntityId
                    ? FireworkAttachState.ATTACHED_TO_SELF
                    : FireworkAttachState.DETACHED;
        }
        return FireworkAttachState.UNCHANGED;
    }

    public boolean trackServerMetadata(int entityId, @Nullable List<EntityData<?>> metadata) {
        if (metadata == null || player.compensatedEntities == null || player.compensatedEntities.serverPositionsMap == null) {
            return false;
        }
        TrackerData tracked = player.compensatedEntities.serverPositionsMap.get(entityId);
        if ((tracked == null || tracked.getEntityType() != EntityTypes.FIREWORK_ROCKET) && !serverAttachedFireworks.contains(entityId)) {
            return false;
        }
        FireworkAttachState state = parseAttachState(metadata, player.entityID);
        if (state == FireworkAttachState.ATTACHED_TO_SELF) {
            serverAttachedFireworks.add(entityId);
            return false;
        }
        if (state == FireworkAttachState.DETACHED) {
            return serverAttachedFireworks.remove(entityId);
        }
        return false;
    }

    public void onServerEntitySpawned(int entityId) {
        serverAttachedFireworks.remove(entityId);
    }

    public boolean onServerEntitiesDestroyed(int[] entityIds) {
        boolean destroyedAttached = false;
        for (int entityId : entityIds) {
            if (serverAttachedFireworks.remove(entityId)) {
                destroyedAttached = true;
            }
        }
        return destroyedAttached;
    }

    public boolean hasServerAttachedFirework(int entityId) {
        return serverAttachedFireworks.contains(entityId);
    }

    public void clearServerState() {
        serverAttachedFireworks.clear();
        serverGeneration.incrementAndGet();
    }

    public void scheduleDestroyExpiryGuard(PacketSendEvent event, int destroyTransaction, int maxFireworkBoostPing) {
        final int expectedGeneration = serverGeneration.get();
        event.getTasksAfterSend().add(() -> {
            player.sendTransaction();
            if (player.user != null) {
                player.user.flushPackets();
            }
        });
        player.runNettyTaskInMs(() -> {
            if (serverGeneration.get() != expectedGeneration) return;
            if (player.user != null) {
                Object channel = player.user.getChannel();
                if (channel != null && !ChannelHelper.isOpen(channel)) return;
            }
            if (player.lastTransactionReceived.get() >= destroyTransaction) return;
            markDestroyExpired(destroyTransaction);
            if (!activeFireworks.isEmpty() || player.isGliding || player.wasGliding) {
                SetbackTeleportUtil setback = player.getSetbackTeleportUtil();
                if (setback != null) {
                    setback.executeViolationSetback();
                }
            }
        }, maxFireworkBoostPing);
    }

    @Override
    public void onPrePredictionPacketReceive(final PacketReceiveEvent event) {
        if (!hasUnackedExpiredDestroy()) {
            return;
        }
        PacketTypeCommon type = event.getPacketType();
        if (!isTickPacketIncludingNonMovement(type) && type != PacketType.Play.Client.TELEPORT_CONFIRM) {
            return;
        }
        if (!activeFireworks.isEmpty() || player.isGliding || player.wasGliding) {
            SetbackTeleportUtil setback = player.getSetbackTeleportUtil();
            if (setback != null) {
                setback.executeViolationSetback();
            }
        }
    }

    @Override
    public void onPredictionComplete(final PredictionComplete predictionComplete) {
        // Remove all the fireworks that were removed in the last tick
        // Remember to remove with an int not an Integer
        activeFireworks.removeAll(fireworksToRemoveNextTick);
        fireworksToRemoveNextTick.clear();

        // Prune stale IDs after the 1-tick grace window in case DESTROY_ENTITIES was missed.
        if (!activeFireworks.isEmpty() && player.compensatedEntities != null && player.compensatedEntities.entityMap != null) {
            activeFireworks.removeIf(id -> {
                PacketEntity entity = player.compensatedEntities.entityMap.get((int) id);
                return entity == null || entity.getType() != EntityTypes.FIREWORK_ROCKET;
            });
        }
    }

    public boolean hasFirework(int entityId) {
        return activeFireworks.contains(entityId);
    }

    public void addNewFirework(int entityID) {
        fireworksToRemoveNextTick.remove(entityID);
        activeFireworks.add(entityID);
    }

    public void removeFirework(int entityID) {
        if (activeFireworks.contains(entityID)) {
            fireworksToRemoveNextTick.add(entityID);
        }
    }

    public void clear() {
        activeFireworks.clear();
        fireworksToRemoveNextTick.clear();
        hasExpiredDestroy = false;
        expiredDestroyTransaction = 0;
    }

    public void markDestroyExpired(int destroyTransaction) {
        if (!hasExpiredDestroy || destroyTransaction > expiredDestroyTransaction) {
            hasExpiredDestroy = true;
            expiredDestroyTransaction = destroyTransaction;
        }
    }

    public boolean hasUnackedExpiredDestroy() {
        if (!hasExpiredDestroy) {
            return false;
        }
        if (player.lastTransactionReceived.get() >= expiredDestroyTransaction) {
            hasExpiredDestroy = false;
            return false;
        }
        return true;
    }

    public int getMaxFireworksAppliedPossible() {
        return activeFireworks.size();
    }

    // Boost saturates at 1.7 * look, so cap N for magnitude-scaled tolerances.
    public static final int MAGNITUDE_FIREWORK_CAP = 4;

    public int getMaxFireworksForMagnitude() {
        return Math.min(activeFireworks.size(), MAGNITUDE_FIREWORK_CAP);
    }
}
