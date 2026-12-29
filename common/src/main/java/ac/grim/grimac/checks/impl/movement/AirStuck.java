package ac.grim.grimac.checks.impl.movement;

import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.checks.Check;
import ac.grim.grimac.checks.CheckData;
import ac.grim.grimac.checks.impl.movement.StallDescentEngine.DescentRequest;
import ac.grim.grimac.checks.impl.movement.StallDescentEngine.DescentResult;
import ac.grim.grimac.checks.impl.movement.StallDescentEngine.DescentStatus;
import ac.grim.grimac.checks.impl.movement.StallDescentEngine.ScheduleRequest;
import ac.grim.grimac.checks.type.PacketReceiveListener;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.anticheat.LogUtil;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.SetBackData;
import ac.grim.grimac.utils.nmsutil.CollisionQueryAbortedException;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientVehicleMove;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

@CheckData(name = "AirStuck", stableKey = "grim.movement.air_stuck",
        description = "Checks for players freezing in air without position packets")
public class AirStuck extends Check implements PacketReceiveListener {

    private static final long FLOOR_ABORT_RETRY_MS = 250L;
    private static final double MAX_ELYTRA_STEP_BLOCKS = 32.0;
    private static final double PLUGIN_TP_RESET_DIST_SQ = 0.25 * 0.25;
    private static final double PLUGIN_TP_DROP_RESET = 0.5;

    private static final int MODE_GROUND = 0;
    private static final int MODE_STEP = 1;
    private static final int MODE_VOID = 2;
    private static final int MODE_SETBACK = 3;

    private static final Verbose V = Verbose
            .of("ms={ulong}, drop={f64:%.1f}, y={f64:%.1f}, mode=ground")
            .or("ms={ulong}, drop={f64:%.1f}, y={f64:%.1f}, mode=step")
            .or("ms={ulong}, drop={f64:%.1f}, y={f64:%.1f}, mode=void")
            .or("ms={ulong}, drop={f64:%.1f}, y={f64:%.1f}, mode=setback");

    private static final AtomicIntegerFieldUpdater<AirStuck> WORLD_EPOCH_UPDATER =
            AtomicIntegerFieldUpdater.newUpdater(AirStuck.class, "worldEpoch");

    // Config fields have no subclass initializers because Check.<init> runs onReload() first.
    private volatile boolean enabled;
    private volatile AirStuckConfig cfg;

    // Left uninitialized for the same Check.<init> onReload() ordering (nowMs falls back to nanoTime).
    private LongSupplier clock;
    private volatile int worldEpoch;
    private volatile @Nullable StallDescentTicket activeTicket;
    private volatile boolean blockingStallHits;
    private volatile boolean pollCheckScheduled;

    private StallDebtTracker debt;
    private BaselinePingTracker pingTracker;
    private long pluginInFlightSinceMs;
    private long pendingBlockSinceMs;
    private long lastFlagMs;
    private long lastStepMs;
    private boolean wasGlidingInCheck;

    public AirStuck(GrimPlayer player) {
        super(player);
    }

    @Override
    public void onReload(ConfigManager config) {
        AirStuckConfig loaded = AirStuckConfig.load(config);
        cfg = loaded;
        enabled = loaded.enabled();
        cancelActiveTicket();
        tracker().reset(nowMs());
        pingTracker().reset();
        pluginInFlightSinceMs = 0L;
        pendingBlockSinceMs = 0L;
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.getConnectionState() != ConnectionState.PLAY) {
            if (debt != null) debt.reset(nowMs());
            return;
        }
        if (!isCheckEnabledForPlayer() || !enabled) return;
        boolean validTx = StallExemptions.isValidCancelledTransaction(player, event);
        if (event.isCancelled() && !validTx) return;
        player.lastAnyPacketNanos = System.nanoTime();
        if (player.packetStateData.lastPacketWasOnePointSeventeenDuplicate) return;

        long now = nowMs();
        tracker().ensureInitialized(now);
        pingTracker().sample(player.getTransactionPing(), now);

        if (blockingStallHits && StallExemptions.isAttackPacket(event)) {
            if (StallExemptions.isCommonExempt(player)) {
                clearHitLockAndState(now);
                return;
            }
            if (shouldModifyPackets()) event.setCancelled(true);
        }

        handleGlidingTransition(now);

