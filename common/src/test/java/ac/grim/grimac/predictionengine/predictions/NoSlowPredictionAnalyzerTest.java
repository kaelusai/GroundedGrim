package ac.grim.grimac.predictionengine.predictions;

import ac.grim.grimac.checks.impl.movement.NoSlow;
import ac.grim.grimac.checks.impl.velocity.ExplosionHandler;
import ac.grim.grimac.checks.impl.velocity.KnockbackHandler;
import ac.grim.grimac.manager.LastInstanceManager;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.PointThreeEstimator;
import ac.grim.grimac.predictionengine.SneakingEstimator;
import ac.grim.grimac.predictionengine.UncertaintyHandler;
import ac.grim.grimac.predictionengine.predictions.input.InputTransformer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.KnownInput;
import ac.grim.grimac.utils.data.MainSupportingBlockData;
import ac.grim.grimac.utils.data.VectorData;
import ac.grim.grimac.utils.data.VehicleData;
import ac.grim.grimac.utils.data.VelocityData;
import ac.grim.grimac.utils.data.packetentity.PacketEntity;
import ac.grim.grimac.utils.data.tags.SyncedTags;
import ac.grim.grimac.utils.latency.CompensatedFireworks;
import ac.grim.grimac.utils.latency.CompensatedInventory;
import ac.grim.grimac.utils.math.TrigHandler;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.nmsutil.StuckSpeed;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemUseEffects;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import it.unimi.dsi.fastutil.objects.Object2DoubleOpenHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NoSlowPredictionAnalyzerTest {
    private static final double EPS = 1e-4;
    private GrimPlayer player;
    private KnockbackHandler knockback;
    private NoSlow noSlow;

    @BeforeAll
    static void initPacketEvents() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        player = GrimPlayerFixture.player();
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
        when(player.supportsEndTickPreVia()).thenReturn(true);
        when(player.getPossibleVelocities()).thenCallRealMethod();
        when(player.getPossibleVelocitiesMinusKnockback()).thenCallRealMethod();
        when(player.compensatedEntities.self.getAttributeValue(Attributes.GRAVITY)).thenReturn(0.08);

        GrimPlayerFixture.set(player, "lastInstanceManager", new LastInstanceManager(player));
        GrimPlayerFixture.set(player, "trigHandler", new TrigHandler(player));
        GrimPlayerFixture.set(player, "fireworks", new CompensatedFireworks(player));
        GrimPlayerFixture.set(player, "tagManager", mock(SyncedTags.class, RETURNS_DEEP_STUBS));
        GrimPlayerFixture.set(player, "vehicleData", new VehicleData());
        GrimPlayerFixture.set(player, "baseTickWaterPushing", new Vector3dm());
        GrimPlayerFixture.set(player, "baseTickAddition", new Vector3dm());
        GrimPlayerFixture.set(player, "fluidHeight", new Object2DoubleOpenHashMap<>());
        GrimPlayerFixture.set(player, "movementThisTick", new ArrayDeque<>());
        GrimPlayerFixture.set(player, "finalMovementsThisTick", new ArrayList<>());
        PointThreeEstimator pointThree = mock(PointThreeEstimator.class);
        when(pointThree.canPredictNextVerticalMovement()).thenReturn(true);
        GrimPlayerFixture.set(player, "pointThreeEstimator", pointThree);
        GrimPlayerFixture.set(player, "uncertaintyHandler", new UncertaintyHandler(player));

        CompensatedInventory inventory = mock(CompensatedInventory.class);
        ItemStack apple = ItemStack.builder().type(ItemTypes.APPLE).amount(1).build();
        when(inventory.getItemInHand(any())).thenReturn(apple);
        GrimPlayerFixture.set(player, "inventory", inventory);

        knockback = mock(KnockbackHandler.class);
        ExplosionHandler explosion = mock(ExplosionHandler.class);
        noSlow = mock(NoSlow.class);
        when(player.checkManager.getKnockbackHandler()).thenReturn(knockback);
        when(player.checkManager.getExplosionHandler()).thenReturn(explosion);
        when(player.checkManager.getNoSlow()).thenReturn(noSlow);
        SneakingEstimator sneaking = mock(SneakingEstimator.class);
        when(sneaking.getSneakingPotentialHiddenVelocity()).thenReturn(new SimpleCollisionBox());
        when(player.checkManager.get(SneakingEstimator.class)).thenReturn(sneaking);

        WrappedBlockState air = WrappedBlockState.getDefaultState(ClientVersion.V_1_21_4, StateTypes.AIR);
        when(player.compensatedWorld.getBlock(anyInt(), anyInt(), anyInt())).thenReturn(air);
        when(player.compensatedWorld.getBlock(anyDouble(), anyDouble(), anyDouble())).thenReturn(air);
        when(player.compensatedWorld.getBlockType(anyDouble(), anyDouble(), anyDouble())).thenReturn(StateTypes.AIR);
        BaseChunk[] sections = new BaseChunk[24];
        when(player.compensatedWorld.getChunk(anyInt(), anyInt())).thenAnswer(call ->
                new Column(call.getArgument(0), call.getArgument(1), sections, new long[sections.length], 0));

        player.y = player.lastY = 64;
        player.yaw = player.lastYaw = 0; // +Z forward
        player.friction = 0.546F;
        player.onGround = true;
        player.lastOnGround = true;
        player.stuckSpeedMultiplier = StuckSpeed.NONE;
        player.mainSupportingBlockData = MainSupportingBlockData.AIR_OFF_GROUND;
        player.boundingBox = new SimpleCollisionBox(-0.3, 64, -0.3, 0.3, 65.8, 0.3);
        player.clientVelocity = new Vector3dm(0, 0, 0);
        player.packetStateData.setSlowedByUsingItem(true);
        player.packetStateData.knownInput = new KnownInput(true, false, false, false, false, false, false);
    }

    @AfterEach
    void restoreServerVersion() {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
    }

    @Test
    void fullNoSlowOnGroundProjectsExactExcessAndGain() {
        runPrediction(new PredictionEngineNormal(), 0.1F, new Vector3dm(0, 0, 0.098));

        ArgumentCaptor<Double> eff = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<Double> gain = ArgumentCaptor.forClass(Double.class);
        verify(noSlow).handlePredictionAnalysis(eff.capture(), gain.capture());
        assertEquals(0.0784, gain.getValue(), EPS);
        assertEquals(0.0784, eff.getValue(), EPS);
    }

    @Test
    void jumpWithNoSlowDoesNotPruneNonFlipJumpCandidate() {
        player.lastOnGround = true;
        player.onGround = false;
        player.packetStateData.knownInput = new KnownInput(true, false, false, false, true, false, false);

        runPrediction(new PredictionEngineNormal(), 0.1F, new Vector3dm(0, 0.42, 0.098));

        ArgumentCaptor<Double> eff = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<Double> gain = ArgumentCaptor.forClass(Double.class);
        verify(noSlow).handlePredictionAnalysis(eff.capture(), gain.capture());
        assertEquals(0.0784, gain.getValue(), EPS);
        assertEquals(0.0784, eff.getValue(), EPS);
    }

    @Test
    void knockbackWithFlipStillPreservesKbWinnerAndReportsNoSlow() {
        player.likelyKB = new VelocityData(1, 10, false, new Vector3dm(0.4, 0, 0));

        runPrediction(new PredictionEngineNormal(), 0.1F, new Vector3dm(0.4, 0, 0.098));

        assertTrue(player.predictedVelocity.isKnockback());
        assertTrue(player.predictedVelocity.isFlipItem());

        ArgumentCaptor<Double> eff = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<Double> gain = ArgumentCaptor.forClass(Double.class);
        verify(noSlow).handlePredictionAnalysis(eff.capture(), gain.capture());
        assertEquals(0.0784, eff.getValue(), EPS);
        assertEquals(0.0784, gain.getValue(), EPS);
    }

    @Test
    void bouncyBlockDoesNotSubtractThreeCentimetersFromNoSlow() {
        player.uncertaintyHandler.isSteppingOnBouncyBlock = true;
        when(player.isPointThree()).thenReturn(false);

        runPrediction(new PredictionEngineNormal(), 0.02F, new Vector3dm(0, 0, 0.0196));

        ArgumentCaptor<Double> eff = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<Double> gain = ArgumentCaptor.forClass(Double.class);
        verify(noSlow).handlePredictionAnalysis(eff.capture(), gain.capture());
        assertEquals(0.01568, gain.getValue(), EPS);
        assertEquals(0.01568, eff.getValue(), EPS);
    }

    @Test
    void climbableClampProducesZeroGainWhenBothVectorsClampToPointFifteen() {
        player.isClimbing = true;
        player.clientVelocity = new Vector3dm(0, 0, 0.14);

        runPrediction(new PredictionEngineNormal(), 0.1F, new Vector3dm(0, 0, 0.15));

        verify(noSlow).handlePredictionAnalysis(0.0, 0.0);
    }

    @Test
    void zeroUseEffectsSpeedMultiplierStillDetectsFullNoSlow() {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_11);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_11);
        ItemStack zeroSpeedItem = ItemStack.builder().type(ItemTypes.APPLE).amount(1)
                .component(ComponentTypes.USE_EFFECTS, new ItemUseEffects(true, false, 0.0F)).build();
        when(player.inventory.getItemInHand(InteractionHand.MAIN_HAND)).thenReturn(zeroSpeedItem);

        runPrediction(new PredictionEngineNormal(), 0.1F, new Vector3dm(0, 0, 0.098));

        ArgumentCaptor<Double> eff = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<Double> gain = ArgumentCaptor.forClass(Double.class);
        verify(noSlow).handlePredictionAnalysis(eff.capture(), gain.capture());
        assertEquals(0.098, gain.getValue(), EPS);
        assertEquals(0.098, eff.getValue(), EPS);
    }

    @Test
    void useEffectsSpeedMultiplierRequiresBothServerAndClient12111() {
        ItemStack customSpeedItem = ItemStack.builder().type(ItemTypes.APPLE).amount(1)
                .component(ComponentTypes.USE_EFFECTS, new ItemUseEffects(true, false, 0.6F)).build();
        when(player.inventory.getItemInHand(InteractionHand.MAIN_HAND)).thenReturn(customSpeedItem);

        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_11);
        assertEquals(0.2F, InputTransformer.MODERN_INPUT_TRANSFORMER.getItemUseSpeedMultiplier(player), 1e-6);

        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_11);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
        assertEquals(0.2F, InputTransformer.MODERN_INPUT_TRANSFORMER.getItemUseSpeedMultiplier(player), 1e-6);

        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_11);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_11);
        assertEquals(0.6F, InputTransformer.MODERN_INPUT_TRANSFORMER.getItemUseSpeedMultiplier(player), 1e-6);
    }

    @Test
    void shouldSimulateStuckSpeedScalesDenominatorToUnstuckGain() {
        player.stuckSpeedMultiplier = StuckSpeed.COBWEB;
        player.uncertaintyHandler.shouldSimulateStuckSpeed = true;
        player.uncertaintyHandler.stuckSpeedMultiplierMask = StuckSpeed.COBWEB.getIndex();
        player.uncertaintyHandler.minimumStuckSpeedMultiplierMask = StuckSpeed.COBWEB.getIndex();
        when(player.isForceStuckSpeed()).thenReturn(true);

        // Actual movement matches unslowed*cobweb (0.0245), while c* is slowed*cobweb (0.0049).
        runPrediction(new PredictionEngineNormal(), 0.1F, new Vector3dm(0, 0, 0.0245));

        ArgumentCaptor<Double> eff = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<Double> gain = ArgumentCaptor.forClass(Double.class);
        verify(noSlow).handlePredictionAnalysis(eff.capture(), gain.capture());
        assertEquals(0.0196, eff.getValue(), EPS);
        // Scaled from 0.0196 by (1.0 / 0.25) = 0.0784 so edge mask errors are not amplified 4x.
        assertEquals(0.0784, gain.getValue(), EPS);
    }

    @Test
    void skipsAnalysisWhenGlidingOrInVehicle() {
        player.isGliding = true;
        runPrediction(new PredictionEngineDualState(), 0.02F, new Vector3dm(0, 0, 0.098));
        verify(noSlow, never()).handlePredictionAnalysis(anyDouble(), anyDouble());

        player.isGliding = false;
        player.wasGliding = true;
        runPrediction(new PredictionEngineDualState(), 0.02F, new Vector3dm(0, 0, 0.098));
        verify(noSlow, never()).handlePredictionAnalysis(anyDouble(), anyDouble());

        player.wasGliding = false;
        PacketEntity boat = mock(PacketEntity.class);
        when(boat.getType()).thenReturn(EntityTypes.OAK_BOAT);
        when(boat.getAttributeValue(Attributes.SCALE)).thenReturn(1.0);
        when(player.compensatedEntities.self.getRiding()).thenReturn(boat);
        when(player.inVehicle()).thenReturn(true);
        runPrediction(new PredictionEngineNormal(), 0.1F, new Vector3dm(0, 0, 0.098));
        verify(noSlow, never()).handlePredictionAnalysis(anyDouble(), anyDouble());
    }

    @Test
    void wallHugProjectsAlongPostCollisionDirection() {
        WrappedBlockState stone = WrappedBlockState.getDefaultState(ClientVersion.V_1_21_4, StateTypes.STONE);
        WrappedBlockState air = WrappedBlockState.getDefaultState(ClientVersion.V_1_21_4, StateTypes.AIR);
        BaseChunk wallSection = mock(BaseChunk.class);
        when(wallSection.isEmpty()).thenReturn(false);
        when(wallSection.get(any(), anyInt(), anyInt(), anyInt(), anyBoolean())).thenAnswer(call -> {
            int localZ = call.getArgument(3);
            return localZ == 1 ? stone : air;
        });
        BaseChunk[] wallSections = new BaseChunk[24];
        wallSections[(64 >> 4) - (-64 >> 4)] = wallSection;
        when(player.compensatedWorld.getChunk(anyInt(), anyInt())).thenAnswer(call -> {
            int cx = call.getArgument(0);
            int cz = call.getArgument(1);
            BaseChunk[] sec = (cx == 0 && cz == 0) ? wallSections : new BaseChunk[24];
            return new Column(cx, cz, sec, new long[sec.length], 0);
        });
        player.z = player.lastZ = 0.7; // boundingBox maxZ = 1.0, flush against stone wall at z = 1
        player.boundingBox = new SimpleCollisionBox(-0.3, 64, 0.4, 0.3, 65.8, 1.0);
        player.packetStateData.knownInput = new KnownInput(true, false, true, false, false, false, false);

        // Moving diagonally (+X left, +Z forward) with yaw=0: Z is blocked by wall, X moves at full unslowed ~0.0707.
        double fullDiagX = 0.1 / Math.sqrt(2.0);
        runPrediction(new PredictionEngineNormal(), 0.1F, new Vector3dm(fullDiagX, 0, 0));

        ArgumentCaptor<Double> eff = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<Double> gain = ArgumentCaptor.forClass(Double.class);
        verify(noSlow).handlePredictionAnalysis(eff.capture(), gain.capture());
        assertEquals(fullDiagX - 0.0196, gain.getValue(), 0.002);
        // Post-collision projection captures 100% of excess along X (eff == gain, not cos^2 = 50%).
        assertEquals(gain.getValue(), eff.getValue(), 0.002);
    }

    @Test
    void pointThreeEstimatorUsesSlowedBrakingOn19To1211() {
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21);
        when(player.supportsEndTickPreVia()).thenReturn(false);
        when(player.canSkipTicks()).thenReturn(true);
        when(player.getMovementThreshold()).thenReturn(0.03);
        player.actualMovement = new Vector3dm();

        PointThreeEstimator estimator = new PointThreeEstimator(player);
        Set<VectorData> partialNoSlowStart = Set.of(new VectorData(new Vector3dm(0.0566, 0, 0), VectorData.VectorType.Normal));
        // Slowed braking is 0.1 * 0.2 = 0.02, leaving 0.0566 - 0.02 = 0.0366 >= 0.03.
        assertFalse(estimator.determineCanSkipTick(0.1F, partialNoSlowStart));

        Set<VectorData> legitSlowedStart = Set.of(new VectorData(new Vector3dm(0.0107, 0, 0), VectorData.VectorType.Normal));
        assertTrue(estimator.determineCanSkipTick(0.1F, legitSlowedStart));

        player.packetStateData.setSlowedByUsingItem(false);
        assertTrue(estimator.determineCanSkipTick(0.1F, partialNoSlowStart));
    }

    private void runPrediction(PredictionEngine engine, float speed, Vector3dm movement) {
        player.lastX = player.x;
        player.lastY = player.y;
        player.lastZ = player.z;
        player.x += movement.getX();
        player.y += movement.getY();
        player.z += movement.getZ();
        player.actualMovement = movement.clone();
        engine.guessBestMovement(speed, player);
    }
}
