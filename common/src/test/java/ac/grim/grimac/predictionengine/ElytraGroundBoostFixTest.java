package ac.grim.grimac.predictionengine;

import ac.grim.grimac.checks.impl.movement.NoSlow;
import ac.grim.grimac.checks.impl.velocity.ExplosionHandler;
import ac.grim.grimac.checks.impl.velocity.KnockbackHandler;
import ac.grim.grimac.manager.LastInstanceManager;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.movementtick.MovementTickerPlayer;
import ac.grim.grimac.predictionengine.predictions.PredictionEngine;
import ac.grim.grimac.predictionengine.predictions.PredictionEngineDualState;
import ac.grim.grimac.predictionengine.predictions.PredictionEngineElytra;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.MainSupportingBlockData;
import ac.grim.grimac.utils.data.VectorData;
import ac.grim.grimac.utils.data.VehicleData;
import ac.grim.grimac.utils.data.tags.SyncedTags;
import ac.grim.grimac.utils.latency.CompensatedFireworks;
import ac.grim.grimac.utils.math.TrigHandler;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.nmsutil.JumpPower;
import ac.grim.grimac.utils.nmsutil.ReachUtils;
import ac.grim.grimac.utils.nmsutil.StuckSpeed;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2DoubleOpenHashMap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ElytraGroundBoostFixTest {
    private static final double EPS = 1e-9;

    private GrimPlayer player;
    private SneakingEstimator sneaking;

    @BeforeAll
    static void initializePacketEvents() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        player = GrimPlayerFixture.player();
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_11);
        when(player.supportsEndTickPreVia()).thenReturn(true);
        when(player.canGlide()).thenReturn(true);
        when(player.getPossibleVelocities()).thenCallRealMethod();
        when(player.getPossibleVelocitiesMinusKnockback()).thenCallRealMethod();
        when(player.compensatedEntities.self.getAttributeValue(Attributes.GRAVITY)).thenReturn(0.08);
        when(player.compensatedEntities.self.getAttributeValue(Attributes.JUMP_STRENGTH)).thenReturn(0.42);
        when(player.getMaxUpStep()).thenReturn(0.6F);
        GrimPlayerFixture.set(player.compensatedEntities, "entityMap", new Int2ObjectOpenHashMap<>());

        GrimPlayerFixture.set(player, "lastInstanceManager", new LastInstanceManager(player));
        GrimPlayerFixture.set(player, "trigHandler", new TrigHandler(player));
        GrimPlayerFixture.set(player, "fireworks", new CompensatedFireworks(player));
        GrimPlayerFixture.set(player, "tagManager", mock(SyncedTags.class, RETURNS_DEEP_STUBS));
        GrimPlayerFixture.set(player, "vehicleData", new VehicleData());
        GrimPlayerFixture.set(player, "baseTickWaterPushing", new Vector3dm());
        GrimPlayerFixture.set(player, "baseTickAddition", new Vector3dm());
        GrimPlayerFixture.set(player, "fluidHeight", new Object2DoubleOpenHashMap<>());
        GrimPlayerFixture.set(player, "movementThisTick", new java.util.ArrayDeque<>());
        GrimPlayerFixture.set(player, "finalMovementsThisTick", new java.util.ArrayList<>());

        PointThreeEstimator pointThree = mock(PointThreeEstimator.class);
        when(pointThree.canPredictNextVerticalMovement()).thenReturn(true);
        GrimPlayerFixture.set(player, "pointThreeEstimator", pointThree);
        GrimPlayerFixture.set(player, "uncertaintyHandler", new UncertaintyHandler(player));

        when(player.checkManager.getKnockbackHandler()).thenReturn(mock(KnockbackHandler.class));
        when(player.checkManager.getExplosionHandler()).thenReturn(mock(ExplosionHandler.class));
        when(player.checkManager.getNoSlow()).thenReturn(mock(NoSlow.class));
        sneaking = mock(SneakingEstimator.class);
        when(sneaking.getSneakingPotentialHiddenVelocity()).thenReturn(new SimpleCollisionBox());
        when(player.checkManager.get(SneakingEstimator.class)).thenReturn(sneaking);

        WrappedBlockState air = WrappedBlockState.getDefaultState(ClientVersion.V_1_21_11, StateTypes.AIR);
        when(player.compensatedWorld.getBlock(anyInt(), anyInt(), anyInt())).thenReturn(air);
        when(player.compensatedWorld.getBlock(anyDouble(), anyDouble(), anyDouble())).thenReturn(air);
        when(player.compensatedWorld.getBlockType(anyDouble(), anyDouble(), anyDouble())).thenReturn(StateTypes.AIR);
        BaseChunk[] sections = new BaseChunk[24];
        when(player.compensatedWorld.getChunk(anyInt(), anyInt())).thenAnswer(call ->
                new Column(call.getArgument(0), call.getArgument(1), sections, new long[sections.length], 0));

        player.y = player.lastY = 64;
        player.yaw = player.lastYaw = -90;
        player.pitch = player.lastPitch = 0;
        player.friction = 0.91F;
        player.stuckSpeedMultiplier = StuckSpeed.NONE;
        player.mainSupportingBlockData = MainSupportingBlockData.AIR_OFF_GROUND;
        player.boundingBox = new SimpleCollisionBox(-0.3, 64, -0.3, 0.3, 65.8, 0.3);
        player.clientVelocity = new Vector3dm(1.5, 0, 0);
        player.startTickClientVel = player.clientVelocity.clone();
    }

    @Test
    void glideToggleAndGroundLandingWithoutImpulseDoNotGrantHorizontalOrDownwardBoost() {
        player.isGliding = true;
        player.wasGliding = false;
        player.onGround = true;
        ElytraUncertainty.recordGlideStateChange(player);

        PredictionEngineElytra engine = new PredictionEngineElytra();
        Vector3dm baseline = glideVelocity(player.clientVelocity);

        double horizError = bestBoxError(engine, baseline.clone().add(0.10, 0, 0));
        assertTrue(horizError > 0.09, "Expected horizontal toggle/launch boost to be rejected, got " + horizError);

        double downwardError = bestBoxError(engine, baseline.clone().add(0, -0.20, 0));
        assertTrue(downwardError > 0.19, "Expected downward toggle/launch slam to be rejected, got " + downwardError);
    }

    @Test
    void glideLaunchAllowsUpwardImpulseOnlyWithRealExplosionAndNeverHorizontal() {
        player.isGliding = true;
        player.wasGliding = false;
        player.lastOnGround = true;
        ElytraUncertainty.recordGlideStateChange(player);
        player.uncertaintyHandler.lastExplosionOrKb.reset();

        PredictionEngineElytra engine = new PredictionEngineElytra();
        Vector3dm baseline = glideVelocity(player.clientVelocity);

        assertEquals(0, bestBoxError(engine, baseline.clone().add(0, 0.40, 0)), EPS);
        assertTrue(bestBoxError(engine, baseline.clone().add(0, -0.20, 0)) > 0.19);
        assertTrue(bestBoxError(engine, baseline.clone().add(0.10, 0, 0)) > 0.09);
    }

    @Test
    void glideToggleOffsetReductionIsNonCompoundingAndCooldownGated() {
        ElytraUncertainty.recordGlideStateChange(player);
        assertTrue(player.uncertaintyHandler.allowGlideToggleOffsetReduction);
        assertEquals(0.06, ElytraUncertainty.glideToggleOffsetReduction(player.uncertaintyHandler), EPS);

        player.lastInstanceManager.onPredictionComplete(null);
        assertEquals(0.03, ElytraUncertainty.glideToggleOffsetReduction(player.uncertaintyHandler), EPS);

        ElytraUncertainty.recordGlideStateChange(player);
        assertFalse(player.uncertaintyHandler.allowGlideToggleOffsetReduction);
        assertEquals(0.0, ElytraUncertainty.glideToggleOffsetReduction(player.uncertaintyHandler), EPS);
    }

    @Test
    void dualStateClosesAfterNormalTickAndNeverExtendsPastTwoTicks() {
        player.isGliding = false;
        player.wasGliding = true;
        ElytraUncertainty.recordGlideStateChange(player);
        assertTrue(ElytraUncertainty.shouldUseDualState(player));

        Vector3dm expectedGlide = glideVelocity(player.clientVelocity);
        assertEquals(0, predict(new PredictionEngineDualState(), expectedGlide), EPS);
        assertTrue(player.uncertaintyHandler.lastDualStateChoseElytra);

        player.wasGliding = false;
        player.lastInstanceManager.onPredictionComplete(null);
        assertTrue(ElytraUncertainty.shouldUseDualState(player));

        player.lastInstanceManager.onPredictionComplete(null);
        assertFalse(ElytraUncertainty.shouldUseDualState(player));

        player.wasGliding = true;
        ElytraUncertainty.recordGlideStateChange(player);
        Vector3dm normalMove = player.clientVelocity.clone();
        assertEquals(0, predict(new PredictionEngineDualState(), normalMove), EPS);
        assertFalse(player.uncertaintyHandler.lastDualStateChoseElytra);

        player.wasGliding = false;
        player.lastInstanceManager.onPredictionComplete(null);
        assertFalse(ElytraUncertainty.shouldUseDualState(player));
    }

    @Test
    void usedElytraPhysicsCatchesSprintJumpInsideDualState() {
        player.isGliding = false;
        player.wasGliding = true;
        player.lastOnGround = true;
        player.onGround = false;
        player.isSprinting = true;
        player.packetStateData.knownInput = new ac.grim.grimac.utils.data.KnownInput(true, false, false, false, true, false, true);
        ElytraUncertainty.recordGlideStateChange(player);

        Vector3dm jumped = player.clientVelocity.clone();
        JumpPower.jumpFromGround(player, jumped);
        Vector3dm elytraAfterJump = glideVelocity(jumped);
        assertEquals(0, predict(new PredictionEngineDualState(), elytraAfterJump), EPS);
        assertTrue(player.predictedVelocity.isJump());
        assertTrue(ElytraUncertainty.usedElytraPhysics(player));
    }

    @Test
    void elytraGroundFireworkBoundsRejectOutwardBoostAndRequireFireworkCandidate() {
        player.isGliding = true;
        player.wasGliding = true;
        player.onGround = true;
        player.pitch = player.lastPitch = 45;
        player.clientVelocity = new Vector3dm(1.5, -1.5, 0);
        player.fireworks.addNewFirework(1);
        player.uncertaintyHandler.tickFireworksBox();

        PredictionEngineElytra engine = new PredictionEngineElytra();
        Vector3dm coasting = glideVelocity(player.clientVelocity);
        VectorData coastCandidate = new VectorData(coasting.clone(), VectorData.VectorType.InputResult)
                .returnNewModified(coasting.clone(), VectorData.VectorType.ElytraTravel);

        Vector3dm boostedCoast = coasting.clone().add(0.15, 0, 0);
        assertTrue(engine.handleStartingVelocityUncertainty(player, coastCandidate, boostedCoast).distance(boostedCoast) > 0.14);
        Vector3dm slowedCoast = coasting.clone().add(-0.15, 0, 0);
        assertTrue(engine.handleStartingVelocityUncertainty(player, coastCandidate, slowedCoast).distance(slowedCoast) > 0.14);

        Vector3dm boosted = player.clientVelocity.clone();
        PredictionEngineElytra.applyFireworkBoost(boosted, ReachUtils.getLook(player, player.yaw, player.pitch));
        Vector3dm rocketGlide = glideVelocity(boosted);
        VectorData rocketCandidate = new VectorData(rocketGlide.clone(), VectorData.VectorType.Firework)
                .returnNewModified(rocketGlide.clone(), VectorData.VectorType.ElytraTravel);

        Vector3dm outward = rocketGlide.clone().add(0.12, 0, 0);
        assertTrue(engine.handleStartingVelocityUncertainty(player, rocketCandidate, outward).distance(outward) > 0.10);

        Vector3dm slowedOnGround = new Vector3dm(rocketGlide.getX() - 0.12, 0, rocketGlide.getZ());
        assertEquals(0, engine.handleStartingVelocityUncertainty(player, rocketCandidate, slowedOnGround).distance(slowedOnGround), EPS);
    }

    @Test
    void pushableAndHardEntityDoNotCompoundIntoElytraVelocityBox() {
        player.isGliding = true;
        player.wasGliding = true;
        player.uncertaintyHandler.lastPushableNear.reset();
        player.uncertaintyHandler.lastHardCollidingLerpingEntity.reset();

        PredictionEngineElytra engine = new PredictionEngineElytra();
        Vector3dm baseline = glideVelocity(player.clientVelocity);

        double outwardError = bestBoxError(engine, baseline.clone().add(0.05, 0, 0));
        assertTrue(outwardError > 0.049, "Expected outward boost to be rejected, got " + outwardError);

        assertEquals(0, bestBoxError(engine, baseline.clone().multiply(0.5)), EPS);

        player.uncertaintyHandler.lastHardCollidingLerpingEntity.tick();
        player.uncertaintyHandler.lastHardCollidingLerpingEntity.tick();
        player.uncertaintyHandler.lastHardCollidingLerpingEntity.tick();
        player.uncertaintyHandler.lastHardCollidingLerpingEntity.tick();
        assertEquals(0.0, player.uncertaintyHandler.reduceOffset(0.05), EPS);
    }

    @Test
    void sneakingNearEdgeDuringElytraDoesNotDoubleVelocity() {
        player.isGliding = true;
        player.wasGliding = true;
        player.clientVelocity = new Vector3dm(1.485, 0, 0);
        when(sneaking.getSneakingPotentialHiddenVelocity()).thenReturn(new SimpleCollisionBox(0, 0, 0, 1.485, 0, 0));

        PredictionEngineElytra engine = new PredictionEngineElytra();
        Vector3dm baseline = glideVelocity(player.clientVelocity);

        // Reject doubled velocity, un-dragged retention, and downward minX widening.
        assertTrue(bestBoxError(engine, new Vector3dm(2.5, baseline.getY(), 0)) > 0.9);
        assertTrue(bestBoxError(engine, new Vector3dm(1.485, baseline.getY(), 0)) > 0.01);
        assertTrue(bestBoxError(engine, new Vector3dm(baseline.getX() - 0.15, baseline.getY(), 0)) > 0.14);

        // Legit edge-held glider whose clientVelocity was zeroed can still recover 1.485 * 0.99F.
        player.clientVelocity = new Vector3dm(0, 0, 0);
        Vector3dm zeroBaseline = glideVelocity(player.clientVelocity);
        assertEquals(0, bestBoxError(engine, new Vector3dm(1.485 * 0.99F, zeroBaseline.getY(), 0)), EPS);
    }

    @Test
    void legacyPointThreeDoesNotLeakOnFastGlideTransition() {
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_20_5);
        when(player.supportsEndTickPreVia()).thenReturn(false);
        when(player.canSkipTicks()).thenReturn(true);
        when(player.getMovementThreshold()).thenReturn(0.03);

        player.isGliding = true;
        player.wasGliding = false;
        player.couldSkipTick = true;
        player.clientVelocity = new Vector3dm(1.5, 0, 0);
        player.fireworks.addNewFirework(1);
        player.uncertaintyHandler.tickFireworksBox();

        Vector3dm boosted = player.clientVelocity.clone();
        PredictionEngineElytra.applyFireworkBoost(boosted, ReachUtils.getLook(player, player.yaw, player.pitch));
        Vector3dm expected = glideVelocity(boosted);

        double offset = predict(new PredictionEngineElytra(), expected.clone().add(0.08, 0, 0));
        assertTrue(offset > 0.05, "Expected 0.03 glide-transition boost to be rejected, got " + offset);
    }

    @Test
    void legacy1165StepUpAndWallHitWhileGlidingDoNotGrantExcessXAcceleration() {
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_16_4);
        when(player.supportsEndTickPreVia()).thenReturn(false);

        WrappedBlockState air = WrappedBlockState.getDefaultState(ClientVersion.V_1_16_4, StateTypes.AIR);
        WrappedBlockState stone = WrappedBlockState.getDefaultState(ClientVersion.V_1_16_4, StateTypes.STONE);
        WrappedBlockState slab = WrappedBlockState.getDefaultState(ClientVersion.V_1_16_4, StateTypes.STONE_SLAB);

        WrappedBlockState fence = WrappedBlockState.getDefaultState(ClientVersion.V_1_16_4, StateTypes.OAK_FENCE);
        WrappedBlockState[] obstacle = {slab, air};
        BaseChunk floorSection = mock(BaseChunk.class);
        when(floorSection.isEmpty()).thenReturn(false);
        when(floorSection.get(org.mockito.ArgumentMatchers.any(), anyInt(), anyInt(), anyInt(), org.mockito.ArgumentMatchers.anyBoolean())).thenAnswer(call -> {
            int localY = call.getArgument(2);
            return localY == 15 ? stone : air; // y = 63
        });
        BaseChunk obstacleSection = mock(BaseChunk.class);
        when(obstacleSection.isEmpty()).thenReturn(false);
        when(obstacleSection.get(org.mockito.ArgumentMatchers.any(), anyInt(), anyInt(), anyInt(), org.mockito.ArgumentMatchers.anyBoolean())).thenAnswer(call -> {
            int localX = call.getArgument(1);
            int localY = call.getArgument(2);
            int localZ = call.getArgument(3);
            if (localX == 1 && localY == 0 && localZ == 0) return obstacle[0];
            if (localX == 1 && localY == 0 && localZ == 1) return obstacle[1];
            return air;
        });
        BaseChunk[] sections = new BaseChunk[24];
        sections[3] = floorSection;
        sections[4] = obstacleSection;
        when(player.compensatedWorld.getChunk(0, 0)).thenReturn(new Column(0, 0, sections, new long[sections.length], 0));
        when(player.compensatedWorld.getMinHeight()).thenReturn(0);
        when(player.compensatedWorld.getMaxHeight()).thenReturn(256);

        player.isGliding = true;
        player.wasGliding = true;
        player.lastOnGround = true;
        player.onGround = true;
        player.lastX = 0.4;
        player.lastY = 64.0;
        player.lastZ = 0.0;
        player.x = 1.0;
        player.y = 64.5;
        player.z = 0.0;
        player.boundingBox = new SimpleCollisionBox(0.1, 64.0, -0.3, 0.7, 64.6, 0.3);
        player.clientVelocity = new Vector3dm(0.6, 0, 0);
        player.startTickClientVel = new Vector3dm(0.6, 0, 0);
        player.actualMovement = new Vector3dm(0.6, 0.5, 0);

        // Slab step-up keeps X momentum (no horizontal collision) so X uncertainty must stay 0, not +1.20.
        new MovementTickerPlayer(player).livingEntityAIStep();
        assertTrue(player.uncertaintyHandler.isStepMovement);
        assertFalse(player.horizontalCollision);
        assertEquals(0.0, player.uncertaintyHandler.xPositiveUncertainty, EPS);
        assertEquals(0.0, player.uncertaintyHandler.xNegativeUncertainty, EPS);

        // Corner X wall hit (|vz| > |vx| gives YZX order: Z clears (1,64,0), then X hits fence at 1.375),
        // zeroing X while oldBB intersects (1,64,0) so uncertainty caps at startTickClientVel.x (0.6).
        obstacle[0] = stone;
        obstacle[1] = fence;
        player.lastX = 0.55;
        player.lastY = 64.0;
        player.lastZ = 0.9;
        player.x = 1.075;
        player.y = 64.0;
        player.z = 1.55;
        player.boundingBox = new SimpleCollisionBox(0.25, 64.0, 0.6, 0.85, 64.6, 1.2);
        player.clientVelocity = new Vector3dm(0.6, 0, 0.9);
        player.startTickClientVel = new Vector3dm(0.6, 0, 0.9);
        player.actualMovement = new Vector3dm(0.525, 0, 0);
        player.uncertaintyHandler.isStepMovement = false;

        new MovementTickerPlayer(player).livingEntityAIStep();
        assertTrue(player.horizontalCollision);
        assertEquals(0.0, player.clientVelocity.getX(), EPS);
        assertEquals(0.6, player.uncertaintyHandler.xPositiveUncertainty, EPS);
        assertEquals(0.0, player.uncertaintyHandler.xNegativeUncertainty, EPS);
    }

    private double predict(PredictionEngine engine, Vector3dm movement) {
        player.lastX = player.x;
        player.lastY = player.y;
        player.lastZ = player.z;
        player.x += movement.getX();
        player.y += movement.getY();
        player.z += movement.getZ();
        player.actualMovement = movement.clone();
        engine.guessBestMovement(0.02F, player);
        return player.predictedVelocity.vector.distance(player.actualMovement);
    }

    private double bestBoxError(PredictionEngine engine, Vector3dm movement) {
        player.actualMovement = movement.clone();
        List<VectorData> candidates = engine.applyInputsToVelocityPossibilities(
                player, Set.of(new VectorData(player.clientVelocity.clone(), VectorData.VectorType.Normal)), 0.02F);
        return candidates.stream()
                .mapToDouble(c -> engine.handleStartingVelocityUncertainty(player, c, movement).distance(movement))
                .min()
                .orElseThrow();
    }

    private Vector3dm glideVelocity(Vector3dm velocity) {
        return PredictionEngineElytra.getElytraMovement(
                player, velocity.clone(), ReachUtils.getLook(player, player.yaw, player.pitch)
        ).multiply(0.99F, 0.98F, 0.99F);
    }
}