        PacketTypeCommon type = event.getPacketType();
        boolean isFlying = WrapperPlayClientPlayerFlying.isFlying(type);
        boolean isTeleportConfirm = type == PacketType.Play.Client.TELEPORT_CONFIRM;
        boolean isVehicleMove = type == PacketType.Play.Client.VEHICLE_MOVE;
        boolean inboundJustReached = false;
        if (isFlying || isTeleportConfirm || isVehicleMove) {
            int outcome = handleMovementOrTeleport(event, type, isFlying, isVehicleMove, now);
            if (outcome < 0) return;
            inboundJustReached = outcome > 0;
        } else {
            inboundJustReached = tracker().recordInbound(type, now, player.lastTransactionReceived.get());
        }
        checkTimeout(now, inboundJustReached);
    }

    private void handleGlidingTransition(long now) {
        if (player.isGliding && !wasGlidingInCheck) {
            wasGlidingInCheck = true;
            cancelActiveTicket();
            tracker().pauseAt(now);
        } else if (!player.isGliding && wasGlidingInCheck) {
            wasGlidingInCheck = false;
        }
    }

    private int handleMovementOrTeleport(PacketReceiveEvent event, PacketTypeCommon type,
                                         boolean isFlying, boolean isVehicleMove, long now) {
        if (player.packetStateData.lastPacketWasTeleport) {
            return handleTeleportPacket(event, isFlying, now);
        }
        if (StallExemptions.hasPendingSetbackBlock(player)) {
            if (pendingBlockSinceMs == 0L) pendingBlockSinceMs = now;
            if ((isFlying || isVehicleMove) && StallExemptions.canCountBlockedInbound(
                    player, now, pendingBlockSinceMs, pingTracker().current(player.getTransactionPing()))) {
                return tracker().recordInbound(type, now, player.lastTransactionReceived.get()) ? 1 : 0;
            }
            return 0;
        }
        pendingBlockSinceMs = 0L;
        if (isVehicleMove) {
            if (StallExemptions.isPlayerControlledFallingVehicle(player)) {
                Vector3d pos = new WrapperPlayClientVehicleMove(event).getPosition();
                if (tracker().onPosition(pos.getX(), pos.getY(), pos.getZ(), now, config())) cancelActiveTicket();
            }
            return 0;
        }
        if (isFlying && !shouldSkipMovementUpdate()) {
            WrapperPlayClientPlayerFlying flying = new WrapperPlayClientPlayerFlying(event);
            boolean reached = false;
            if (flying.hasPositionChanged()) {
                var loc = flying.getLocation();
                if (tracker().onPosition(loc.getX(), loc.getY(), loc.getZ(), now, config())) cancelActiveTicket();
            } else {
                reached = tracker().recordInbound(type, now, player.lastTransactionReceived.get());
            }
            tryReleaseHitLock(flying.isOnGround());
            return reached ? 1 : 0;
        }
        return 0;
    }

    private int handleTeleportPacket(PacketReceiveEvent event, boolean isFlying, long now) {
        if (isFlying && !new WrapperPlayClientPlayerFlying(event).hasPositionChanged()) return 0;
        pluginInFlightSinceMs = 0L;
        pendingBlockSinceMs = 0L;
        StallDebtTracker t = tracker();
        if (StallExemptions.isPositionTeleportGrimSetback(player)) {
            t.syncAnchor(player.x, player.y, player.z);
            return -1;
        }
        boolean grounded = StallDescentEngine.hasGroundSupportAt(player, player.x, player.y, player.z);
        if (StallExemptions.isOwnDescentTarget(activeTicket, player.x, player.y, player.z) && !grounded) {
            activeTicket = null;
            t.syncAnchor(player.x, player.y, player.z);
            return -1;
        }
        cancelActiveTicket();
        SetbackTeleportUtil util = player.getSetbackTeleportUtil();
        SetBackData sb = util != null ? util.getRequiredSetBack() : null;
        if (sb == null || !t.hasAnchor() || grounded
                || t.anchorDistanceSquared(player.x, player.y, player.z) > PLUGIN_TP_RESET_DIST_SQ
                || player.y < t.anchorY() - PLUGIN_TP_DROP_RESET) {
            t.reset(now);
        } else {
            t.syncAnchor(player.x, player.y, player.z);
        }
        return -1;
    }

    private void checkTimeout(long now, boolean forceEval) {
        int baselinePing = pingTracker().current(player.getTransactionPing());
        StallDebtTracker t = tracker();
        if (!forceEval && !t.tryBeginSimTick(now)) return;

        if (StallExemptions.isCommonExempt(player)) {
            clearHitLockAndState(now);
            return;
        }

        if (StallExemptions.isPendingInFlightSetback(player)) {
            if (shouldPauseForPluginTeleport(now, baselinePing)) {
                t.pauseAt(now);
                return;
            }
        } else {
            pluginInFlightSinceMs = 0L;
        }

        AirStuckConfig c = config();
        double tps = StallExemptions.getServerTps();
        if (!Double.isNaN(tps) && tps < c.minTps()) {
            cancelActiveTicket();
            t.reset(now);
            return;
        }

        Vector3d startPos = StallExemptions.resolveDescentStart(player);
        if (!player.inVehicle() && StallDescentEngine.hasGroundSupportAt(player, startPos.x, startPos.y, startPos.z)) {
            cancelActiveTicket();
            t.reset(now);
            return;
        }

        long effectiveMaxMs = StallExemptions.effectiveMaxMs(c.maxMs(), c.maxPing(), baselinePing);
        long debtMs = t.accrue(now, (int) Math.min(Integer.MAX_VALUE, effectiveMaxMs), player.lastTransactionSent.get());
        if (debtMs <= effectiveMaxMs) return;
        if (c.requireInboundProof() && !t.hasInboundProof()) return;
        if (t.hadActiveStall() && now - lastStepMs < c.stepIntervalMs()) return;

        boolean canFlag = lastFlagMs == 0L || (now - lastFlagMs >= c.flagCooldownMs());
        if (!t.hadActiveStall() && !canFlag) return;

        if (player.inVehicle()) {
            flagWithoutTeleport(now, canFlag, MODE_SETBACK, startPos.y);
            if (canCorrectAtomic() && player.getSetbackTeleportUtil() != null) {
                player.getSetbackTeleportUtil().executeViolationSetback();
            }
            return;
        }

        executeDescentStep(now, startPos, canFlag, c);
    }

    private void executeDescentStep(long now, Vector3d startPos, boolean canFlag, AirStuckConfig c) {
        long debtMs = tracker().stallDebtMs();
        double stepDrop = Math.min(StallDescentEngine.maxDrop(debtMs, StallExemptions.effectiveGravity(player)), c.maxStepBlocks());
        DescentResult result = StallDescentEngine.findDescent(player, startPos, new DescentRequest(stepDrop, false, c.allowVoidDescent()));

        boolean usedSetback = false;
        Vector3d effectiveStart = startPos;
        Vector3d alternateServerStart = null;
        if (result.status() == DescentStatus.DEEP_CLIP || result.status() == DescentStatus.FLOOR_PENETRATION) {
            SetbackTeleportUtil.SetbackPosWithVector lkg = player.getSetbackTeleportUtil().lastKnownGoodPosition;
            if (lkg != null && lkg.getPos() != null) {
                effectiveStart = lkg.getPos();
                alternateServerStart = startPos;
                result = StallDescentEngine.findDescent(player, effectiveStart, new DescentRequest(stepDrop, false, c.allowVoidDescent()));
                usedSetback = true;
            }
            if (result.status() != DescentStatus.FOUND) {
                flagWithoutTeleport(now, canFlag, MODE_SETBACK, startPos.y);
                if (canCorrectAtomic() && player.getSetbackTeleportUtil() != null) {
                    player.getSetbackTeleportUtil().executeViolationSetback();
                }
                return;
            }
        } else if (result.status() == DescentStatus.NO_DROP && !c.allowVoidDescent()) {
            flagWithoutTeleport(now, canFlag, MODE_VOID, startPos.y);
            return;
        }

        if (c.debug()) {
            LogUtil.info(String.format("[AirStuck] %s startY=%.2f status=%s dest=%s",
                    player.getName(), effectiveStart.y, result.status(), result.destination()));
        }
        if (result.status() != DescentStatus.FOUND || result.destination() == null || player.platformPlayer == null) return;

        int mode = selectMode(result, usedSetback);
        double drop = Math.max(0.0, effectiveStart.y - result.destination().y);
        if (canFlag) {
            if (!flagMode(mode, debtMs, drop, result.destination().y)) return;
            lastFlagMs = now;
        }
        lastStepMs = now;
        tracker().markActiveStall();
        blockingStallHits = true;
        if (player.isGliding) player.resyncGlidingState();
        if (!canCorrectAtomic()) return;

        cancelActiveTicket();
        ScheduleRequest request = new ScheduleRequest(effectiveStart, result, worldEpoch, FallDistancePolicy.ACCRUE_FALL,
                null, () -> player.runSafely(this::onFloorAborted), alternateServerStart);
        activeTicket = StallDescentEngine.scheduleDescent(player, request, () -> worldEpoch, this::canCorrectAtomic);
    }

    private void flagWithoutTeleport(long now, boolean canFlag, int mode, double y) {
        if (canFlag && flagMode(mode, tracker().stallDebtMs(), 0.0, y)) {
            lastFlagMs = now;
            lastStepMs = now;
            tracker().markActiveStall();
            blockingStallHits = true;
        } else if (tracker().hadActiveStall()) {
            lastStepMs = now;
            blockingStallHits = true;
        }
    }

    private int selectMode(DescentResult result, boolean usedSetback) {
        if (usedSetback) return MODE_SETBACK;
        if (result.hitGround()) return MODE_GROUND;
        return result.destination() != null && result.destination().y < player.compensatedWorld.getMinHeight() + 1.0
                ? MODE_VOID : MODE_STEP;
    }

    private boolean flagMode(int mode, long ms, double drop, double y) {
        return switch (mode) {
            case MODE_GROUND -> flag(V.write(verbose(), MODE_GROUND).ulong(ms).f64(drop).f64(y));
            case MODE_STEP -> flag(V.write(verbose(), MODE_STEP).ulong(ms).f64(drop).f64(y));
            case MODE_VOID -> flag(V.write(verbose(), MODE_VOID).ulong(ms).f64(drop).f64(y));
            default -> flag(V.write(verbose(), MODE_SETBACK).ulong(ms).f64(drop).f64(y));
        };
    }

    public void onPollData() {
        AirStuckConfig c = config();
        int freezeMs = c.socketFreezeMs();
        if (freezeMs <= 0 || !enabled || !isCheckEnabledForPlayer()) return;
        long lastPacket = player.lastAnyPacketNanos;
        if (lastPacket <= 0L || (System.nanoTime() - lastPacket) / 1_000_000L < freezeMs || pollCheckScheduled) return;
        pollCheckScheduled = true;
        player.runSafely(() -> {
            pollCheckScheduled = false;
            try {
                handleSocketFreeze(freezeMs, c);
            } catch (CollisionQueryAbortedException ignored) {
                // Player was already disconnected or aborted on an invalid/oversized query.
            }
        });
    }

    private void handleSocketFreeze(int freezeMs, AirStuckConfig c) {
        if (!enabled || !isCheckEnabledForPlayer() || isExempt()) return;
        double tps = StallExemptions.getServerTps();
        if (!Double.isNaN(tps) && tps < c.minTps()) return;
        long lastPacket = player.lastAnyPacketNanos;
        if (lastPacket <= 0L || (System.nanoTime() - lastPacket) / 1_000_000L < freezeMs) return;

        long now = nowMs();
        Vector3d startPos = StallExemptions.resolveDescentStart(player);
        if (!player.inVehicle() && StallDescentEngine.hasGroundSupportAt(player, startPos.x, startPos.y, startPos.z)) {
            tracker().reset(now);
            return;
        }
        if (now - lastStepMs < c.stepIntervalMs() || player.platformPlayer == null || !canCorrectAtomic()) return;
        if (player.inVehicle()) {
            lastStepMs = now;
            blockingStallHits = true;
            if (player.getSetbackTeleportUtil() != null) {
                player.getSetbackTeleportUtil().executeViolationSetback();
            }
            return;
        }

        DescentResult result = StallDescentEngine.findDescent(player, startPos,
                new DescentRequest(Math.min(6.0, c.maxStepBlocks()), false, false));
        if (result.status() != DescentStatus.FOUND) return;

        lastStepMs = now;
        blockingStallHits = true;
        cancelActiveTicket();
        ScheduleRequest request = new ScheduleRequest(startPos, result, worldEpoch, FallDistancePolicy.ACCRUE_FALL,
                null, () -> player.runSafely(this::onFloorAborted));
        activeTicket = StallDescentEngine.scheduleDescent(player, request, () -> worldEpoch, this::canCorrectAtomic);
    }

    public void onRespawnRegionThread() {
        WORLD_EPOCH_UPDATER.incrementAndGet(this);
        cancelActiveTicket();
    }

    public void onRespawnNetty() {
        wasGlidingInCheck = false;
        clearHitLockAndState(nowMs());
    }

    public void onDeath() {
        wasGlidingInCheck = false;
        clearHitLockAndState(nowMs());
    }

    private boolean shouldPauseForPluginTeleport(long now, int baselinePing) {
        SetbackTeleportUtil util = player.getSetbackTeleportUtil();
        if (util == null || util.getRequiredSetBack() == null) {
            cancelActiveTicket();
            return true;
        }
        if (pluginInFlightSinceMs == 0L) pluginInFlightSinceMs = now;
        boolean ownDescent = StallExemptions.isOwnDescentPending(player, activeTicket);
        if (now - pluginInFlightSinceMs > StallExemptions.pluginPauseLimitMs(ownDescent, baselinePing)) {
            return false;
        }
        if (!ownDescent) cancelActiveTicket();
        return true;
    }

    private void onFloorAborted() {
        AirStuckConfig c = config();
        long now = nowMs();
        lastStepMs = Math.min(lastStepMs, now - c.stepIntervalMs() + FLOOR_ABORT_RETRY_MS);
        lastFlagMs = Math.min(lastFlagMs, now - c.flagCooldownMs() + FLOOR_ABORT_RETRY_MS);
    }

    private boolean canCorrectAtomic() {
        return enabled && isCheckEnabledForPlayer() && shouldModifyPackets() && !isNoSetbackPermission();
    }

    private boolean shouldSkipMovementUpdate() {
        return player.inVehicle() || player.isInBed || player.compensatedEntities.self.isDead
                || StallExemptions.hasPendingSetbackBlock(player);
    }

    private boolean isExempt() {
        return StallExemptions.isCommonExempt(player) || StallExemptions.isPendingInFlightSetback(player);
    }

    private void clearHitLockAndState(long now) {
        blockingStallHits = false;
        pluginInFlightSinceMs = 0L;
        pendingBlockSinceMs = 0L;
        cancelActiveTicket();
        tracker().reset(now);
    }

    private void tryReleaseHitLock(boolean packetOnGround) {
        if (blockingStallHits && packetOnGround && player.fallDistance == 0 && player.onGround && hasGroundSupport()) {
            blockingStallHits = false;
        }
    }

    private void cancelActiveTicket() {
        StallDescentTicket ticket = activeTicket;
        if (ticket != null) {
            ticket.cancel();
            activeTicket = null;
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

    private AirStuckConfig config() {
        AirStuckConfig current = cfg;
        return current != null ? current : AirStuckConfig.DEFAULT;
    }

    private long nowMs() {
        return clock != null ? clock.getAsLong() : System.nanoTime() / 1_000_000L;
    }

    public boolean hasGroundSupport() {
        return StallDescentEngine.hasGroundSupport(player);
    }

    public void correctElytraStall(long elapsed, BooleanSupplier shouldCorrect, Runnable onFallDistanceReset) {
        if (StallExemptions.isPendingInFlightSetback(player) || player.platformPlayer == null) return;
        Vector3d startPos = StallExemptions.resolveDescentStart(player);
        double drop = Math.min(StallDescentEngine.maxDrop(elapsed, StallExemptions.effectiveGravity(player)), MAX_ELYTRA_STEP_BLOCKS);
        DescentResult result = StallDescentEngine.findDescent(player, startPos, new DescentRequest(drop, false, true));
        if (result.status() != DescentStatus.FOUND) return;
        ScheduleRequest request = new ScheduleRequest(startPos, result, worldEpoch, FallDistancePolicy.ELYTRA_ANTI_MACE,
                onFallDistanceReset, null);
        StallDescentEngine.scheduleDescent(player, request, () -> worldEpoch, shouldCorrect);
    }

    @Nullable Vector3d findLanding(double maxDrop) {
        return StallDescentEngine.findLanding(player, maxDrop);
    }

    static @Nullable Double findLandingY(SimpleCollisionBox box, double maxDrop, List<SimpleCollisionBox> collisions) {
        return StallDescentEngine.findLandingY(box, maxDrop, collisions);
    }
}
