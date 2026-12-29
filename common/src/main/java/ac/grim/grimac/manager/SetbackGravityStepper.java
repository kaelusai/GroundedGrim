package ac.grim.grimac.manager;

import ac.grim.grimac.checks.impl.movement.StallExemptions;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.SetBackData;
import ac.grim.grimac.utils.data.TeleportData;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.nmsutil.BlockProperties;
import ac.grim.grimac.utils.nmsutil.Collisions;
import ac.grim.grimac.utils.nmsutil.GetBoundingBox;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.util.Vector3d;

import java.util.ArrayList;
import java.util.List;

public final class SetbackGravityStepper {
    private static final long CHAIN_WINDOW_MS = 4500L;
    private static final int MAX_STEP_TICKS = 8;
    private static final int MAX_CHAIN_PING_BUDGET_MS = 400;
    private static final int VALID_AIR_TICKS_TO_RESET = 4;
    private static final double MIN_REAL_FALL_RESET = 0.5;
    private static final double GROUND_PROBE = 1e-6;
    private static final double MIN_TPS = 17.5;

    public record StepResult(Vector3d pos, Vector3dm vel, boolean hitGround, int stepsApplied) {
        public StepResult(Vector3d pos, Vector3dm vel, boolean hitGround) {
            this(pos, vel, hitGround, 0);
        }
    }

    private int consecutiveAirSetbacks;
    private int validAirMovesSinceSetback;
    private int totalObservedAirTicks;
    private long chainStartMs;
    private long lastActivityMs;
    private int pingBudgetMs;
    private double lastAirSetbackY;
    private double carriedAirVelY;

