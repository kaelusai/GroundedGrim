package ac.grim.grimac.predictionengine.predictions;

import ac.grim.grimac.checks.impl.movement.NoSlow;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.predictions.input.Input;
import ac.grim.grimac.predictionengine.predictions.input.InputTransformer;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.IndexedVector3d;
import ac.grim.grimac.utils.data.Triple;
import ac.grim.grimac.utils.data.VectorData;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.nmsutil.StuckSpeed;
import org.jetbrains.annotations.Nullable;

/**
 * Tracks the best non-Flip_Use_Item candidate c* during PredictionEngine.doPredictions
 * without per-candidate allocations, then lazily evaluates one post-collision unslowed
 * counterfactual vector d = collide(base + raw * 1.0) - collide(base + raw * m) to
 * compute the directional NoSlow projection eff and expected gain |d|.
 */
final class NoSlowPredictionAnalyzer {
    private static final double Y_MATCH_EPS = 1e-3;
    private static final double Y_TIE_EPS = 1e-5;
    private static final double MIN_GAIN_EPS = 1e-9;

    private final PredictionEngine engine;
    private final GrimPlayer player;
    private final float speed;
    private final Vector3dm originalClientVel;

    private VectorData bestCandidate;
    private Vector3dm bestOutputVel;
    private Vector3dm bestPrimaryPush;
    private double bestDy = Double.MAX_VALUE;
    private double bestHorizDistSq = Double.MAX_VALUE;

    private NoSlowPredictionAnalyzer(PredictionEngine engine, GrimPlayer player, float speed, Vector3dm originalClientVel) {
        this.engine = engine;
        this.player = player;
        this.speed = speed;
        this.originalClientVel = originalClientVel;
    }

    static @Nullable NoSlowPredictionAnalyzer createIfActive(
            PredictionEngine engine, GrimPlayer player, float speed, Vector3dm originalClientVel) {
        if (!player.packetStateData.isSlowedByUsingItem()
                || player.inVehicle()
                || player.isGliding
                || player.wasGliding
                || player.checkManager == null
                || player.checkManager.getNoSlow() == null) {
            return null;
        }
        return new NoSlowPredictionAnalyzer(engine, player, speed, originalClientVel);
    }

    boolean couldImprove(VectorData candidate, Vector3dm theoreticalResult, Vector3dm actualMovement) {
        if (candidate.isFlipItem() || !candidate.hasInput) {
            return false;
        }
        if (bestCandidate == null) {
            return true;
        }
        double theoDy = Math.abs(theoreticalResult.getY() - actualMovement.getY());
        if (bestDy > Y_MATCH_EPS) {
            return theoDy <= bestDy + Y_TIE_EPS;
        }
        if (theoDy > Y_MATCH_EPS) {
            return false;
        }
        double dx = theoreticalResult.getX() - actualMovement.getX();
        double dz = theoreticalResult.getZ() - actualMovement.getZ();
        return (dx * dx + dz * dz) < bestHorizDistSq;
    }

    void consider(VectorData candidate, Vector3dm outputVel, Vector3dm realPrimaryPush, Vector3dm actualMovement) {
        if (candidate.isFlipItem() || !candidate.hasInput) {
            return;
        }
        double dy = Math.abs(outputVel.getY() - actualMovement.getY());
        double dx = outputVel.getX() - actualMovement.getX();
        double dz = outputVel.getZ() - actualMovement.getZ();
        double horizDistSq = dx * dx + dz * dz;

        if (isBetter(dy, horizDistSq)) {
            bestCandidate = candidate;
            bestOutputVel = outputVel;
            bestPrimaryPush = realPrimaryPush;
            bestDy = dy;
            bestHorizDistSq = horizDistSq;
        }
    }

    boolean shouldKeepSearching(@Nullable VectorData bestCollisionVel) {
        return bestCollisionVel != null && bestCollisionVel.isFlipItem();
    }

    void finish(VectorData bestCollisionVel, SimpleCollisionBox originalBB, SimpleCollisionBox pointThreeBB) {
        NoSlow noSlow = player.checkManager.getNoSlow();
        if (noSlow == null) {
            return;
        }
        if (bestCandidate == null || isElytraWinner(bestCollisionVel)) {
            noSlow.handlePredictionAnalysis(0.0, 0.0);
            return;
        }
        if (bestCandidate.rawStrafe == 0 && bestCandidate.rawForward == 0) {
            noSlow.handlePredictionAnalysis(0.0, 0.0);
            return;
        }

        Vector3dm base = findBaseVector(bestCandidate);
        if (base == null) {
            noSlow.handlePredictionAnalysis(0.0, 0.0);
            return;
        }

        Vector3dm unslowedPreCollision = computePreCollisionVector(base, false);
        Vector3dm slowedPreCollision = computePreCollisionVector(base, true);
        double preDx = unslowedPreCollision.getX() - slowedPreCollision.getX();
        double preDz = unslowedPreCollision.getZ() - slowedPreCollision.getZ();
        if (preDx * preDx + preDz * preDz <= MIN_GAIN_EPS * MIN_GAIN_EPS) {
            noSlow.handlePredictionAnalysis(0.0, 0.0);
            return;
        }

        // Apply the same starting-velocity uncertainty shift that c* received before colliding.
        double shiftX = bestPrimaryPush.getX() - bestCandidate.vector.getX();
        double shiftY = bestPrimaryPush.getY() - bestCandidate.vector.getY();
        double shiftZ = bestPrimaryPush.getZ() - bestCandidate.vector.getZ();
        Vector3dm unslowedPush = new Vector3dm(
                unslowedPreCollision.getX() + shiftX,
                unslowedPreCollision.getY() + shiftY,
                unslowedPreCollision.getZ() + shiftZ);

        Vector3dm unslowedOutputVel = collideCounterfactual(unslowedPush, originalBB, pointThreeBB);

        double gainX = unslowedOutputVel.getX() - bestOutputVel.getX();
        double gainZ = unslowedOutputVel.getZ() - bestOutputVel.getZ();
        double rawGain = Math.hypot(gainX, gainZ);
        if (rawGain <= MIN_GAIN_EPS) {
            noSlow.handlePredictionAnalysis(0.0, 0.0);
            return;
        }

        double residualX = player.actualMovement.getX() - bestOutputVel.getX();
        double residualZ = player.actualMovement.getZ() - bestOutputVel.getZ();
        double rawEff = Math.max(0.0, (residualX * gainX + residualZ * gainZ) / rawGain);
        double eff = player.uncertaintyHandler.reduceNoSlowOffset(rawEff);
        double effectiveGain = adjustGainForStuckUncertainty(rawGain);

        noSlow.handlePredictionAnalysis(eff, effectiveGain);
    }

