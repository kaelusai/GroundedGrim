package ac.grim.grimac.predictionengine;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.data.PreSetbackSnapshot;
import ac.grim.grimac.utils.data.SetBackData;

/**
 * Isolates post-teleport prediction state from spoofed blocked ticks without
 * disturbing vanilla-preserved fields on legitimate plugin teleports.
 */
public final class TeleportStateReset {
    private TeleportStateReset() {
    }

    public static void restorePreSetback(GrimPlayer player, SetBackData setback) {
        if (player.inVehicle() || setback == null || setback.isPlugin()) {
            return;
        }
        PreSetbackSnapshot snapshot = setback.getPreSetbackSnapshot();
        if (snapshot != null) {
            snapshot.restore(player);
        }
    }

    public static void resetOnAbsoluteTeleport(GrimPlayer player) {
        if (player.inVehicle()) {
            return;
        }

        player.lastWasClimbing = 0;
        player.canSwimHop = false;
        player.packetStateData.tickEndsSinceBaseTick = 2;

        UncertaintyHandler uncertainty = player.uncertaintyHandler;
        uncertainty.onGroundUncertain = false;
        uncertainty.lastPacketWasGroundPacket = false;
        uncertainty.lastMovementWasZeroPointZeroThree = false;
        uncertainty.wasZeroPointThreeVertically = false;
        uncertainty.lastMovementWasUnknown003VectorReset = false;
        uncertainty.couldHaveHiddenStuckReset = false;
        uncertainty.isStepMovement = false;
        uncertainty.isSteppingOnSlime = false;
        uncertainty.wasSteppingOnSlime = false;
        uncertainty.thisTickSlimeBlockUncertainty = 0;
        uncertainty.nextTickSlimeBlockUncertainty = 0;
        uncertainty.isSteppingOnBouncyBlock = false;
        uncertainty.wasSteppingOnBouncyBlock = false;
        uncertainty.isSteppingOnIce = false;
        uncertainty.isSteppingOnHoney = false;
        uncertainty.isSteppingNearBubbleColumn = false;
        uncertainty.isSteppingNearScaffolding = false;
        uncertainty.isSteppingNearShulker = false;
        uncertainty.isNearGlitchyBlock = false;
        uncertainty.isOrWasNearGlitchyBlock = false;
        uncertainty.xNegativeUncertainty = 0;
        uncertainty.xPositiveUncertainty = 0;
        uncertainty.yNegativeUncertainty = 0;
        uncertainty.yPositiveUncertainty = 0;
        uncertainty.zNegativeUncertainty = 0;
        uncertainty.zPositiveUncertainty = 0;
        uncertainty.pushRange = new EntityPushSimulator.PushRange();

        uncertainty.stuckOnEdge.expire();
        uncertainty.lastStuckNorth.expire();
        uncertainty.lastStuckSouth.expire();
        uncertainty.lastStuckWest.expire();
        uncertainty.lastStuckEast.expire();
        uncertainty.lastHardCollidingLerpingEntity.expire();
        uncertainty.lastShulkerBoxNearby.expire();
        uncertainty.lastPushableNear.expire();
        uncertainty.lastTouchingWater.expire();

        uncertainty.collidingEntities.clear();
        uncertainty.collidingEntities.add(0);
        uncertainty.riptideEntities.clear();
        uncertainty.riptideEntities.add(0);
        uncertainty.pistonX.clear();
        uncertainty.pistonX.add(0d);
        uncertainty.pistonY.clear();
        uncertainty.pistonY.add(0d);
        uncertainty.pistonZ.clear();
        uncertainty.pistonZ.add(0d);
        if (uncertainty.slimePistonBounces != null) {
            uncertainty.slimePistonBounces.clear();
        }

        SneakingEstimator sneaking = player.checkManager != null ? player.checkManager.get(SneakingEstimator.class) : null;
        if (sneaking != null) {
            sneaking.reset();
        }
        if (player.pointThreeEstimator != null) {
            player.pointThreeEstimator.resetOnTeleport();
        }
    }
}
