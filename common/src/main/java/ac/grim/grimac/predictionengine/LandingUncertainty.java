package ac.grim.grimac.predictionengine;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.data.VectorData;
import ac.grim.grimac.utils.nmsutil.BlockProperties;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;

public final class LandingUncertainty {

    private LandingUncertainty() {
    }

    /**
     * Computes the upper Y bound for {@link UncertaintyHandler#BOX_LANDING}.
     * In normal air, landing during a hidden 0.03 tick still applies one tick of gravity and air drag
     * on the next tick, so capping to post-landing gravity (plus the client movement threshold) closes
     * sub-threshold micro-lift ground criticals without falsing fluids, climbables, honey, or stuck blocks.
     */
    public static double computeUpperBound(GrimPlayer player, VectorData vector, boolean isElytraCandidate,
                                           double bounceY, double currentMaxY) {
        if (bounceY > 0.0 || !canClampLandingGravity(player, vector, isElytraCandidate)) {
            return Math.max(currentMaxY, bounceY);
        }

        double postLandingY = -BlockProperties.getEffectiveGravity(player, 0.0)
                * BlockProperties.getModifiedAirDrag(0.98F, player);
        double minMovement = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_9) ? 0.003D : 0.005D;
        if (Math.abs(postLandingY) < minMovement) {
            postLandingY = 0.0;
        }

        double landingCap = Math.min(0.0, postLandingY + player.getMovementThreshold());
        return Math.max(currentMaxY, landingCap);
    }

    static boolean canClampLandingGravity(GrimPlayer player, VectorData vector, boolean isElytraCandidate) {
        return player.hasGravity
                && !player.inVehicle()
                && !player.isFlying
                && !isElytraCandidate
                && !player.isGliding
                && !player.wasGliding
                && !player.wasTouchingWater
                && !player.wasTouchingLava
                && !player.uncertaintyHandler.isSteppingNearBubbleColumn
                && !player.isClimbing
                && !player.pointThreeEstimator.isNearClimbable()
                && !player.uncertaintyHandler.isSteppingOnHoney
                && player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.LEVITATION).isEmpty()
                && vector.stuckSpeedMultiplier.getY() >= 0.99;
    }
}
