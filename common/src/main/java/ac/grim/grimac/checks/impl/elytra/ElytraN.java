package ac.grim.grimac.checks.impl.elytra;

import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.checks.Check;
import ac.grim.grimac.checks.CheckData;
import ac.grim.grimac.checks.impl.movement.BaselinePingTracker;
import ac.grim.grimac.checks.impl.movement.FallDistancePolicy;
import ac.grim.grimac.checks.impl.movement.StallDebtTracker;
import ac.grim.grimac.checks.impl.movement.StallDescentEngine;
import ac.grim.grimac.checks.impl.movement.StallDescentEngine.DescentRequest;
import ac.grim.grimac.checks.impl.movement.StallDescentEngine.DescentResult;
import ac.grim.grimac.checks.impl.movement.StallDescentEngine.DescentStatus;
import ac.grim.grimac.checks.impl.movement.StallDescentEngine.ScheduleRequest;
import ac.grim.grimac.checks.impl.movement.StallDescentTicket;
import ac.grim.grimac.checks.impl.movement.StallExemptions;
import ac.grim.grimac.checks.type.PacketReceiveListener;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.data.SetBackData;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.function.LongSupplier;

@CheckData(name = "ElytraN", stableKey = "grim.elytra.stall",
        description = "Repeated elytra reactivation without movement", setback = 0)
public class ElytraN extends Check implements PacketReceiveListener {
    private static final long STALL_MS = 1000L;
    private static final int GLIDING_STALL_MS = 2000;
    private static final int MOVE_CREDIT_MS = 100;
    private static final double MAX_STEP_BLOCKS = 32.0;
    private static final long CORRECTION_INTERVAL_MS = 1000L;
    private static final long FLOOR_ABORT_RETRY_MS = 250L;
    private static final double MIN_TPS = 17.5;
    private static final int MAX_PING_MS = 1000;
    private static final double MOVEMENT_DISTANCE_SQUARED = 0.01 * 0.01;
    private static final double ACTIVATION_RESET_DISTANCE_SQUARED = 0.25 * 0.25;

    private static final int KIND_REACTIVATION = 0;
    private static final int KIND_STALL = 1;

    private static final Verbose V = Verbose
            .of("acts={uint}, noMove={ulong}ms")
            .or("elytra stall");

    private static final AtomicIntegerFieldUpdater<ElytraN> WORLD_EPOCH_UPDATER =
            AtomicIntegerFieldUpdater.newUpdater(ElytraN.class, "worldEpoch");

    // Left uninitialized because Check.<init> runs onReload() before subclass field initializers.
    private LongSupplier clock;
    private volatile int worldEpoch;
    private volatile @Nullable StallDescentTicket activeTicket;
    private volatile boolean blockingHits;
    private volatile boolean fallDistanceReset;

    private StallDebtTracker debt;
    private BaselinePingTracker pingTracker;
    private long pluginInFlightSinceMs;
    private long pendingBlockSinceMs;
    private long lastMovementTime;
    private Vector3d anchor;
    private Vector3d activationAnchor;
    private int activationsWithoutMovement;
    private long lastActivationTime;
    private long stallStartedAt;
    private long lastCorrectionTime;
    private long lastFlagTime;
    private boolean wasGlidingInCheck;

    public ElytraN(GrimPlayer player) {
        super(player);
    }