    public static boolean canApplyGravity(GrimPlayer player, Vector3d pos) {
        if (player == null || pos == null) return false;
        if (player.isFlying || !player.hasGravity || player.gamemode == GameMode.SPECTATOR) return false;
        if (player.inVehicle() || player.isInBed) return false;
        if (player.isGliding || player.wasGliding
                || player.riptideSpinAttackTicks > 0 || player.packetStateData.tryingToRiptide) {
            return false;
        }
        if (player.compensatedEntities == null || player.compensatedEntities.self == null
                || player.compensatedEntities.self.isDead) {
            return false;
        }

        SetbackTeleportUtil util = player.getSetbackTeleportUtil();
        if (util != null && (!util.hasAcceptedSpawnTeleport || util.isInsideUnloadedChunkAt(pos.getX(), pos.getZ()))) {
            return false;
        }
        if (StallExemptions.effectiveGravity(player) <= 0.0) return false;
        if (player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.LEVITATION).isPresent()) return false;
        return !isHazardousAt(player, pos.getX(), pos.getY(), pos.getZ());
    }

    public static StepResult stepGravity(GrimPlayer player, Vector3d startPos, Vector3dm startVel, int ticks) {
        int clampedTicks = Math.max(1, Math.min(MAX_STEP_TICKS, ticks));
        double drag = BlockProperties.getModifiedAirDrag(0.98F, player);
        double minY = player.compensatedWorld != null ? player.compensatedWorld.getMinHeight() - 64.0 : -128.0;
        boolean legacyFloorPad = player.getClientVersion().isOlderThan(ClientVersion.V_1_9);

        double curX = startPos.getX();
        double curY = startPos.getY();
        double curZ = startPos.getZ();
        double curVelY = startVel.getY();
        boolean hitGround = false;
        int stepsApplied = 0;

        SimpleCollisionBox savedBB = player.boundingBox;
        try {
            for (int i = 0; i < clampedTicks; i++) {
                double stepY = curVelY;
                if (i == 0 && Math.abs(stepY) < 1e-4) {
                    stepY = -StallExemptions.effectiveGravityForVelocity(player, 0.0) * drag;
                }

                player.boundingBox = GetBoundingBox.getPlayerBoundingBox(player, curX, curY, curZ);
                Vector3dm collided = Collisions.collide(player, 0, stepY, 0);
                double newY = Math.max(curY + collided.getY(), minY);

                if (isHazardousAt(player, curX, newY, curZ)) {
                    break;
                }

                stepsApplied++;
                if (collided.getY() != stepY) {
                    curY = newY;
                    double groundedVelY = -StallExemptions.effectiveGravityForVelocity(player, 0.0) * drag;
                    if (stepY < 0.0) {
                        if (legacyFloorPad) curY += SimpleCollisionBox.COLLISION_EPSILON;
                        curVelY = groundedVelY;
                        hitGround = true;
                        break;
                    }
                    curVelY = groundedVelY;
                } else {
                    curY = newY;
                    double nextGrav = StallExemptions.effectiveGravityForVelocity(player, stepY);
                    curVelY = (stepY - nextGrav) * drag;
                }
            }
        } finally {
            player.boundingBox = savedBB;
        }

        Vector3dm outVel = startVel.clone();
        if (stepsApplied > 0) {
            double dragXZ = Math.pow(0.91, stepsApplied);
            outVel.setX(outVel.getX() * dragXZ);
            outVel.setZ(outVel.getZ() * dragXZ);
        }
        outVel.setY(curVelY);
        return new StepResult(new Vector3d(curX, curY, curZ), outVel, hitGround, stepsApplied);
    }

    public SetbackTeleportUtil.SetbackPosWithVector stepSingleTick(
            GrimPlayer player, SetbackTeleportUtil.SetbackPosWithVector lkg) {
        if (lkg == null || hasGroundSupport(player, lkg.getPos()) || !canApplyGravity(player, lkg.getPos())) {
            return lkg;
        }
        StepResult res = stepGravity(player, lkg.getPos(), lkg.getVector(), 1);
        return new SetbackTeleportUtil.SetbackPosWithVector(res.pos(), res.vel());
    }

    public StepResult enforceAirSetbackChain(
            GrimPlayer player, Vector3d pos, Vector3dm vel, long nowMs, boolean hasExternalVelocity) {
        return enforceAirSetbackChain(player, pos, vel, nowMs, hasExternalVelocity, false);
    }

    public StepResult enforceAirSetbackChain(
            GrimPlayer player, Vector3d pos, Vector3dm vel, long nowMs,
            boolean hasExternalVelocity, boolean simulatedOneTick) {
        boolean groundedAtPos = hasGroundSupport(player, pos);
        if (hasExternalVelocity || groundedAtPos || !canApplyGravity(player, pos)) {
            reset();
            return new StepResult(pos, vel, groundedAtPos);
        }
        if (StallExemptions.getServerTps() < MIN_TPS) {
            reset();
            return new StepResult(pos, vel, false);
        }

        if (consecutiveAirSetbacks == 0
                || (validAirMovesSinceSetback > 0 && nowMs - lastActivityMs > CHAIN_WINDOW_MS)) {
            consecutiveAirSetbacks = 1;
            validAirMovesSinceSetback = 0;
            totalObservedAirTicks = simulatedOneTick ? 1 : 0;
            chainStartMs = nowMs;
            lastActivityMs = nowMs;
            pingBudgetMs = initialPingBudgetMs(player);
            lastAirSetbackY = pos.getY();
            carriedAirVelY = Math.min(0.0, vel.getY());
            return new StepResult(pos, vel, false);
        }

        if (simulatedOneTick) {
            totalObservedAirTicks++;
        }

        int totalExpected = computeTotalExpectedTicks(nowMs);
        int missingTicks = totalExpected - totalObservedAirTicks;
        boolean backToBackStall = validAirMovesSinceSetback == 0
                && !simulatedOneTick
                && (pos.getY() >= lastAirSetbackY - 0.05 || vel.getY() >= -0.003);

        if (missingTicks > 0 || backToBackStall) {
            if (vel.getY() > 0.0 && missingTicks <= 0) {
                consecutiveAirSetbacks++;
                validAirMovesSinceSetback = 0;
                lastActivityMs = nowMs;
                lastAirSetbackY = pos.getY();
                return new StepResult(pos, vel, false);
            }
            int ticks = Math.max(1, Math.min(MAX_STEP_TICKS, missingTicks));
            Vector3dm startVel = vel.clone();
            if (startVel.getY() <= 0.0) {
                startVel.setY(Math.min(startVel.getY(), carriedAirVelY));
            }
            StepResult res = stepGravity(player, pos, startVel, ticks);
            recordChainStep(res, nowMs);
            return res;
        }

        consecutiveAirSetbacks++;
        validAirMovesSinceSetback = 0;
        lastActivityMs = nowMs;
        lastAirSetbackY = pos.getY();
        carriedAirVelY = Math.min(carriedAirVelY, vel.getY());
        return new StepResult(pos, vel, false);
    }

    public SetBackData advanceIgnoredSetback(GrimPlayer player, SetBackData sb, long nowMs) {
        if (sb == null || sb.getTeleportData() == null || sb.getTeleportData().getLocation() == null) {
            return sb;
        }
        Vector3d sbPos = sb.getTeleportData().getLocation();
        if (hasGroundSupport(player, sbPos) || !canApplyGravity(player, sbPos)) {
            reset();
            return sb;
        }
        if (StallExemptions.getServerTps() < MIN_TPS) {
            return sb;
        }

        int ticks;
        if (consecutiveAirSetbacks > 0) {
            int missing = computeTotalExpectedTicks(nowMs) - totalObservedAirTicks;
            ticks = Math.max(1, Math.min(MAX_STEP_TICKS, missing));
        } else {
            long refMs = sb.getCreatedAtMs() > 0L ? sb.getCreatedAtMs() : nowMs;
            int ping = initialPingBudgetMs(player);
            ticks = Math.max(1, Math.min(MAX_STEP_TICKS, (int) (Math.max(0L, nowMs - refMs - ping) / 50L)));
            chainStartMs = refMs;
            pingBudgetMs = ping;
            totalObservedAirTicks = 0;
        }

        Vector3dm startVel = sb.getVelocity() != null ? sb.getVelocity().clone() : new Vector3dm();
        if (consecutiveAirSetbacks > 0 && startVel.getY() <= 0.0) {
            startVel.setY(Math.min(startVel.getY(), carriedAirVelY));
        }
        StepResult res = stepGravity(player, sbPos, startVel, ticks);
        recordChainStep(res, nowMs);

        SetbackTeleportUtil util = player.getSetbackTeleportUtil();
        boolean canSendVel = !player.isFlying && (util == null || util.hasAcceptedSpawnTeleport);
        Vector3dm nextVel = canSendVel ? res.vel() : null;
        TeleportData nextTp = new TeleportData(
                res.pos(), 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH),
                player.lastTransactionSent.get(), 0);
        SetBackData next = new SetBackData(nextTp, sb.getXRot(), sb.getYRot(), nextVel, sb.isVehicle(), false, nowMs);
        next.setPreSetbackSnapshot(sb.getPreSetbackSnapshot());
        return next;
    }

    public void onValidMove(GrimPlayer player) {
        onValidMove(player, System.currentTimeMillis());
    }

    public void onValidMove(GrimPlayer player, long nowMs) {
        if (consecutiveAirSetbacks == 0) return;
        Vector3d pos = new Vector3d(player.x, player.y, player.z);
        boolean externalImpulse = player.predictedVelocity != null
                && ((player.predictedVelocity.isKnockback() && !player.predictedVelocity.isSetbackKb(player))
                || player.predictedVelocity.isExplosion());
        if (player.onGround || externalImpulse || hasGroundSupport(player, pos) || !canApplyGravity(player, pos)) {
            reset();
            return;
        }

        validAirMovesSinceSetback++;
        totalObservedAirTicks++;
        lastActivityMs = nowMs;

        if (validAirMovesSinceSetback >= VALID_AIR_TICKS_TO_RESET
                && player.y < lastAirSetbackY - MIN_REAL_FALL_RESET
                && computeTotalExpectedTicks(nowMs) <= totalObservedAirTicks) {
            reset();
        }
    }

    public void reset() {
        consecutiveAirSetbacks = 0;
        validAirMovesSinceSetback = 0;
        totalObservedAirTicks = 0;
        chainStartMs = 0L;
        lastActivityMs = 0L;
        pingBudgetMs = 0;
        lastAirSetbackY = 0.0;
        carriedAirVelY = 0.0;
    }

    private void recordChainStep(StepResult res, long nowMs) {
        if (res.hitGround()) {
            reset();
            return;
        }
        consecutiveAirSetbacks++;
        validAirMovesSinceSetback = 0;
        totalObservedAirTicks += res.stepsApplied();
        lastActivityMs = nowMs;
        lastAirSetbackY = res.pos().getY();
        carriedAirVelY = Math.min(0.0, res.vel().getY());
    }

    private int computeTotalExpectedTicks(long nowMs) {
        long effective = Math.max(0L, nowMs - chainStartMs - pingBudgetMs);
        return (int) Math.min(Integer.MAX_VALUE, effective / 50L);
    }

    private static int initialPingBudgetMs(GrimPlayer player) {
        int txPing = Math.max(0, player.getTransactionPing());
        return Math.min(txPing, MAX_CHAIN_PING_BUDGET_MS);
    }

    private static boolean isHazardousAt(GrimPlayer player, double x, double y, double z) {
        if (StallExemptions.isInStuckBlockAt(player, x, y, z)) return true;
        if (StallExemptions.isClimbableAt(player, x, y, z)) return true;
        SimpleCollisionBox box = GetBoundingBox.getPlayerBoundingBox(player, x, y, z);
        if (StallExemptions.isBoxInWater(player, box)
                || StallExemptions.isBoxInLava(player, box)
                || StallExemptions.isNearHoneyWallAt(player, box)) {
            return true;
        }
        return player.compensatedWorld != null
                && player.compensatedWorld.isNearHardEntity(box.copy().expand(0.1, 0.2, 0.1));
    }

    static boolean hasGroundSupport(GrimPlayer player, Vector3d position) {
        SimpleCollisionBox feet = GetBoundingBox.getBoundingBoxFromPosAndSize(
                player, position.getX(), position.getY(), position.getZ(), player.pose.width, 0);
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        Collisions.getCollisionBoxes(player, feet.copy().expandMin(0, -GROUND_PROBE, 0), boxes, false);
        for (SimpleCollisionBox box : boxes) {
            if (box.collideY(feet, -GROUND_PROBE) != -GROUND_PROBE) {
                return true;
            }
        }
        return false;
    }
}
