package ac.grim.grimac.predictionengine.predictions;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.BlockPush;
import ac.grim.grimac.predictionengine.ElytraUncertainty;
import ac.grim.grimac.predictionengine.EntityPushSimulator;
import ac.grim.grimac.predictionengine.LandingUncertainty;
import ac.grim.grimac.predictionengine.SneakingEstimator;
import ac.grim.grimac.predictionengine.UncertaintyHandler;
import ac.grim.grimac.predictionengine.movementtick.MovementTickerPlayer;
import ac.grim.grimac.predictionengine.predictions.input.Input;
import ac.grim.grimac.predictionengine.predictions.input.InputTransformer;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.IndexedVector3d;
import ac.grim.grimac.utils.data.KnownInput;
import ac.grim.grimac.utils.data.Triple;
import ac.grim.grimac.utils.data.VectorData;
import ac.grim.grimac.utils.latency.CompensatedFireworks;
import ac.grim.grimac.utils.math.GrimMath;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.math.VectorUtils;
import ac.grim.grimac.utils.nmsutil.BlockProperties;
import ac.grim.grimac.utils.nmsutil.Collisions;
import ac.grim.grimac.utils.nmsutil.GetBoundingBox;
import ac.grim.grimac.utils.nmsutil.JumpPower;
import ac.grim.grimac.utils.nmsutil.ReachUtils;
import ac.grim.grimac.utils.nmsutil.Riptide;
import ac.grim.grimac.utils.nmsutil.StuckSpeed;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public class PredictionEngine {

    public static Vector3dm clampMovementToHardBorder(GrimPlayer player, Vector3dm outputVel) {
        // TODO: Reimplement
        return outputVel;
    }

    public void guessBestMovement(float speed, GrimPlayer player) {
        Set<VectorData> init = fetchPossibleStartTickVectors(player);

        if (player.uncertaintyHandler.influencedByBouncyBlock()) {
            for (VectorData data : init) {
                // Try to get the vector as close to zero as possible to give the best chance at 0.03...
                Vector3dm toZeroVec = new PredictionEngine().handleStartingVelocityUncertainty(player, data, new Vector3dm(0, -1000000000, 0)); // Downwards without overflow risk

                player.uncertaintyHandler.nextTickSlimeBlockUncertainty = Math.max(Math.abs(toZeroVec.getY()), player.uncertaintyHandler.nextTickSlimeBlockUncertainty);
            }
        }

        player.updateVelocityMovementSkipping();
        player.couldSkipTick = player.couldSkipTick || player.pointThreeEstimator.determineCanSkipTick(speed, init);

        // Remember, we must always try to predict explosions or knockback
        // If the player didn't skip their tick... then we can do predictions
        //
        // Although this may lead to bypasses, it will be better to just use the predictions
        // which sustain the last player's tick speed...
        // Nothing in the air can really be skipped, so that's off the table (flight, actual knockback, etc)
        //
        // Remember, we don't have to detect 100% of cheats, if the cheats we don't detect are a disadvantage
        // We didn't apply inputs yet because it would mess up the 0.03 detection!
        List<VectorData> possibleVelocities = applyInputsToVelocityPossibilities(player, init, speed);

        // If the player took knockback or explosions, we must do predictions to check their offset
        if (player.couldSkipTick) {
            addZeroPointThreeToPossibilities(speed, player, possibleVelocities);
        }

        // Finally, this was not 0.03 or small movements, so we can attempt to predict it.
        Vector3dm beforeCollisionMovement = doPredictions(player, possibleVelocities, speed);

        // Client velocity - before collision and carried into the next tick
        // Predicted velocity - after collision and not carried into the next tick
        player.preMoveY = beforeCollisionMovement.getY();
        // Stopped by a ceiling the start got lowered to 0, but the client was still going up
        if (player.pointThreeEstimator.isHeadHitter() && player.actualMovement.getY() == 0) {
            player.preMoveY = player.predictedVelocity.preUncertainty.vector.getY();
        }
        new MovementTickerPlayer(player).move(beforeCollisionMovement, player.predictedVelocity.vector);
        endOfTick(player, player.gravity);
    }

    private Vector3dm doPredictions(GrimPlayer player, List<VectorData> possibleVelocities, float speed) {
        // Computers are actually really fast at sorting, I don't see sorting as a problem
        possibleVelocities.sort((a, b) -> sortVectorData(a, b, player));

        player.checkManager.get(SneakingEstimator.class).storePossibleVelocities(possibleVelocities, speed);

        double bestInput = Double.MAX_VALUE;

        VectorData bestCollisionVel = null;
        Vector3dm beforeCollisionMovement = null;
        Vector3dm realBeforeCollisionMovement = null;
        Vector3dm originalClientVel = player.clientVelocity.clone();

        SimpleCollisionBox originalBB = player.boundingBox;
        // 0.03 doesn't exist with vehicles, thank god
        // 1.13+ clients have stupid poses that desync because mojang brilliantly removed the idle packet in 1.9
        SimpleCollisionBox pointThreeThanksMojang = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_13)
                ? GetBoundingBox.getBoundingBoxFromPosAndSize(player, player.lastX, player.lastY, player.lastZ, 0.6f, 0.6f)
                : originalBB;

        player.skippedTickInActualMovement = false;

        NoSlowPredictionAnalyzer noSlowAnalyzer = NoSlowPredictionAnalyzer.createIfActive(this, player, speed, originalClientVel);
        float stepUpHeight = player.getMaxUpStep();
        boolean bestCandidateDidStep = false;
        try {
            for (VectorData clientVelAfterInput : possibleVelocities) {
                Vector3dm primaryPushMovement = handleStartingVelocityUncertainty(player, clientVelAfterInput, player.actualMovement);
                player.uncertaintyHandler.stashBoxTerms(clientVelAfterInput.vector, primaryPushMovement);

                Vector3dm bestTheoreticalCollisionResult = VectorUtils.cutBoxToVector(player.actualMovement, new SimpleCollisionBox(0, Math.min(0, primaryPushMovement.getY()), 0, primaryPushMovement.getX(), Math.max(stepUpHeight, primaryPushMovement.getY()), primaryPushMovement.getZ()).sort());
                // Check if this vector could ever possible beat the last vector in terms of accuracy
                // This is quite a good optimization :)
                if (bestTheoreticalCollisionResult.distanceSquared(player.actualMovement) > bestInput
                        && !clientVelAfterInput.isKnockback()
                        && !clientVelAfterInput.isExplosion()
                        && (noSlowAnalyzer == null || !noSlowAnalyzer.couldImprove(clientVelAfterInput, bestTheoreticalCollisionResult, player.actualMovement))) {
                    continue;
                }

                if (clientVelAfterInput.isZeroPointZeroThree()) {
                    player.boundingBox = pointThreeThanksMojang;
                } else {
                    player.boundingBox = originalBB;
                }

                // Returns pair of primary push movement, and then outputvel
                player.uncertaintyHandler.isStepMovement = false;
                Triple<Vector3dm, Vector3dm, Vector3dm> output = doSeekingWallCollisions(player, primaryPushMovement, originalClientVel, clientVelAfterInput);
                boolean candidateStepped = player.uncertaintyHandler.isStepMovement;
                primaryPushMovement = output.first();
                Vector3dm realPrimaryPushMovement = output.third();
                Vector3dm outputVel = clampMovementToHardBorder(player, output.second());

                double resultAccuracy = outputVel.distanceSquared(player.actualMovement);

                // Check if this possiblity is zero point zero three and is "close enough" to the player's actual movement
                if (clientVelAfterInput.isZeroPointZeroThree() && resultAccuracy < 0.001 * 0.001) {
                    player.skippedTickInActualMovement = true;
                }

                double reducedOffset = 0;
                if (clientVelAfterInput.isKnockback() || clientVelAfterInput.isExplosion()) {
                    reducedOffset = player.uncertaintyHandler.reduceOffset(Math.sqrt(resultAccuracy));
                }

                if (clientVelAfterInput.isKnockback()) {
                    player.checkManager.getKnockbackHandler().handlePredictionAnalysis(reducedOffset);
                }

                if (clientVelAfterInput.isExplosion()) {
                    player.checkManager.getExplosionHandler().handlePredictionAnalysis(reducedOffset);
                }

                // This allows us to always check the percentage of knockback taken
                // A player cannot simply ignore knockback without us measuring how off it was
                //
                // Exempt if the player
                if ((clientVelAfterInput.isKnockback() || clientVelAfterInput.isExplosion()) && !clientVelAfterInput.isZeroPointZeroThree()) {
                    boolean wasVelocityPointThree = player.pointThreeEstimator.determineCanSkipTick(speed, new HashSet<>(Collections.singletonList(clientVelAfterInput)));

                    if (clientVelAfterInput.isKnockback()) {
                        player.checkManager.getKnockbackHandler().setPointThree(wasVelocityPointThree);
                    }
                    if (clientVelAfterInput.isExplosion()) {
                        player.checkManager.getExplosionHandler().setPointThree(wasVelocityPointThree);
                    }
                }

                if (noSlowAnalyzer != null) {
                    noSlowAnalyzer.consider(clientVelAfterInput, outputVel, realPrimaryPushMovement, player.actualMovement);
                }

                if (player.checkManager.getKnockbackHandler().shouldIgnoreForPrediction(clientVelAfterInput) ||
                        player.checkManager.getExplosionHandler().shouldIgnoreForPrediction(clientVelAfterInput)) {
                    continue;
                }

                if (resultAccuracy < bestInput) {
                    bestCollisionVel = clientVelAfterInput.returnNewModified(outputVel, VectorData.VectorType.BestVelPicked);
                    bestCollisionVel.preUncertainty = clientVelAfterInput;
                    player.uncertaintyHandler.commitBoxTerms();
                    beforeCollisionMovement = primaryPushMovement;
                    realBeforeCollisionMovement = realPrimaryPushMovement;
                    bestCandidateDidStep = candidateStepped;

                    // We basically want to avoid falsing ground spoof, try to find a vector that works
                    player.uncertaintyHandler.isStepMovement = candidateStepped;
                    if (player.wouldCollisionResultFlagGroundSpoof(primaryPushMovement.getY(), bestCollisionVel.vector.getY()))
                        resultAccuracy += 0.0001 * 0.0001;

                    bestInput = resultAccuracy;
                }

                // Close enough, there's no reason to continue our predictions (if either kb or explosion will flag, continue searching)
                if (bestInput < 1e-5 * 1e-5
                        && !player.checkManager.getKnockbackHandler().wouldFlag()
                        && !player.checkManager.getExplosionHandler().wouldFlag()
                        && (noSlowAnalyzer == null || !noSlowAnalyzer.shouldKeepSearching(bestCollisionVel))) {
                    break;
                }
            }
        } finally {
            player.boundingBox = originalBB;
        }

        Objects.requireNonNull(bestCollisionVel, "bestCollisionVel");
        Objects.requireNonNull(beforeCollisionMovement, "beforeCollisionMovement");
        Objects.requireNonNull(realBeforeCollisionMovement, "realBeforeCollisionMovement");

        if (noSlowAnalyzer != null) {
            noSlowAnalyzer.finish(bestCollisionVel, originalBB, pointThreeThanksMojang);
        }

        player.clientVelocity = realBeforeCollisionMovement.clone();
        player.predictedVelocity = bestCollisionVel; // Set predicted vel to get the vector types later in the move method
        player.uncertaintyHandler.isStepMovement = bestCandidateDidStep;
        player.stuckSpeedMultiplier = bestCollisionVel.stuckSpeedMultiplier;

        // If the closest vector is 0.03, consider it 0.03.
        if (player.predictedVelocity.isZeroPointZeroThree()) {
            player.skippedTickInActualMovement = true;
        }

        return beforeCollisionMovement;
    }

    Triple<Vector3dm, Vector3dm, Vector3dm> doSeekingWallCollisions(GrimPlayer player, Vector3dm primaryPushMovement, Vector3dm originalClientVel, VectorData clientVelAfterInput) {
        boolean vehicleKB = player.inVehicle() && clientVelAfterInput.isKnockback() && clientVelAfterInput.vector.getY() == 0;
        // Extra collision epsilon required for vehicles to be accurate
        double xAdditional = Math.signum(primaryPushMovement.getX()) * SimpleCollisionBox.COLLISION_EPSILON;
        // The server likes sending y=0 kb "lifting" the player off the ground.
        // The client doesn't send the vehicles onGround status, so we can't check for ground like normal.
        double yAdditional = vehicleKB ? 0 : (player.inVehicle() ? Math.signum(primaryPushMovement.getY()) : (primaryPushMovement.getY() > 0 ? 1 : -1))
                * SimpleCollisionBox.COLLISION_EPSILON;
        double zAdditional = Math.signum(primaryPushMovement.getZ()) * SimpleCollisionBox.COLLISION_EPSILON;

        // Expand by the collision epsilon to test if the player collided with a block (as this resets the velocity in that direction)
        double testX = primaryPushMovement.getX() + xAdditional;
        double testY = primaryPushMovement.getY() + yAdditional;
        double testZ = primaryPushMovement.getZ() + zAdditional;
        Vector3dm testPrimaryPushMovement = new Vector3dm(testX, testY, testZ);

        Vector3dm outputVel = Collisions.collide(player, testPrimaryPushMovement.getX(), testPrimaryPushMovement.getY(), testPrimaryPushMovement.getZ(), originalClientVel.getY(), clientVelAfterInput);

        if (testX == outputVel.getX()) { // the player didn't have X collision, don't ruin offset by collision epsilon
            testPrimaryPushMovement.setX(testPrimaryPushMovement.getX() - xAdditional);
            outputVel.setX(outputVel.getX() - xAdditional);
        }

        if (testY == outputVel.getY()) { // the player didn't have Y collision, don't ruin offset by collision epsilon
            testPrimaryPushMovement.setY(testPrimaryPushMovement.getY() - yAdditional);
            outputVel.setY(outputVel.getY() - yAdditional);
        }

        if (testZ == outputVel.getZ()) { // the player didn't have Z collision, don't ruin offset by collision epsilon
            testPrimaryPushMovement.setZ(testPrimaryPushMovement.getZ() - zAdditional);
            outputVel.setZ(outputVel.getZ() - zAdditional);
        }

        return new Triple<>(testPrimaryPushMovement, outputVel, primaryPushMovement);
    }

    // 0.03 has some quite bad interactions with velocity + explosions (one extremely stupid line of code... thanks mojang)
    private void addZeroPointThreeToPossibilities(float speed, GrimPlayer player, List<VectorData> possibleVelocities) {
        double threshold = player.getMovementThreshold();
        if (((player.isGliding && player.clientVelocity.length() >= threshold)
                || (player.wasGliding && player.clientVelocity.length() >= threshold * 2))
                && !player.uncertaintyHandler.wasAffectedByStuckSpeed()) {
            return;
        }

        if (player.isFlying && player.clientVelocity.length() >= player.getMovementThreshold()) {
            return;
        }

        Set<VectorData> pointThreePossibilities = new HashSet<>();

        // For now just let the player control their Y velocity within 0.03.  Gravity should stop exploits.
        // 0.03 - 0.784 < -0.03 = can't skip next tick
        Vector3dm pointThreeVector = new Vector3dm();

        // Stop a bypass (and fix falses) by carrying over the player's current velocity IF they couldn't have modified it
        if (!player.pointThreeEstimator.controlsVerticalMovement()) {
            pointThreeVector.setY(player.clientVelocity.getY());
        } else { // Carry over the current Y velocity to try and help with gravity issues
            pointThreePossibilities.add(new VectorData(new Vector3dm(0, player.clientVelocity.getY(), 0), VectorData.VectorType.ZeroPointZeroThree));
        }

        pointThreePossibilities.add(new VectorData(pointThreeVector, VectorData.VectorType.ZeroPointZeroThree));

        // Swim hop
        if (player.pointThreeEstimator.isNearFluid && !Collisions.isEmpty(player, player.boundingBox.copy().expand(0.4, 0, 0.4)) && !player.onGround) { // onGround can still be used here, else generic 0.03
            pointThreePossibilities.add(new VectorData(new Vector3dm(0, 0.3, 0), VectorData.VectorType.ZeroPointZeroThree));
        }

        // Swimming vertically can add more Y velocity than normal
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_13) && player.isSwimming) {
            pointThreePossibilities = PredictionEngineWater.transformSwimmingVectors(player, pointThreePossibilities);
        }

        // This is WRONG! Vanilla has this system at the end
        // However, due to 1.9 reduced movement precision, we aren't informed that the player could have this velocity
        // We still do climbing at the end, as it uses a different client velocity
        //
        // Force 1.13.2 and below players to have something to collide with horizontally to climb
        if (player.pointThreeEstimator.isNearClimbable() && (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_14) || !Collisions.isEmpty(player, player.boundingBox.copy().expand(
                GrimMath.clamp(player.clientVelocity.getX(), -16.0, 16.0), 0, GrimMath.clamp(player.clientVelocity.getZ(), -16.0, 16.0)).expand(0.5, -SimpleCollisionBox.COLLISION_EPSILON, 0.5)))) {

            // Calculate the Y velocity after friction
            Vector3dm hackyClimbVector = new Vector3dm(0, 0.2, 0);
            PredictionEngineNormal.staticVectorEndOfTick(player, hackyClimbVector, player.clientVelocity.getY());

            pointThreePossibilities.add(new VectorData(hackyClimbVector, VectorData.VectorType.ZeroPointZeroThree));
        }

        applyBlockPushes(player, pointThreePossibilities, true);
        // This is a secure method to add jumping vectors to this list
        addJumpsToPossibilities(player, pointThreePossibilities);
        addExplosionToPossibilities(player, pointThreePossibilities);

        if (player.packetStateData.tryingToRiptide) {
            Vector3dm riptideAddition = Riptide.getRiptideVelocity(player);
            pointThreePossibilities.add(new VectorData(player.clientVelocity.clone().add(riptideAddition), new VectorData(new Vector3dm(), VectorData.VectorType.ZeroPointZeroThree), VectorData.VectorType.Trident));
        }

        addFireworksToPossibilities(player, pointThreePossibilities);

        possibleVelocities.addAll(applyInputsToVelocityPossibilities(player, pointThreePossibilities, speed));
    }

    public List<VectorData> applyInputsToVelocityPossibilities(GrimPlayer player, Set<VectorData> possibleVectors, float speed) {
        List<VectorData> returnVectors = new ArrayList<>();
        loopVectors(player, possibleVectors, speed, returnVectors, true);
        return returnVectors;
    }

    public void addFluidPushingToStartingVectors(GrimPlayer player, Set<VectorData> data) {
        for (VectorData vectorData : data) {
            // Sneaking in water
            if (vectorData.isKnockback() && player.baseTickAddition.lengthSquared() != 0) {
                vectorData.vector = vectorData.vector.add(player.baseTickAddition);
            }
            // Water pushing movement is affected by initial velocity due to 0.003 eating pushing in the past
            if (vectorData.isKnockback() && player.baseTickWaterPushing.lengthSquared() != 0) {
                if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_13)) {
                    Vector3dm vec3 = player.baseTickWaterPushing.clone();
                    if (Math.abs(vectorData.vector.getX()) < 0.003 && Math.abs(vectorData.vector.getZ()) < 0.003 && player.baseTickWaterPushing.length() < 0.0045000000000000005D) {
                        vec3 = VectorUtils.normalize(player, vec3).multiply(0.0045000000000000005);
                    }

                    vectorData.vector = vectorData.vector.add(vec3);
                } else {
                    vectorData.vector = vectorData.vector.add(player.baseTickWaterPushing);
                }
            }
        }
    }

    public Set<VectorData> fetchPossibleStartTickVectors(GrimPlayer player) {
        // Swim hop, riptide bounce, climbing, slime block bounces, knockback
        Set<VectorData> velocities = player.getPossibleVelocities();
        addHiddenStuckResetToPossibilities(player, velocities);
        // Packet stuff is done first
        addExplosionToPossibilities(player, velocities);

        if (player.packetStateData.tryingToRiptide) {
            Vector3dm riptideAddition = Riptide.getRiptideVelocity(player);
            velocities.add(new VectorData(player.clientVelocity.clone().add(riptideAddition), VectorData.VectorType.Trident));
        }

        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_14) && player.getClientVersion().isOlderThanOrEquals(ClientVersion.V_1_16_4)) {
            addFireworksToPossibilities(player, velocities);
        }

        // Fluid pushing is done BEFORE 0.003
        addFluidPushingToStartingVectors(player, velocities);
        // Inputs are done AFTER fluid pushing, https://github.com/MWHunter/Grim/issues/660
        addAttackSlowToPossibilities(player, velocities);
        // Non-effective AI for vehicles is done AFTER fluid pushing but BEFORE 0.003
        addNonEffectiveAI(player, velocities);
        applyBlockPushes(player, velocities, false);
        // Attack slowing is done BEFORE 0.003! Moving this before 0.003 will cause falses!
        applyMovementThreshold(player, velocities);
        // Jumps are done after 0.003, for sure.
        addJumpsToPossibilities(player, velocities);

        return velocities;
    }

    public static void applyBlockPushes(GrimPlayer player, Set<VectorData> velocities, boolean keepUnpushed) {
        Set<BlockPush> pushes = player.uncertaintyHandler.blockPushes;
        if (pushes.isEmpty()) return;

        double speed = player.getClientVersion().isOlderThan(ClientVersion.V_1_14) ? 0.1F : 0.1;
        Set<VectorData> pushed = new HashSet<>();
        for (VectorData data : velocities) {
            if (keepUnpushed) pushed.add(data);
            for (BlockPush push : pushes) {
                if (push.isNone()) {
                    pushed.add(data);
                    continue;
                }
                Vector3dm vector = data.vector.clone();
                if (push.x() != 0) vector.setX(speed * push.x());
                if (push.z() != 0) vector.setZ(speed * push.z());
                pushed.add(data.returnNewModified(vector, VectorData.VectorType.BlockPush));
            }
        }
        velocities.clear();
        velocities.addAll(pushed);
    }

    // Stuck speed resets velocity to zero. If that happened in a hidden 0.03 tick, the player starts this tick
    // from zero velocity after one or two ticks of gravity instead of the velocity we simulated
    private void addHiddenStuckResetToPossibilities(GrimPlayer player, Set<VectorData> velocities) {
        if (!player.uncertaintyHandler.couldHaveHiddenStuckReset) return;

        Vector3dm reset = new Vector3dm();
        for (int ticks = 0; ticks < 2; ticks++) {
            PredictionEngineNormal.staticVectorEndOfTick(player, reset);
            velocities.add(new VectorData(reset.clone(), VectorData.VectorType.Lenience));
        }
    }

    private void addFireworksToPossibilities(GrimPlayer player, Set<VectorData> velocities) {
        int maxFireworks = PredictionEngineElytra.cappedFireworksForBoost(player);
        if (maxFireworks == 0 || (!player.isGliding && !player.wasGliding)) return;

        float[] yaws = new float[3];
        int yawCount = 0;
        yaws[yawCount++] = player.yaw;
        if (player.lastYaw != player.yaw) yaws[yawCount++] = player.lastYaw;
        if (player.fireworks.lastTickYaw != player.yaw && player.fireworks.lastTickYaw != player.lastYaw) {
            yaws[yawCount++] = player.fireworks.lastTickYaw;
        }

        float[] pitches = new float[2];
        int pitchCount = 0;
        pitches[pitchCount++] = player.pitch;
        if (player.lastPitch != player.pitch) pitches[pitchCount++] = player.lastPitch;

        Set<VectorData> unboosted = new HashSet<>(velocities);
        for (int shitmath = 0; shitmath <= 1; shitmath++, player.trigHandler.toggleShitMath()) {
            for (int y = 0; y < yawCount; y++) {
                for (int p = 0; p < pitchCount; p++) {
                    Vector3dm look = ReachUtils.getLook(player, yaws[y], pitches[p]);
                    for (VectorData data : unboosted) {
                        // Do not re-boost vectors already generated by CompensatedFireworks.onPredictionComplete.
                        if (data.isFireworkBoost()) continue;
                        Vector3dm velocity = data.vector.clone();
                        for (int i = 0; i < maxFireworks; i++) {
                            velocities.add(data.returnNewModified(CompensatedFireworks.boost(velocity, look).clone(), VectorData.VectorType.Firework));
                        }
                    }
                }
            }
        }
    }

    private void addNonEffectiveAI(GrimPlayer player, Set<VectorData> data) {
        // For some reason on 1.21.5+ this no longer applies
        if (!player.inVehicle() || player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5))
            return;

        for (VectorData vectorData : data) {
            vectorData.vector = vectorData.vector.clone().multiply(0.98);
        }
    }

    private void addAttackSlowToPossibilities(GrimPlayer player, Set<VectorData> velocities) {
        for (int x = 1; x <= Math.min(player.maxAttackSlow, 5); x++) {
            for (VectorData data : new HashSet<>(velocities)) {
                if (player.minAttackSlow > 0) {
                    data.vector.setX(data.vector.getX() * 0.6);
                    data.vector.setZ(data.vector.getZ() * 0.6);
                    data.addVectorType(VectorData.VectorType.AttackSlow);
                } else {
                    velocities.add(data.returnNewModified(data.vector.clone().multiply(0.6, 1, 0.6), VectorData.VectorType.AttackSlow));
                }
            }

            if (player.minAttackSlow > 0) {
                player.minAttackSlow--;
            }
        }
    }

    public void addJumpsToPossibilities(GrimPlayer player, Set<VectorData> existingVelocities) {
    }

    // Renamed from applyPointZeroZeroThree to avoid confusion with applyZeroPointZeroThree
    public void applyMovementThreshold(GrimPlayer player, Set<VectorData> velocities) {
        double minimumMovement = 0.003D;
        if (player.getClientVersion().isOlderThanOrEquals(ClientVersion.V_1_8)) {
            minimumMovement = 0.005D;
        }

        boolean stupidVectors = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5) && !player.inVehicle();
        boolean stuckOnEdge = player.uncertaintyHandler.stuckOnEdge.hasOccurredSince(2);
        Set<VectorData> vectors = stupidVectors && stuckOnEdge ? new HashSet<>(velocities) : velocities;
        for (VectorData vector : vectors) {
            if (stupidVectors) {
                if (Collisions.getHorizontalDistanceSqr(vector.vector) < 9.0E-6) {
                    if (stuckOnEdge) {
                        VectorData edgeVector = vector.returnNewModified(vector.vector.clone(), vector.vectorType);
                        if (Math.abs(edgeVector.vector.getY()) < minimumMovement) {
                            edgeVector.vector.setY(0D);
                        }

                        velocities.add(edgeVector);
                    }

                    vector.vector.setX(0D);
                    vector.vector.setZ(0D);
                }
            } else {
                if (Math.abs(vector.vector.getX()) < minimumMovement) {
                    vector.vector.setX(0D);
                }

                if (Math.abs(vector.vector.getZ()) < minimumMovement) {
                    vector.vector.setZ(0D);
                }
            }

            if (Math.abs(vector.vector.getY()) < minimumMovement) {
                vector.vector.setY(0D);
            }
        }
    }

    public void addExplosionToPossibilities(GrimPlayer player, Set<VectorData> existingVelocities) {
        if (player.likelyExplosions == null && player.firstBreadExplosion == null) return;
        for (VectorData vector : new HashSet<>(existingVelocities)) {
            if (player.likelyExplosions != null) {
                existingVelocities.add(new VectorData(vector.vector.clone().add(player.likelyExplosions.vector), vector, VectorData.VectorType.Explosion));
            }

            if (player.firstBreadExplosion != null) {
                existingVelocities.add(new VectorData(vector.vector.clone().add(player.firstBreadExplosion.vector), vector, VectorData.VectorType.Explosion)
                        .returnNewModified(vector.vector.clone().add(player.firstBreadExplosion.vector), VectorData.VectorType.FirstBreadExplosion));
            }
        }
    }

    public int sortVectorData(VectorData a, VectorData b, GrimPlayer player) {
        int aScore = 0;
        int bScore = 0;

        // Order priority (to avoid false positives and false flagging future predictions):
        // Knockback and explosions
        // 0.03 ticks
        // Normal movement
        // First bread knockback and explosions
        // Flagging groundspoof
        // Flagging flip items
        if (a.isExplosion())
            aScore -= 10;

        if (a.isKnockback())
            aScore -= 10;

        if (b.isExplosion())
            bScore -= 10;

        if (b.isKnockback())
            bScore -= 10;

        if (a.isFirstBreadExplosion())
            aScore += 2;

        if (b.isFirstBreadExplosion())
            bScore += 2;

        if (a.isFirstBreadKb())
            aScore += 2;

        if (b.isFirstBreadKb())
            bScore += 2;

        if (a.isFlipItem())
            aScore += 6;

        if (b.isFlipItem())
            bScore += 6;

        if (a.isZeroPointZeroThree())
            aScore -= 2;

        if (b.isZeroPointZeroThree())
            bScore -= 2;

        // If the player is on the ground but the vector leads the player off the ground
        if ((player.inVehicle() ? player.clientControlledVerticalCollision : player.onGround) && a.vector.getY() >= 0)
            aScore += 4;

        if ((player.inVehicle() ? player.clientControlledVerticalCollision : player.onGround) && b.vector.getY() >= 0)
            bScore += 4;

        if (aScore != bScore)
            return Integer.compare(aScore, bScore);

        return Double.compare(a.vector.distanceSquared(player.actualMovement), b.vector.distanceSquared(player.actualMovement));
    }

    private static Vector3dm carriedVelocity(VectorData data) {
        for (VectorData d = data; d != null; d = d.lastVector) {
            if (d.vectorType != VectorData.VectorType.InputResult) continue;
            // The jump and its sprint boost come after the slime, so they aren't slowed
            VectorData carried = d.lastVector;
            while (carried != null && carried.vectorType == VectorData.VectorType.Jump) carried = carried.lastVector;
            return carried == null ? null : carried.vector;
        }
        return null;
    }

    public Vector3dm handleStartingVelocityUncertainty(GrimPlayer player, VectorData vector, Vector3dm targetVec) {
        double avgColliding = Collections.max(player.uncertaintyHandler.collidingEntities);

        final double[] terms = player.uncertaintyHandler.boxTermScratch;
        player.uncertaintyHandler.beginBoxTerms();

        double additionHorizontal = terms[UncertaintyHandler.TERM_POINT_THREE_H] = player.uncertaintyHandler.getOffsetHorizontal(vector);
        double additionVertical = terms[UncertaintyHandler.TERM_POINT_THREE_V] = player.uncertaintyHandler.getVerticalOffset(vector);

        double pistonX = Collections.max(player.uncertaintyHandler.pistonX);
        double pistonY = Collections.max(player.uncertaintyHandler.pistonY);
        double pistonZ = Collections.max(player.uncertaintyHandler.pistonZ);

        if (player.isGliding && player.wasGliding) {
            terms[UncertaintyHandler.TERM_LAST_OFFSET] = Math.min(0.05, player.uncertaintyHandler.lastHorizontalOffset);
            additionHorizontal += Math.min(0.05, player.uncertaintyHandler.lastHorizontalOffset);
            additionVertical += Math.min(0.05, player.uncertaintyHandler.lastVerticalOffset);
        } else {
            terms[UncertaintyHandler.TERM_LAST_OFFSET] = player.uncertaintyHandler.lastHorizontalOffset;
            additionHorizontal += player.uncertaintyHandler.lastHorizontalOffset;
            additionVertical += player.uncertaintyHandler.lastVerticalOffset;
        }

        // "temporary" workaround for when player toggles flight
        // Difficult as there are a ton of edge cases and version differences with flying
        // For example, try toggling not using elytra to flying without this hack
        double bonusY = 0;
        if (player.uncertaintyHandler.lastFlyingStatusChange.hasOccurredSince(4)) {
            terms[UncertaintyHandler.TERM_FLIGHT_TOGGLE] = 0.3;
            additionHorizontal += 0.3;
            bonusY += 0.3;
        }

        if (player.uncertaintyHandler.lastUnderwaterFlyingHack.hasOccurredSince(9)) {
            terms[UncertaintyHandler.TERM_UNDERWATER_FLIGHT] = 0.2;
            bonusY += 0.2;
        }

        if (player.isFlying && player.flyingPredictionEnabled) {
            double scaledTolerance = Math.min(0.5, player.flyingPredictionTolerance * (player.flySpeed / 0.05));
            terms[UncertaintyHandler.TERM_FLYING] = scaledTolerance;
            additionHorizontal += scaledTolerance;
            bonusY += scaledTolerance;
        }

        boolean isElytraFlight = player.isGliding && player.wasGliding;
        boolean isElytraCandidate = ElytraUncertainty.isElytraCandidate(isElytraFlight, vector);

        if (!isElytraCandidate && player.uncertaintyHandler.lastHardCollidingLerpingEntity.hasOccurredSince(2)) {
            terms[UncertaintyHandler.TERM_HARD_ENTITY] = 0.1;
            additionHorizontal += 0.1;
            bonusY += 0.1;
        }

        if (!isElytraCandidate && (pistonX != 0 || pistonY != 0 || pistonZ != 0)) {
            terms[UncertaintyHandler.TERM_PISTON] = 0.1;
            additionHorizontal += 0.1;
            bonusY += 0.1;
        }

        // A knockback velocity resync leaves a sub-0.003 Y that survives the client clamp but Grim reconstructs
        // below it and zeroes it (box is zero here) - tolerate one clamp-width when knockback is pending (the
        // cause, incl. a distant attacker where no entity is near) or a pushable entity is near. Bounded, non-
        // compounding, server-gated, no fly/step.
        if (!isElytraCandidate && (player.likelyKB != null || player.firstBreadKB != null
                || player.uncertaintyHandler.lastPushableNear.hasOccurredSince(20))) {
            terms[UncertaintyHandler.TERM_KB_RESYNC] = 0.003;
            bonusY += 0.003;
        }

        // Handle horizontal fluid pushing within 0.03
        double horizontalFluid = player.pointThreeEstimator.getHorizontalFluidPushingUncertainty(vector);
        terms[UncertaintyHandler.TERM_FLUID] = horizontalFluid;
        additionHorizontal += horizontalFluid;

        // KB / explosion vectors need the legacy blanket width - anti-KB check at PredictionEngine.java:212
        // threshold is 0.001 and gets compared against offset that already includes this lenience.
        // Non-KB vectors use the simulator's push range, asymmetric and tight.
        boolean useLegacyPushUncertainty = vector.isKnockback() || vector.isFirstBreadKb()
                || vector.isExplosion() || vector.isFirstBreadExplosion();
        Vector3dm uncertainty = new Vector3dm(avgColliding * 0.08, additionVertical, avgColliding * 0.08);

        Vector3dm min = new Vector3dm(player.uncertaintyHandler.xNegativeUncertainty - additionHorizontal, -bonusY + player.uncertaintyHandler.yNegativeUncertainty, player.uncertaintyHandler.zNegativeUncertainty - additionHorizontal);
        Vector3dm max = new Vector3dm(player.uncertaintyHandler.xPositiveUncertainty + additionHorizontal, bonusY + player.uncertaintyHandler.yPositiveUncertainty, player.uncertaintyHandler.zPositiveUncertainty + additionHorizontal);

        // Stuck speed resets velocity every tick, so hidden ticks only move by scaled gravity
        if (player.uncertaintyHandler.isCertainlyStuckVertically(vector) && !player.lastOnGround && !player.uncertaintyHandler.onGroundUncertain && !player.uncertaintyHandler.lastPacketWasGroundPacket) {
            uncertainty.setY(0);
        }

        Vector3dm minVector;
        Vector3dm maxVector;
        if (useLegacyPushUncertainty) {
            terms[UncertaintyHandler.TERM_ENTITY_PUSH] = avgColliding * 0.08;
            minVector = vector.vector.clone().add(min.subtract(uncertainty));
            maxVector = vector.vector.clone().add(max.add(uncertainty));
        } else {
            // Window residual for tick-skip; capped so stale window can't unlock full KB burst
            EntityPushSimulator.PushRange push = player.uncertaintyHandler.pushRange;
            double residual = Math.min(avgColliding * 0.08, 0.025);
            // floor at the vanilla per-axis push cap when a pushable entity was recently near (lag-comp overlap misses at high ping)
            if (!isElytraCandidate && player.uncertaintyHandler.lastPushableNear.hasOccurredSince(3)) {
                residual = Math.max(residual, 0.05);
            }
            terms[UncertaintyHandler.TERM_ENTITY_PUSH] = Math.max(
                    Math.max(residual, push.maxX), Math.max(-push.minX, Math.max(push.maxZ, -push.minZ)));
            Vector3dm minNoPush = min.clone();
            minNoPush.setX(minNoPush.getX() + Math.min(push.minX, -residual));
            minNoPush.setY(minNoPush.getY() - uncertainty.getY());
            minNoPush.setZ(minNoPush.getZ() + Math.min(push.minZ, -residual));
            Vector3dm maxNoPush = max.clone();
            maxNoPush.setX(maxNoPush.getX() + Math.max(push.maxX, residual));
            maxNoPush.setY(maxNoPush.getY() + uncertainty.getY());
            maxNoPush.setZ(maxNoPush.getZ() + Math.max(push.maxZ, residual));
            minVector = vector.vector.clone().add(minNoPush);
            maxVector = vector.vector.clone().add(maxNoPush);
        }

        // Handle the player landing within 0.03 movement, which resets Y velocity
        if (player.uncertaintyHandler.onGroundUncertain && vector.vector.getY() < 0 && !player.uncertaintyHandler.influencedByBouncyBlock()) {
            double movementY = Math.max(minVector.getY(), -player.getMovementThreshold());
            double bounceY = BlockProperties.getVelocityAfterVerticalCollision(player, minVector.getY(), movementY);
            player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_LANDING;
            if (bounceY < 0) {
                minVector.setY(bounceY);
            } else {
                maxVector.setY(LandingUncertainty.computeUpperBound(
                        player, vector, isElytraCandidate, bounceY, maxVector.getY()));
            }
        }

        ElytraUncertainty.applyGlideLaunchUncertainty(player, maxVector);
        ElytraUncertainty.applyElytraGroundFireworkBounds(player, vector, minVector, maxVector, isElytraFlight);

        // Handles stuff like missing idle packet causing gravity to be missed (plus 0.03 of course)
        double gravityOffset = player.pointThreeEstimator.getAdditionalVerticalUncertainty(vector);
        if (gravityOffset != 0) player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_HIDDEN_GRAVITY;
        if (gravityOffset > 0) {
            maxVector.setY(maxVector.getY() + gravityOffset);
        } else {
            minVector.setY(minVector.getY() + gravityOffset);
        }

        // Handle vertical fluid pushing within 0.03
        double verticalFluid = player.pointThreeEstimator.getVerticalFluidPushingUncertainty(vector);
        if (verticalFluid != 0) player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_VERTICAL_FLUID;
        minVector.setY(minVector.getY() - verticalFluid);

        // Handle vertical bubble column stupidity within 0.03
        double bubbleFluid = player.pointThreeEstimator.getVerticalBubbleUncertainty(vector);
        if (bubbleFluid != 0) player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_BUBBLE;
        maxVector.setY(maxVector.getY() + bubbleFluid);
        minVector.setY(minVector.getY() - bubbleFluid);

        // We can't simulate the player's Y velocity, unknown number of ticks with a gravity change
        // Feel free to simulate all 104857600000000000000000000 possibilities!
        if (!player.pointThreeEstimator.canPredictNextVerticalMovement()) {
            player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_UNKNOWN_GRAVITY;
            minVector.setY(minVector.getY() - player.compensatedEntities.self.getAttributeValue(Attributes.GRAVITY));
        }

        // Hidden slime block bounces by missing idle tick and 0.03
        // Not for ridden mobs, they move every tick so the bounce is never hidden
        if (!isElytraCandidate && player.actualMovement.getY() >= 0 && player.uncertaintyHandler.influencedByBouncyBlock()
                && !(player.inVehicle() && player.compensatedEntities.self.getRiding().isLivingEntity)) {
            if (player.uncertaintyHandler.thisTickSlimeBlockUncertainty != 0 && !vector.isJump()) { // jumping overrides slime block
                player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_SLIME;
                if (player.uncertaintyHandler.thisTickSlimeBlockUncertainty > maxVector.getY()) {
                    maxVector.setY(player.uncertaintyHandler.thisTickSlimeBlockUncertainty);
                }
                if (minVector.getY() > 0) minVector.setY(0);
            }
        }

        if (vector.isZeroPointZeroThree() && vector.isSwimHop()) {
            player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_SWIM_HOP;
            minVector.setY(minVector.getY() - 0.06); // Fluid pushing downwards hidden by 0.03
        }

        SimpleCollisionBox box = new SimpleCollisionBox(minVector, maxVector);
        box.sort();

        // https://github.com/MWHunter/Grim/issues/398
        // Thank mojang for removing the idle packet resulting in this hacky mess

        // Vanilla doesn't apply levitation while gliding; gate like the slime/piston/shulker terms.
        if (!isElytraCandidate) {
            double beforeMinY = box.minY, beforeMaxY = box.maxY;
            double levitation = player.pointThreeEstimator.positiveLevitation(maxVector.getY());
            box.combineToMinimum(box.minX, levitation, box.minZ);
            levitation = player.pointThreeEstimator.positiveLevitation(minVector.getY());
            box.combineToMinimum(box.minX, levitation, box.minZ);
            levitation = player.pointThreeEstimator.negativeLevitation(maxVector.getY());
            box.combineToMinimum(box.minX, levitation, box.minZ);
            levitation = player.pointThreeEstimator.negativeLevitation(minVector.getY());
            box.combineToMinimum(box.minX, levitation, box.minZ);
            if (box.minY != beforeMinY || box.maxY != beforeMaxY) {
                player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_LEVITATION;
            }
        }


        SneakingEstimator sneaking = player.checkManager.get(SneakingEstimator.class);
        SimpleCollisionBox hiddenSneak = sneaking.getSneakingPotentialHiddenVelocity();
        if (hiddenSneak.minX != 0 || hiddenSneak.minZ != 0 || hiddenSneak.maxX != 0 || hiddenSneak.maxZ != 0) {
            player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_SNEAKING;
        }
        ElytraUncertainty.applyHiddenSneakVelocity(box, hiddenSneak, player, vector, isElytraCandidate);

        SimpleCollisionBox rod = player.uncertaintyHandler.fishingRodPullBox;
        if (rod != null) {
            player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_FISHING_ROD;
            box.expandMin(rod.minX, rod.minY, rod.minZ);
            box.expandMax(rod.maxX, rod.maxY, rod.maxZ);
        }

        // Player velocity can multiply 0.4-0.45 (guess on max) when the player is on slime with
        // a Y velocity of 0 to 0.1.  Because 0.03 we don't know this so just give lenience here
        // With the tick end packet and on foot it gets simulated instead (Collisions.stepOnSlime)
        //
        // Stuck on edge also reduces the player's movement.  It's wrong by 0.05 so hard to implement.
        boolean slimeSimulated = Collisions.simulatesSlime(player);
        if (!isElytraCandidate && (player.uncertaintyHandler.stuckOnEdge.hasOccurredSince(0) || (player.uncertaintyHandler.influencedBySlime() && !slimeSimulated))) {
            player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_EDGE_OR_SLIME;
            // Avoid changing Y axis
            box.expandToAbsoluteCoordinates(0, box.maxY, 0);
        }

        // Slime only slows last tick's velocity, not the input, so turning around on it can end up past zero.
        // 1.21.2+ only, it applies the block speed multiplier before the slime now (#2706)
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)
                && player.uncertaintyHandler.influencedBySlime() && !vector.isKnockback() && !vector.isExplosion()) {
            Vector3dm carried = carriedVelocity(vector);
            if (carried != null && !slimeSimulated) {
                box.combineToMinimum(vector.vector.getX() - 0.6 * carried.getX(), box.minY, vector.vector.getZ() - 0.6 * carried.getZ());
            } else if (carried != null && player.getClientVersion().isOlderThan(ClientVersion.V_26_2)) {
                // Simulated, but before 26.2 walking on slime keeps a tiny bounce, so the slowdown flips between
                // 0.4003 and 0.4154 from tick to tick and ours can be on the other tick. 5% either way covers it
                box.combineToMinimum(vector.vector.getX() - 0.05 * carried.getX(), box.minY, vector.vector.getZ() - 0.05 * carried.getZ());
                box.combineToMinimum(vector.vector.getX() + 0.05 * carried.getX(), box.minY, vector.vector.getZ() + 0.05 * carried.getZ());
            }
        }

        // Alright, so hard lerping entities are a pain to support.
        // A transaction splits with interpolation and suddenly your predictions are off by 20 blocks due to a collision not being seen
        // Or the player is on 1.9+ so you have no idea where the entity actually is.
        //
        // Or the player is on 1.9+ so you don't know how far the shulker has moved
        //
        //
        // Grim's old solution with hard lerping entities was to just give a ton of direct offset reduction
        // But that caused issues immediately after the uncertainty ended because then the player's calculated
        // clientVelocity was off because it was wrong because the offset reduction made the predictions "accurate"
        // but not the player's calculated velocity after friction.
        //
        // We also used to include the hard lerping entities into collisions, but not anymore.
        // It could be wrong and do the exact same thing, make the calculated offset wrong by a huge factor
        // and nothing can save it.
        //
        // The solution is that collisions are always less than the predicted movement
        // So by expanding to 0,0,0, the player can collide with absolutely any position
        // Yes, that allows a flight exploit, but not upwards which is important.
        // You can hover a block above a boat but who cares? The boat could easily just be a block upwards.
        //
        // Therefore, the friction movement for the next tick is correct.  Running it two ticks past the actual
        // hard lerping collision ensures that the friction remains correct (to the best in a sane amount of development effort)
        //
        // Also it's much faster not to look at every entity for every collision :) this hack saves compute time
        //
        // Or the player is on 1.14+ so you don't know how high their bounding box is making it so the player
        // jumps upwards and collides with a block, which you don't actually see because mojang removed the idle
        // packet and sneaking poses take 2 full ticks to apply
        //
        // Or the player is switching in and out of controlling a vehicle, in which friction messes it up
        //
        boolean hardEntityNearby = player.uncertaintyHandler.lastHardCollidingLerpingEntity.hasOccurredSince(3);
        // Elytra flight near a hard entity must also expand toward 0,0,0, not the old expand(0.3,0.1,0.3)
        // which opened an in-air boost (upward + horizontal).
        if (player.uncertaintyHandler.lastVehicleSwitch.hasOccurredSince(0) || hardEntityNearby || (!isElytraCandidate && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_13) && vector.vector.getY() > 0 && vector.isZeroPointZeroThree() && !Collisions.isEmpty(player, GetBoundingBox.getBoundingBoxFromPosAndSize(player, player.lastX, vector.vector.getY() + player.lastY + 0.6, player.lastZ, 0.6f, 1.26f)))) {
            player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_HARD_ENTITY_COLLAPSE;
            box.expandToAbsoluteCoordinates(0, 0, 0);
        }



        // Handle missing a tick with friction in vehicles
        // TODO: Attempt to fix mojang's netcode here
        if (player.uncertaintyHandler.lastVehicleSwitch.hasOccurredSince(1)) {
            player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_VEHICLE_FRICTION;
            float airDrag = BlockProperties.getModifiedAirDrag(0.91F, player);
            float verticalDrag = BlockProperties.getModifiedAirDrag(0.98F, player);
            double trueFriction = player.lastOnGround ? player.friction : airDrag;
            if (player.wasTouchingLava) trueFriction = 0.5;
            if (player.wasTouchingWater) trueFriction = 0.96;

            double maxY = Math.max(box.maxY, box.maxY + ((box.maxY - player.gravity) * verticalDrag));
            double minY = Math.min(box.minY, box.minY + ((box.minY - player.gravity) * verticalDrag));
            double minX = Math.min(box.minX, box.minX + (-player.speed * trueFriction));
            double minZ = Math.min(box.minZ, box.minZ + (-player.speed * trueFriction));
            double maxX = Math.max(box.maxX, box.maxX + (player.speed * trueFriction));
            double maxZ = Math.max(box.maxZ, box.maxZ + (player.speed * trueFriction));

            box = new SimpleCollisionBox(minX, minY, minZ, maxX, maxY, maxZ);
            box.expand(0.05, 0, 0.05); // Try value patching out any issues
        }

        if (player.uncertaintyHandler.lastVehicleSwitch.hasOccurredSince(10)) {
            player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_VEHICLE_SWITCH;
            box.expand(0.001); // Ignore 1e-3 offsets as we don't know starting vel
        }

        minVector = box.min();
        maxVector = box.max();

        if (pistonX != 0 || pistonY != 0 || pistonZ != 0) {
            player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_PISTON_OVERRIDE;
        }
        if (pistonX != 0) {
            minVector.setX(Math.min(minVector.getX() - pistonX, pistonX));
            maxVector.setX(Math.max(maxVector.getX() + pistonX, pistonX));
        }
        if (pistonY != 0) {
            minVector.setY(Math.min(minVector.getY() - pistonY, pistonY));
            maxVector.setY(Math.max(maxVector.getY() + pistonY, pistonY));
        }
        if (pistonZ != 0) {
            minVector.setZ(Math.min(minVector.getZ() - pistonZ, pistonZ));
            maxVector.setZ(Math.max(maxVector.getZ() + pistonZ, pistonZ));
        }

        if (!isElytraCandidate && player.uncertaintyHandler.lastShulkerBoxNearby.hasOccurredSince(3)
                && !hardEntityNearby) {
            player.uncertaintyHandler.boxMutatorScratch |= UncertaintyHandler.BOX_SHULKER;
            maxVector.setY(Math.min(maxVector.getY(), 0.55));
        }

        player.uncertaintyHandler.recordBoxBounds(vector.vector, minVector, maxVector);
        return VectorUtils.cutBoxToVector(targetVec, minVector, maxVector);
    }

    public void endOfTick(GrimPlayer player, double d) {
        player.canSwimHop = canSwimHop(player);
        player.lastWasClimbing = 0;
    }

    public void loopVectors(GrimPlayer player, Set<VectorData> possibleVectors, float speed, List<VectorData> returnVectors, boolean doStuckSpeed) {
        // Stop omni-sprint
        // Optimization - Also cuts down scenarios by 2/3
        // For some reason the player sprints while swimming no matter what
        // Probably as a way to tell the server it is swimming
        int forwardMin = player.isSprinting && !player.isSwimming ? 1 : -1;
        int forwardMax = 1;
        int strafeMin = -1;
        int strafeMax = 1;

        boolean stuckSpeedActive = player.stuckSpeedMultiplier.getX() != 1.0
                || player.stuckSpeedMultiplier.getY() != 1.0
                || player.stuckSpeedMultiplier.getZ() != 1.0;

        // Calculate inputs by the players known inputs on 1.21.2+
        if (player.supportsEndTickPreVia()) {
            forwardMin = forwardMax = strafeMin = strafeMax = 0;

            final KnownInput knownInput = player.packetStateData.knownInput;
            if (knownInput.forward() || player.isSprinting && !player.isSwimming) {
                forwardMax++;
                forwardMin++;
            }

            if (knownInput.backward() && (!player.isSprinting || player.isSwimming)) {
                forwardMax--;
                forwardMin--;
            }

            if (knownInput.left()) {
                strafeMax++;
                strafeMin++;
            }

            if (knownInput.right()) {
                strafeMax--;
                strafeMin--;
            }
        }

        InputTransformer<?> inputTransformer = InputTransformer.getTransformer(player);
        final boolean baseSlowedByUsingItem = player.packetStateData.isSlowedByUsingItem();
        final boolean baseSlowMovement = player.isSlowMovement;
        for (int loopSlowed = 0; loopSlowed <= 1; loopSlowed++) {
            final boolean slowMovement = baseSlowMovement ^ (loopSlowed == 1);
            // Loop twice for the using item status if the player is using a trident
            // (Or in the future mojang desync's with another item and we can't be sure)
            //
            // I tried using delays, vertical collision detection, and other methods for sneaking
            // But nothing works as well as brute force
            for (int loopUsingItem = 0; loopUsingItem <= 1; loopUsingItem++) {
                final boolean slowedByUsingItem = baseSlowedByUsingItem ^ (loopUsingItem == 1);
                for (VectorData possibleLastTickOutput : possibleVectors) {
                    // Only do this when there is tick skipping (unless we want to allow cheating)
                    if (loopSlowed == 1 && !possibleLastTickOutput.isZeroPointZeroThree() && player.isForceSlowMovement())
                        continue;
                    for (int strafe = strafeMin; strafe <= strafeMax; strafe++) {
                        for (int forward = forwardMin; forward <= forwardMax; forward++) {
                            Input input = inputTransformer.transformInputsToVector(player, strafe, forward, slowedByUsingItem, slowMovement);
                            VectorData result = new VectorData(possibleLastTickOutput.vector.clone()
                                    .add(inputTransformer.getMovementResultFromInput(player, input, speed, player.yaw)),
                                    possibleLastTickOutput, VectorData.VectorType.InputResult);
                            result.input = input.vector();
                            result.rawStrafe = (byte) strafe;
                            result.rawForward = (byte) forward;
                            result.slowMovement = slowMovement;
                            result.hasInput = true;

                            if (!doStuckSpeed) {
                                returnVectors.add(result);
                                continue;
                            }

                            if (player.uncertaintyHandler.shouldSimulateStuckSpeed) {
                                // only simulate no stuck speed if player is leaving
                                if (player.uncertaintyHandler.minimumStuckSpeedMultiplierMask == 0 || !player.isForceStuckSpeed())
                                    addStuckSpeedResult(player, returnVectors, result, null, loopUsingItem == 1);
                                addStuckSpeedResult(player, returnVectors, result, player.stuckSpeedMultiplier, loopUsingItem == 1);
                                addPossibleStuckSpeedResults(player, returnVectors, result, loopUsingItem == 1);
                            } else {
                                for (int applyStuckSpeed = 1; applyStuckSpeed >= 0; applyStuckSpeed--) {
                                    if (applyStuckSpeed == 0 && player.isForceStuckSpeed()) break;

                                    addStuckSpeedResult(player, returnVectors, result, applyStuckSpeed != 0 ? player.stuckSpeedMultiplier : null, loopUsingItem == 1);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private void addPossibleStuckSpeedResults(GrimPlayer player, List<VectorData> returnVectors, VectorData result, boolean flipUsingItem) {
        int possibleStuckSpeedMultipliers = player.uncertaintyHandler.stuckSpeedMultiplierMask;
        for (IndexedVector3d stuckSpeedMultiplier : StuckSpeed.POSSIBILITIES) {
            if ((possibleStuckSpeedMultipliers & stuckSpeedMultiplier.getIndex()) != 0 && stuckSpeedMultiplier.getIndex() != player.stuckSpeedMultiplier.getIndex()) {
                addStuckSpeedResult(player, returnVectors, result, stuckSpeedMultiplier, flipUsingItem);
            }
        }
    }

    private void addStuckSpeedResult(GrimPlayer player, List<VectorData> returnVectors, VectorData result, IndexedVector3d stuckSpeedMultiplier, boolean flipUsingItem) {
        if (stuckSpeedMultiplier != null) {
            result = result.returnNewModified(result.vector.clone().multiply(stuckSpeedMultiplier), VectorData.VectorType.StuckMultiplier);
        }
        result.stuckSpeedMultiplier = stuckSpeedMultiplier == null ? StuckSpeed.NONE : stuckSpeedMultiplier;

        result = result.returnNewModified(handleOnClimbable(result.vector.clone(), player), VectorData.VectorType.Climbable);
        if (flipUsingItem)
            result = result.returnNewModified(VectorData.VectorType.Flip_Use_Item);
        returnVectors.add(result);
    }

    public boolean canSwimHop(GrimPlayer player) {
        // Boats cannot swim hop, all other living entities should be able to.
        if (player.inVehicle() && player.compensatedEntities.self.getRiding().isBoat)
            return false;

        // 26.4+ only hops out of a fluid while jumping or swimming, a ridden entity always can
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4) && !player.inVehicle()
                && !player.isJumping && !player.isSwimming)
            return false;

        // Vanilla system ->
        // Requirement 1 - The player must be in water or lava
        // Requirement 2 - The player must have X position + X movement, Y position + Y movement - Y position before tick + 0.6, Z position + Z movement have no collision
        // Requirement 3 - The player must have horizontal collision

        // Our system ->
        // Requirement 1 - The player must be within 0.1 blocks of water or lava (which is why this is base and not PredictionEngineWater/Lava)
        // Requirement 2 - The player must have something to collide with within 0.1 blocks

        // Why remove the empty check?  The real movement is hidden due to the horizontal collision
        // For example, a 1.14+ player can have a velocity of (10000, 0, 0) and if they are against a wall,
        // We only see the (0,0,0) velocity.
        // This means it is impossible to accurately create the requirement of no collision.
        // Oh well, I guess this could allow some Jesus bypasses next to a wall that has multiple blocks
        // But it's faster to swim anyways on 1.13+, and faster to just go on land in 1.12-
        //
        // Oh, also don't forget that the player can swim hop when colliding with boats (and shulkers)
        // We therefore check the hard lerping entity variable
        //
        // Don't play with poses issues. just assume full bounding box
        // Except on vehicles which don't have poses, thankfully.
        //
        SimpleCollisionBox oldBox = player.inVehicle() ? GetBoundingBox.getCollisionBoxForPlayer(player, player.lastX, player.lastY, player.lastZ) :
                GetBoundingBox.getBoundingBoxFromPosAndSize(player, player.lastX, player.lastY, player.lastZ, 0.6f, 1.8f);

        if (!player.compensatedWorld.containsLiquid(oldBox.expand(0.1, 0.1, 0.1))) return false;

        SimpleCollisionBox oldBB = player.boundingBox;
        double pointThreeToGround;
        player.boundingBox = player.boundingBox.copy().expand(-player.getMovementThreshold(), 0, -player.getMovementThreshold());
        try {
            // By flipping the distance to the ground, we can avoid players from swim hopping on the floor
            // Although it is unclear what advantage this would even give.
            pointThreeToGround = Collisions.collide(player, 0, -player.getMovementThreshold(), 0).getY() + SimpleCollisionBox.COLLISION_EPSILON;
        } finally {
            player.boundingBox = oldBB;
        }

        SimpleCollisionBox newBox = player.inVehicle() ? GetBoundingBox.getCollisionBoxForPlayer(player, player.x, player.y, player.z) :
                GetBoundingBox.getBoundingBoxFromPosAndSize(player, player.x, player.y, player.z, 0.6f, 1.8f);

        return player.uncertaintyHandler.lastHardCollidingLerpingEntity.hasOccurredSince(3) || !Collisions.isEmpty(player, newBox.expand(
                GrimMath.clamp(player.clientVelocity.getX(), -16.0, 16.0), -1 * pointThreeToGround, GrimMath.clamp(player.clientVelocity.getZ(), -16.0, 16.0)).expand(0.5, 0.03, 0.5));
    }

    public Vector3dm handleOnClimbable(Vector3dm vector, GrimPlayer player) {
        return vector;
    }

    public void doJump(GrimPlayer player, Vector3dm vector) {
        if (!player.lastOnGround || player.onGround)
            return;

        JumpPower.jumpFromGround(player, vector);
    }
}