    @Override
    public boolean isApplicable() {
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_9);
    }

    @Override
    public void onReload(ConfigManager config) {
        cancelActiveTicket();
        resetMovement(nowMs());
        pingTracker().reset();
        pluginInFlightSinceMs = 0L;
        pendingBlockSinceMs = 0L;
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.getConnectionState() != ConnectionState.PLAY) {
            resetMovement(nowMs());
            return;
        }
        if (!isCheckEnabledForPlayer()) return;
        boolean validTx = StallExemptions.isValidCancelledTransaction(player, event);
        if (event.isCancelled() && !validTx) return;

        long now = nowMs();
        if (lastMovementTime == 0L) lastMovementTime = now;
        tracker().ensureInitialized(now);
        pingTracker().sample(player.getTransactionPing(), now);

        boolean blocked = blockingHits;
        if (blocked && isExempt(true)) {
            clearHitLock(now);
            return;
        }

        handleGlidingTransition(now);

        PacketTypeCommon type = event.getPacketType();
        boolean isFlying = WrapperPlayClientPlayerFlying.isFlying(type);
        boolean isTeleportConfirm = type == PacketType.Play.Client.TELEPORT_CONFIRM;
        if (isFlying || isTeleportConfirm) {
            if (player.packetStateData.lastPacketWasOnePointSeventeenDuplicate) return;
            handleMovementOrTeleport(event, type, isFlying, now);
        } else if (player.isGliding) {
            tracker().recordInbound(type, now, player.lastTransactionReceived.get());
        }

        checkSustainedGlidingStall(now);

        if (!blockingHits || !shouldModifyPackets()) return;
        if (StallExemptions.isAttackPacket(event)) event.setCancelled(true);
        correctStall(now);
    }

    private void handleGlidingTransition(long now) {
        if (player.isGliding && !wasGlidingInCheck) {
            wasGlidingInCheck = true;
            tracker().pauseAt(now);
        } else if (!player.isGliding && wasGlidingInCheck) {
            wasGlidingInCheck = false;
            if (!blockingHits) {
                tracker().pauseAt(now);
            }
        }
    }

    private void handleMovementOrTeleport(PacketReceiveEvent event, PacketTypeCommon type, boolean isFlying, long now) {
        if (player.packetStateData.lastPacketWasTeleport) {
            if (isFlying && !new WrapperPlayClientPlayerFlying(event).hasPositionChanged()) {
                return;
            }
            pluginInFlightSinceMs = 0L;
            pendingBlockSinceMs = 0L;
            if (fallDistanceReset) {
                clearHitLock(now);
            } else if (StallExemptions.isPositionTeleportGrimSetback(player)) {
                anchor = new Vector3d(player.x, player.y, player.z);
                tracker().syncAnchor(player.x, player.y, player.z);
            } else if (StallExemptions.isOwnDescentTarget(activeTicket, player.x, player.y, player.z)
                    && !StallDescentEngine.hasGroundSupportAt(player, player.x, player.y, player.z)) {
                activeTicket = null;
                anchor = new Vector3d(player.x, player.y, player.z);
                tracker().syncAnchor(player.x, player.y, player.z);
            } else {
                cancelActiveTicket();
                if (anchor == null
                        || anchor.distanceSquared(new Vector3d(player.x, player.y, player.z)) > ACTIVATION_RESET_DISTANCE_SQUARED
                        || player.y < anchor.y - 0.5
                        || StallDescentEngine.hasGroundSupportAt(player, player.x, player.y, player.z)) {
                    resetMovement(now);
                } else {
                    anchor = new Vector3d(player.x, player.y, player.z);
                    tracker().syncAnchor(player.x, player.y, player.z);
                }
            }
            return;
        }

        if (StallExemptions.hasPendingSetbackBlock(player)) {
            if (pendingBlockSinceMs == 0L) pendingBlockSinceMs = now;
            if (isFlying && player.isGliding
                    && StallExemptions.canCountBlockedInbound(player, now, pendingBlockSinceMs,
                            pingTracker().current(player.getTransactionPing()))) {
                tracker().recordInbound(type, now, player.lastTransactionReceived.get());
            }
            return;
        }
        pendingBlockSinceMs = 0L;

        boolean packetOnGround = false;
        if (isFlying) {
            WrapperPlayClientPlayerFlying flying = new WrapperPlayClientPlayerFlying(event);
            packetOnGround = flying.isOnGround();
            if (flying.hasPositionChanged()) {
                Vector3d position = flying.getLocation().getPosition();
                if (player.isGliding) {
                    if (tracker().onPosition(position.x, position.y, position.z, now, GLIDING_STALL_MS, MOVE_CREDIT_MS)) {
                        cancelActiveTicket();
                    }
                }
                if (anchor == null) {
                    anchor = position;
                    activationAnchor = position;
                    lastMovementTime = now;
                } else if (position.distanceSquared(anchor) > MOVEMENT_DISTANCE_SQUARED) {
                    lastMovementTime = now;
                    anchor = position;
                    if (activationAnchor == null || position.distanceSquared(activationAnchor) > ACTIVATION_RESET_DISTANCE_SQUARED) {
                        activationsWithoutMovement = 0;
                        activationAnchor = position;
                        if (!blockingHits && tracker().stallDebtMs() == 0L) {
                            cancelActiveTicket();
                        }
                    }
                }
            } else if (player.isGliding) {
                tracker().recordInbound(type, now, player.lastTransactionReceived.get());
            }
        }

        boolean blocked = blockingHits;
        if ((blocked || activationsWithoutMovement > 0)
                && packetOnGround
                && player.onGround && player.lastOnGround && player.fallDistance == 0
                && StallDescentEngine.hasGroundSupport(player)) {
            clearHitLock(now);
        }
    }

    private void checkSustainedGlidingStall(long now) {
        if (blockingHits || !player.isGliding) return;
        int baselinePing = pingTracker().current(player.getTransactionPing());
        if (StallExemptions.isPendingInFlightSetback(player)) {
            SetbackTeleportUtil util = player.getSetbackTeleportUtil();
            SetBackData sb = util != null ? util.getRequiredSetBack() : null;
            if (sb == null) {
                cancelActiveTicket();
                tracker().pauseAt(now);
                return;
            }
            if (pluginInFlightSinceMs == 0L) pluginInFlightSinceMs = now;
            boolean ownDescent = StallExemptions.isOwnDescentPending(player, activeTicket);
            if (now - pluginInFlightSinceMs <= StallExemptions.pluginPauseLimitMs(ownDescent, baselinePing)) {
                if (!ownDescent) cancelActiveTicket();
                tracker().pauseAt(now);
                return;
            }
        } else {
            pluginInFlightSinceMs = 0L;
        }

        double tps = StallExemptions.getServerTps();
        if (!Double.isNaN(tps) && tps < MIN_TPS) {
            tracker().reset(now);
            return;
        }

        long effectiveLimitMs = StallExemptions.effectiveMaxMs(GLIDING_STALL_MS, MAX_PING_MS, baselinePing);
        long debtMs = tracker().accrue(now, (int) Math.min(Integer.MAX_VALUE, effectiveLimitMs), player.lastTransactionSent.get());
        if (debtMs <= effectiveLimitMs || !tracker().hasInboundProof()) return;

        if (isExempt(false)) {
            resetMovement(now);
            return;
        }
        if (!flag(V.write(verbose(), KIND_STALL)) || !shouldModifyPackets()) return;
        blockingHits = true;
        stallStartedAt = now - debtMs;
        lastFlagTime = now;
        player.resyncGlidingState();
        correctStall(now);
    }

    // Called before PacketEntityAction changes Grim's gliding state.
    public boolean onStartGliding(PacketReceiveEvent event) {
        if (!isApplicable() || !isCheckEnabledForPlayer()) return false;
        long now = nowMs();
        if (lastMovementTime == 0L) lastMovementTime = now;
        if (anchor == null) {
            anchor = new Vector3d(player.x, player.y, player.z);
            activationAnchor = anchor;
        }

        boolean blocked = blockingHits;
        if (!blocked && StallExemptions.isPendingInFlightSetback(player)) return false;
        if (isExempt(blocked)) {
            clearHitLock(now);
            return false;
        }

        if (!blocked) {
            if (now - lastActivationTime >= 50L) {
                activationsWithoutMovement = Math.min(activationsWithoutMovement + 1, 3);
                lastActivationTime = now;
            }
            if (activationsWithoutMovement < 3 || now - lastMovementTime <= STALL_MS) return false;
            long noMoveMs = Math.max(0L, now - lastMovementTime);
            if (!flag(V.write(verbose(), KIND_REACTIVATION).uint(activationsWithoutMovement).ulong(noMoveMs))
                    || !shouldModifyPackets()) {
                return false;
            }
            blockingHits = true;
            stallStartedAt = lastMovementTime;
            lastFlagTime = now;
        } else if (now - lastFlagTime >= CORRECTION_INTERVAL_MS) {
            if (!flag(V.write(verbose(), KIND_STALL))) return false;
            lastFlagTime = now;
        }

        if (!shouldModifyPackets()) return false;
        event.setCancelled(true);
        player.resyncGlidingState();
        correctStall(now);
        return true;
    }

    public void onRespawnRegionThread() {
        WORLD_EPOCH_UPDATER.incrementAndGet(this);
        cancelActiveTicket();
    }

    public void onRespawnNetty() {
        wasGlidingInCheck = false;
        clearHitLock(nowMs());
    }

    public void onDeath() {
        wasGlidingInCheck = false;
        clearHitLock(nowMs());
    }

    private boolean isExempt(boolean currentlyBlocking) {
        if (player.inVehicle()) return true;
        if (!currentlyBlocking) {
            Vector3d pos = StallExemptions.resolveDescentStart(player);
            boolean grounded = StallExemptions.hasPendingSetbackBlock(player)
                    ? StallDescentEngine.hasGroundSupportAt(player, pos.x, pos.y, pos.z)
                    : (player.onGround || player.lastOnGround)
                            && StallDescentEngine.hasGroundSupportAt(player, pos.x, pos.y, pos.z);
            if (grounded) return true;
        }
        return StallExemptions.isCommonExempt(player);
    }

    private void correctStall(long now) {
        if (now - lastCorrectionTime < CORRECTION_INTERVAL_MS) return;
        lastCorrectionTime = now;
        if (!shouldSetback() || StallExemptions.isPendingInFlightSetback(player) || player.platformPlayer == null) {
            return;
        }

        Vector3d startPos = StallExemptions.resolveDescentStart(player);
        double drop = Math.min(
                StallDescentEngine.maxDrop(Math.max(50L, now - stallStartedAt), StallExemptions.effectiveGravity(player)),
                MAX_STEP_BLOCKS);
        DescentResult result = StallDescentEngine.findDescent(player, startPos, new DescentRequest(drop, false, true));

        Vector3d effectiveStart = startPos;
        Vector3d alternateServerStart = null;
        if (result.status() == DescentStatus.DEEP_CLIP || result.status() == DescentStatus.FLOOR_PENETRATION) {
            SetbackTeleportUtil.SetbackPosWithVector lkg = player.getSetbackTeleportUtil() != null
                    ? player.getSetbackTeleportUtil().lastKnownGoodPosition : null;
            if (lkg != null && lkg.getPos() != null) {
                effectiveStart = lkg.getPos();
                alternateServerStart = startPos;
                result = StallDescentEngine.findDescent(player, effectiveStart, new DescentRequest(drop, false, true));
            }
            if (result.status() != DescentStatus.FOUND) {
                if (player.getSetbackTeleportUtil() != null) {
                    player.getSetbackTeleportUtil().executeViolationSetback();
                }
                return;
            }
        }
        if (result.status() != DescentStatus.FOUND) return;

        cancelActiveTicket();
        ScheduleRequest request = new ScheduleRequest(
                effectiveStart, result, worldEpoch, FallDistancePolicy.ELYTRA_ANTI_MACE,
                () -> fallDistanceReset = true,
                () -> player.runSafely(this::onFloorAborted),
                alternateServerStart);
        activeTicket = StallDescentEngine.scheduleDescent(player, request, () -> worldEpoch, this::canCorrectAtomic);
    }

    private void onFloorAborted() {
        lastCorrectionTime = Math.min(lastCorrectionTime, nowMs() - CORRECTION_INTERVAL_MS + FLOOR_ABORT_RETRY_MS);
    }

    private boolean canCorrectAtomic() {
        return blockingHits && isCheckEnabledForPlayer() && shouldModifyPackets() && shouldSetback();
    }

    private void clearHitLock(long now) {
        blockingHits = false;
        fallDistanceReset = false;
        pluginInFlightSinceMs = 0L;
        pendingBlockSinceMs = 0L;
        cancelActiveTicket();
        resetMovement(now);
    }

    private void resetMovement(long now) {
        lastMovementTime = now;
        activationsWithoutMovement = 0;
        lastActivationTime = 0L;
        tracker().reset(now);
        if (player != null) {
            anchor = new Vector3d(player.x, player.y, player.z);
            activationAnchor = anchor;
        }
    }

    private StallDebtTracker tracker() {
        if (debt == null) debt = new StallDebtTracker();
        return debt;
    }

    private BaselinePingTracker pingTracker() {
        if (pingTracker == null) pingTracker = new BaselinePingTracker();
        return pingTracker;
    }

    private void cancelActiveTicket() {
        StallDescentTicket ticket = activeTicket;
        if (ticket != null) {
            ticket.cancel();
            activeTicket = null;
        }
    }

    private long nowMs() {
        return clock != null ? clock.getAsLong() : System.nanoTime() / 1_000_000L;
    }
}