    private boolean isBetter(double dy, double horizDistSq) {
        if (bestCandidate == null) {
            return true;
        }
        boolean candidateMatchesY = dy <= Y_MATCH_EPS;
        boolean bestMatchesY = bestDy <= Y_MATCH_EPS;
        if (candidateMatchesY != bestMatchesY) {
            return candidateMatchesY;
        }
        if (candidateMatchesY) {
            if (horizDistSq != bestHorizDistSq) {
                return horizDistSq < bestHorizDistSq;
            }
            return dy < bestDy;
        }
        if (Math.abs(dy - bestDy) > Y_TIE_EPS) {
            return dy < bestDy;
        }
        return horizDistSq < bestHorizDistSq;
    }

    private static boolean isElytraWinner(@Nullable VectorData bestCollisionVel) {
        if (bestCollisionVel == null) {
            return false;
        }
        VectorData pre = bestCollisionVel.preUncertainty;
        return (pre != null && pre.vectorType == VectorData.VectorType.ElytraTravel)
                || (bestCollisionVel.lastVector != null && bestCollisionVel.lastVector.vectorType == VectorData.VectorType.ElytraTravel);
    }

    private static @Nullable Vector3dm findBaseVector(VectorData candidate) {
        VectorData cursor = candidate;
        while (cursor != null) {
            if (cursor.vectorType == VectorData.VectorType.InputResult) {
                return cursor.lastVector != null ? cursor.lastVector.vector : null;
            }
            cursor = cursor.lastVector;
        }
        return null;
    }

    private Vector3dm computePreCollisionVector(Vector3dm base, boolean slowedByUsingItem) {
        InputTransformer<?> transformer = InputTransformer.getTransformer(player);
        Input input = transformer.transformInputsToVector(
                player, bestCandidate.rawStrafe, bestCandidate.rawForward, slowedByUsingItem, bestCandidate.slowMovement);
        Vector3dm accel = transformer.getMovementResultFromInput(player, input, speed, player.yaw);
        Vector3dm vec = base.clone().add(accel);
        IndexedVector3d stuck = bestCandidate.stuckSpeedMultiplier;
        if (stuck != null && stuck != StuckSpeed.NONE) {
            vec.multiply(stuck);
        }
        return engine.handleOnClimbable(vec, player);
    }

    private Vector3dm collideCounterfactual(Vector3dm unslowedPush, SimpleCollisionBox originalBB, SimpleCollisionBox pointThreeBB) {
        SimpleCollisionBox savedBB = player.boundingBox;
        player.boundingBox = bestCandidate.isZeroPointZeroThree() ? pointThreeBB : originalBB;
        try {
            Triple<Vector3dm, Vector3dm, Vector3dm> output = engine.doSeekingWallCollisions(
                    player, unslowedPush, originalClientVel, bestCandidate);
            return PredictionEngine.clampMovementToHardBorder(player, output.second());
        } finally {
            player.boundingBox = savedBB;
        }
    }

    private double adjustGainForStuckUncertainty(double rawGain) {
        if (!player.uncertaintyHandler.shouldSimulateStuckSpeed) {
            return rawGain;
        }
        IndexedVector3d candidateStuck = bestCandidate.stuckSpeedMultiplier;
        double candidateStuckX = candidateStuck != null ? candidateStuck.getX() : 1.0;
        double maxStuckX = 1.0;
        if (player.stuckSpeedMultiplier != null) {
            maxStuckX = Math.max(maxStuckX, player.stuckSpeedMultiplier.getX());
        }
        int mask = player.uncertaintyHandler.stuckSpeedMultiplierMask;
        for (IndexedVector3d option : StuckSpeed.POSSIBILITIES) {
            if ((mask & option.getIndex()) != 0) {
                maxStuckX = Math.max(maxStuckX, option.getX());
            }
        }
        if (candidateStuckX > 1e-6 && maxStuckX > candidateStuckX) {
            return rawGain * (maxStuckX / candidateStuckX);
        }
        return rawGain;
    }
}
