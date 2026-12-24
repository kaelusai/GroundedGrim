package ac.grim.grimac.predictionengine;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.VectorData;
import ac.grim.grimac.utils.math.Vector3dm;

/**
 * Keeps elytra transition allowances from compounding through 0.99 horizontal drag.
 */
public final class ElytraUncertainty {
    private static final int GLIDE_TOGGLE_COOLDOWN_TICKS = 10;
    private static final double GLIDE_LAUNCH_UPWARD_BONUS_Y = 0.45;
    private static final double ELYTRA_GROUND_DECEL_CAP = 0.2;
    private static final double ELYTRA_GROUND_DECEL_Y_SCALE = 0.15;
    private static final double ELYTRA_DRAG_HORIZONTAL = 0.99F;

    private ElytraUncertainty() {
    }

    public static boolean isElytraCandidate(boolean isElytraFlight, VectorData vector) {
        return isElytraFlight || vector.vectorType == VectorData.VectorType.ElytraTravel;
    }

    public static boolean usedElytraPhysics(GrimPlayer player) {
        if (player.isGliding) return true;
        VectorData candidate = player.predictedVelocity != null ? player.predictedVelocity.lastVector : null;
        return candidate != null && candidate.vectorType == VectorData.VectorType.ElytraTravel;
    }

    // Covers a single metadata split after glide-end without reopening DualState once Normal takes over.
    public static boolean shouldUseDualState(GrimPlayer player) {
        if (player.wasGliding) return true;
        UncertaintyHandler uncertainty = player.uncertaintyHandler;
        return uncertainty.lastDualStateChoseElytra && uncertainty.lastGlidingChange.hasOccurredSince(1);
    }

    public static void recordGlideStateChange(GrimPlayer player) {
        UncertaintyHandler uncertainty = player.uncertaintyHandler;
        uncertainty.allowGlideToggleOffsetReduction = !uncertainty.lastGlidingChange.hasOccurredSince(GLIDE_TOGGLE_COOLDOWN_TICKS);
        uncertainty.lastGlidingChange.reset();
        uncertainty.lastDualStateChoseElytra = false;
    }

    // Mace Wind Burst and wind-charge launches on glide-start only add upward velocity.
    public static void applyGlideLaunchUncertainty(GrimPlayer player, Vector3dm maxVector) {
        UncertaintyHandler uncertainty = player.uncertaintyHandler;
        boolean recentImpulse = uncertainty.lastExplosionOrKb.hasOccurredSince(2)
                || player.likelyExplosions != null || player.firstBreadExplosion != null
                || player.likelyKB != null || player.firstBreadKB != null;
        if (!player.isGliding
                || (!player.onGround && !player.lastOnGround)
                || !uncertainty.lastGlidingChange.hasOccurredSince(2)
                || !recentImpulse) {
            return;
        }
        uncertainty.boxTermScratch[UncertaintyHandler.TERM_GLIDE_LAUNCH] = GLIDE_LAUNCH_UPWARD_BONUS_Y;
        maxVector.setY(maxVector.getY() + GLIDE_LAUNCH_UPWARD_BONUS_Y);
    }

    /**
     * Ground contact while firework-boosted can suppress dive-to-horizontal conversion
     * (slowing the client toward zero) and stop vertical velocity, but never accelerates outward.
     */
    public static void applyElytraGroundFireworkBounds(GrimPlayer player, VectorData vector,
                                                       Vector3dm minVector, Vector3dm maxVector,
                                                       boolean isElytraFlight) {
        if (!isElytraFlight
                || !vector.isFireworkBoost()
                || (!player.lastOnGround && !player.onGround)
                || player.uncertaintyHandler.fireworksBox == null) {
            return;
        }

        player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_ELYTRA_GROUND;
        double y = vector.vector.getY();
        if (y < 0) {
            double decel = Math.min(ELYTRA_GROUND_DECEL_CAP, Math.abs(y) * ELYTRA_GROUND_DECEL_Y_SCALE);
            double x = vector.vector.getX();
            if (x > 0) {
                minVector.setX(Math.min(minVector.getX(), Math.max(0, minVector.getX() - decel)));
            } else if (x < 0) {
                maxVector.setX(Math.max(maxVector.getX(), Math.min(0, maxVector.getX() + decel)));
            }
            double z = vector.vector.getZ();
            if (z > 0) {
                minVector.setZ(Math.min(minVector.getZ(), Math.max(0, minVector.getZ() - decel)));
            } else if (z < 0) {
                maxVector.setZ(Math.max(maxVector.getZ(), Math.min(0, maxVector.getZ() + decel)));
            }
            maxVector.setY(Math.max(maxVector.getY(), 0));
        } else if (y > 0) {
            minVector.setY(Math.min(minVector.getY(), 0));
        }
    }

    /**
     * Hidden sneak-edge velocity replaces a zeroed velocity rather than adding onto an
     * already-moving glider, preventing exponential velocity doubling across ledges.
     */
    public static void applyHiddenSneakVelocity(SimpleCollisionBox box, SimpleCollisionBox hiddenSneak,
                                                boolean isElytraCandidate) {
        if (isElytraCandidate) {
            if (hiddenSneak.minX < 0) box.minX = Math.min(box.minX, hiddenSneak.minX * ELYTRA_DRAG_HORIZONTAL);
            if (hiddenSneak.minZ < 0) box.minZ = Math.min(box.minZ, hiddenSneak.minZ * ELYTRA_DRAG_HORIZONTAL);
            if (hiddenSneak.maxX > 0) box.maxX = Math.max(box.maxX, hiddenSneak.maxX * ELYTRA_DRAG_HORIZONTAL);
            if (hiddenSneak.maxZ > 0) box.maxZ = Math.max(box.maxZ, hiddenSneak.maxZ * ELYTRA_DRAG_HORIZONTAL);
        } else {
            box.minX += hiddenSneak.minX;
            box.minZ += hiddenSneak.minZ;
            box.maxX += hiddenSneak.maxX;
            box.maxZ += hiddenSneak.maxZ;
        }
    }

    // Applied in reduceOffset instead of the velocity box so toggle leniency never feeds clientVelocity.
    public static double glideToggleOffsetReduction(UncertaintyHandler uncertainty) {
        if (!uncertainty.allowGlideToggleOffsetReduction || !uncertainty.lastGlidingChange.hasOccurredSince(1)) {
            return 0;
        }
        return uncertainty.lastGlidingChange.getTicksSince() == 0 ? 0.06 : 0.03;
    }

    public static double elytraPushableOffsetReduction(UncertaintyHandler uncertainty, boolean isElytraFlight) {
        if (!isElytraFlight || !uncertainty.pushRange.isEmpty() || !uncertainty.lastPushableNear.hasOccurredSince(1)) {
            return 0;
        }
        return 0.05;
    }
}
