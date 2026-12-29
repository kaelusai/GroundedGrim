package ac.grim.grimac.predictionengine;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.checks.impl.misc.PacketLogger;
import ac.grim.grimac.checks.impl.prediction.Phase;
import ac.grim.grimac.checks.impl.velocity.ExplosionHandler;
import ac.grim.grimac.checks.impl.velocity.KnockbackHandler;
import ac.grim.grimac.manager.LastInstanceManager;
import ac.grim.grimac.manager.SetbackGravityStepper;
import ac.grim.grimac.platform.api.PlatformLoader;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.update.PositionUpdate;
import ac.grim.grimac.utils.anticheat.update.PredictionComplete;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.PreSetbackSnapshot;
import ac.grim.grimac.utils.data.SetBackData;
import ac.grim.grimac.utils.data.TeleportData;
import ac.grim.grimac.utils.data.VectorData;
import ac.grim.grimac.utils.enums.FluidTag;
import ac.grim.grimac.utils.enums.Pose;
import ac.grim.grimac.utils.latency.CompensatedFireworks;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.nmsutil.StuckSpeed;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SneakAndRiptideFixTest {

    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @Test
    void applyHiddenSneakVelocityHandlesNormalZeroPointThreeFluidPushAndKnockback() throws Exception {
        GrimPlayer player = GrimPlayerFixture.player();
        GrimPlayerFixture.set(player, "lastInstanceManager", new LastInstanceManager(player));
        GrimPlayerFixture.set(player, "uncertaintyHandler", new UncertaintyHandler(player));
        GrimPlayerFixture.set(player, "baseTickApplied", new Vector3dm());
        when(player.getMovementThreshold()).thenReturn(0.03);

        SimpleCollisionBox hidden = new SimpleCollisionBox(-0.305, 0, -0.15, 0.15, 0, 0.15, false);
        VectorData normal = new VectorData(new Vector3dm(), VectorData.VectorType.Normal);

        // Moving at -0.6743 on X already exceeds hidden -0.305: no extra -X boost allowed.
        player.startTickClientVel = new Vector3dm(-0.6743, -0.0754, 0.0095);
        player.baseTickApplied.zero();
        SimpleCollisionBox movingBox = new SimpleCollisionBox(-0.6743, 0, 0.0095, -0.6743, 0, 0.0095, false);
        ElytraUncertainty.applyHiddenSneakVelocity(movingBox, hidden, player, normal, false);
        assertEquals(-0.6743, movingBox.minX, 1e-6);
        assertEquals(0.15, movingBox.maxZ, 1e-6);

        player.startTickClientVel = new Vector3dm(0, 0, 0);
        SimpleCollisionBox stoppedHidden = new SimpleCollisionBox(0, 0, 0, 0.25, 0, 0, false);
        SimpleCollisionBox stoppedBox = new SimpleCollisionBox(0.0, 0, 0, 0.28, 0, 0, false);
        ElytraUncertainty.applyHiddenSneakVelocity(stoppedBox, stoppedHidden, player, normal, false);
        assertEquals(0.53, stoppedBox.maxX, 1e-6);

        // Legit player with fluid push applied in-place to startTickClientVel: fluid push must not be subtracted.
        player.startTickClientVel = new Vector3dm(0.114, 0, 0);
        player.baseTickApplied.setX(0.014);
        SimpleCollisionBox fluidBox = new SimpleCollisionBox(0.114, 0, 0, 0.394, 0, 0, false);
        ElytraUncertainty.applyHiddenSneakVelocity(fluidBox, stoppedHidden, player, normal, false);
        assertEquals(0.394 + 0.15, fluidBox.maxX, 1e-6);
        player.baseTickApplied.zero();

        // 0.03 candidate starts from 0 (not startTickClientVel): only v003 is subtracted, avoiding vanilla edge FP.
        player.startTickClientVel = new Vector3dm(0.1551, 0, 0);
        player.uncertaintyHandler.boxTermScratch[UncertaintyHandler.TERM_POINT_THREE_H] = 0.0846;
        VectorData zeroPointThree = new VectorData(new Vector3dm(), VectorData.VectorType.ZeroPointZeroThree);
        SimpleCollisionBox zptBox = new SimpleCollisionBox(0.13 - 0.0846, 0, 0, 0.13 + 0.0846, 0, 0, false);
        SimpleCollisionBox zptHidden = new SimpleCollisionBox(0, 0, 0, 0.1551, 0, 0, false);
        ElytraUncertainty.applyHiddenSneakVelocity(zptBox, zptHidden, player, zeroPointThree, false);
        assertEquals(0.13 + 0.03 + 0.1551, zptBox.maxX, 1e-6);

        // Knockback replaces prior velocity in vanilla: hidden sneak must not expand KB candidates.
        VectorData kb = new VectorData(new Vector3dm(), VectorData.VectorType.Knockback);
        SimpleCollisionBox kbBox = new SimpleCollisionBox(0, 0, 0, 0.4, 0, 0, false);
        ElytraUncertainty.applyHiddenSneakVelocity(kbBox, stoppedHidden, player, kb, false);
        assertEquals(0.4, kbBox.maxX, 1e-6);
    }

    @Test
    void sneakingEstimatorResetsOnBlockOffsetsAndAbsoluteGrimSetbackRestoresSnapshot() throws Exception {
        GrimPlayer player = GrimPlayerFixture.player();
        player.friction = 0.91f;
        player.x = 8.5;
        player.y = 70.0;
        player.z = 8.5;
        player.pose = Pose.STANDING;
        player.clientVelocity = new Vector3dm();
        player.stuckSpeedMultiplier = StuckSpeed.NONE;
        player.lastStuckSpeedMultiplier = StuckSpeed.NONE;
        GrimPlayerFixture.set(player, "lastInstanceManager", new LastInstanceManager(player));
        GrimPlayerFixture.set(player, "uncertaintyHandler", new UncertaintyHandler(player));
        CompensatedFireworks fireworks = mock(CompensatedFireworks.class);
        GrimPlayerFixture.set(fireworks, "possibleVelocities", new java.util.ArrayList<>());
        GrimPlayerFixture.set(player, "fireworks", fireworks);
        GrimPlayerFixture.set(player, "pointThreeEstimator", new PointThreeEstimator(player));
        when(player.checkManager.getExplosionHandler()).thenReturn(mock(ExplosionHandler.class));
        when(player.checkManager.getKnockbackHandler()).thenReturn(mock(KnockbackHandler.class));
        when(player.checkManager.get(Phase.class)).thenReturn(mock(Phase.class));

        SneakingEstimator estimator = new SneakingEstimator(player);
        when(player.checkManager.get(SneakingEstimator.class)).thenReturn(estimator);

        PreSetbackSnapshot cleanSnapshot = PreSetbackSnapshot.capture(player);

        player.getSetbackTeleportUtil().blockOffsets = false;
        player.uncertaintyHandler.stuckOnEdge.reset();
        player.uncertaintyHandler.lastStuckWest.reset();
        player.predictedVelocity = new VectorData(new Vector3dm(), VectorData.VectorType.Normal);
        estimator.storePossibleVelocities(List.of(new VectorData(new Vector3dm(-0.8, 0, 0), VectorData.VectorType.Normal)), 0.1f);
        estimator.onPredictionComplete(new PredictionComplete(0, mock(PositionUpdate.class), true));
        assertTrue(estimator.getSneakingPotentialHiddenVelocity().minX < -0.5);

        player.getSetbackTeleportUtil().blockOffsets = true;
        estimator.onPredictionComplete(new PredictionComplete(0, mock(PositionUpdate.class), true));
        assertEquals(0.0, estimator.getSneakingPotentialHiddenVelocity().minX, 1e-6);
        player.getSetbackTeleportUtil().blockOffsets = false;

        estimator.storePossibleVelocities(List.of(new VectorData(new Vector3dm(-0.8, 0, 0), VectorData.VectorType.Normal)), 0.1f);
        estimator.onPredictionComplete(new PredictionComplete(0, mock(PositionUpdate.class), true));
        player.lastWasClimbing = 0.1176;
        player.canSwimHop = true;
        player.stuckSpeedMultiplier = StuckSpeed.COBWEB;
        player.lastStuckSpeedMultiplier = StuckSpeed.COBWEB;
        player.uncertaintyHandler.lastStuckSpeedMultiplier.reset();
        player.wasTouchingWater = true;
        player.wasTouchingLava = true;
        player.fluidOnEyes = FluidTag.WATER;
        player.onGround = true;
        player.lastOnGround = true;
        player.pose = Pose.SWIMMING;
        player.uncertaintyHandler.lastHardCollidingLerpingEntity.reset();
        player.uncertaintyHandler.collidingEntities.add(3);
        player.uncertaintyHandler.xPositiveUncertainty = 0.39;
        player.uncertaintyHandler.pistonX.add(0.5);
        player.packetStateData.tickEndsSinceBaseTick = 0;

        TeleportData tpData = new TeleportData(
                new Vector3d(8.5, 70.0, 8.5), 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), 10, 1);
        SetBackData setback = new SetBackData(tpData, 0, 0, new Vector3dm(-0.5, -0.0784, 0), false, false);
        setback.setPreSetbackSnapshot(cleanSnapshot);
        PositionUpdate tpUpdate = new PositionUpdate(new Vector3d(8.5, 70.0, 8.5), new Vector3d(8.5, 70.0, 8.5), false, setback, tpData, true);

        MovementCheckRunner runner = mock(MovementCheckRunner.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(runner, "player", player);
        var handleTeleport = MovementCheckRunner.class.getDeclaredMethod("handleTeleport", PositionUpdate.class);
        handleTeleport.setAccessible(true);
        handleTeleport.invoke(runner, tpUpdate);

        assertEquals(0.0, estimator.getSneakingPotentialHiddenVelocity().minX, 1e-6);
        assertFalse(player.uncertaintyHandler.stuckOnEdge.hasOccurredSince(5));
        assertFalse(player.uncertaintyHandler.lastStuckWest.hasOccurredSince(5));
        assertFalse(player.uncertaintyHandler.lastHardCollidingLerpingEntity.hasOccurredSince(5));
        assertFalse(player.uncertaintyHandler.wasAffectedByStuckSpeed());
        assertEquals(0.0, player.lastWasClimbing, 1e-6);
        assertFalse(player.canSwimHop);
        assertSame(StuckSpeed.NONE, player.stuckSpeedMultiplier);
        assertSame(StuckSpeed.NONE, player.lastStuckSpeedMultiplier);
        assertFalse(player.wasTouchingWater);
        assertFalse(player.wasTouchingLava);
        assertNull(player.fluidOnEyes);
        assertFalse(player.onGround);
        assertFalse(player.lastOnGround);
        assertEquals(Pose.STANDING, player.pose);
        assertEquals(0.0, player.uncertaintyHandler.xPositiveUncertainty, 1e-6);
        assertEquals(2, player.packetStateData.tickEndsSinceBaseTick);
    }

    @Test
    void pluginTeleportPreservesVanillaCobwebStateWhileClearingStaleSneakState() throws Exception {
        GrimPlayer player = GrimPlayerFixture.player();
        player.x = 8.5;
        player.y = 70.0;
        player.z = 8.5;
        player.clientVelocity = new Vector3dm();
        player.stuckSpeedMultiplier = StuckSpeed.COBWEB;
        player.lastStuckSpeedMultiplier = StuckSpeed.COBWEB;
        GrimPlayerFixture.set(player, "lastInstanceManager", new LastInstanceManager(player));
        GrimPlayerFixture.set(player, "uncertaintyHandler", new UncertaintyHandler(player));
        CompensatedFireworks fireworks = mock(CompensatedFireworks.class);
        GrimPlayerFixture.set(fireworks, "possibleVelocities", new java.util.ArrayList<>());
        GrimPlayerFixture.set(player, "fireworks", fireworks);
        GrimPlayerFixture.set(player, "pointThreeEstimator", new PointThreeEstimator(player));
        when(player.checkManager.getExplosionHandler()).thenReturn(mock(ExplosionHandler.class));
        when(player.checkManager.getKnockbackHandler()).thenReturn(mock(KnockbackHandler.class));
        when(player.checkManager.get(Phase.class)).thenReturn(mock(Phase.class));

        TeleportData tpData = new TeleportData(
                new Vector3d(8.5, 70.0, 8.5), 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), 10, 1);
        SetBackData pluginTp = new SetBackData(tpData, 0, 0, null, false, true);
        PositionUpdate tpUpdate = new PositionUpdate(new Vector3d(8.5, 70.0, 8.5), new Vector3d(8.5, 70.0, 8.5), false, pluginTp, tpData, true);

        MovementCheckRunner runner = mock(MovementCheckRunner.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(runner, "player", player);
        var handleTeleport = MovementCheckRunner.class.getDeclaredMethod("handleTeleport", PositionUpdate.class);
        handleTeleport.setAccessible(true);
        handleTeleport.invoke(runner, tpUpdate);

        assertSame(StuckSpeed.COBWEB, player.stuckSpeedMultiplier);
        assertSame(StuckSpeed.COBWEB, player.lastStuckSpeedMultiplier);
    }

    @Test
    void riptideSpinAttackTicksStaysNonPositiveWithoutByteWraparound() throws Exception {
        GrimPlayer player = GrimPlayerFixture.player();
        player.x = 8.5;
        player.y = 87.7;
        player.z = 8.5;
        player.hasGravity = true;
        player.getSetbackTeleportUtil().hasAcceptedSpawnTeleport = true;
        when(player.getSetbackTeleportUtil().isInsideUnloadedChunkAt(anyDouble(), anyDouble())).thenReturn(false);
        when(player.compensatedEntities.self.getAttributeValue(com.github.retrooper.packetevents.protocol.attribute.Attributes.GRAVITY)).thenReturn(0.08);
        when(player.compensatedWorld.getBlock(anyInt(), anyInt(), anyInt())).thenReturn(
                com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState.getDefaultState(
                        ac.grim.grimac.utils.latency.CompensatedWorld.blockVersion,
                        com.github.retrooper.packetevents.protocol.world.states.type.StateTypes.AIR));

        player.riptideSpinAttackTicks = -1;
        for (int i = 0; i < 300; i++) {
            if (player.riptideSpinAttackTicks >= 0) {
                player.riptideSpinAttackTicks--;
            }
            assertEquals(-1, player.riptideSpinAttackTicks);
            assertTrue(SetbackGravityStepper.canApplyGravity(player, new Vector3d(8.5, 87.7, 8.5)));
        }

        player.riptideSpinAttackTicks = 20;
        int positiveTicks = 0;
        int nonNegativeTicks = 0;
        for (int i = 0; i < 200; i++) {
            if (player.riptideSpinAttackTicks > 0) positiveTicks++;
            if (player.riptideSpinAttackTicks >= 0) {
                nonNegativeTicks++;
                player.riptideSpinAttackTicks--;
            }
        }
        assertEquals(20, positiveTicks);
        assertEquals(21, nonNegativeTicks);
        assertEquals(-1, player.riptideSpinAttackTicks);
    }

    @Test
    void packetLoggerLogsPreViaCancelledEntityAction(@TempDir Path tempDir) throws Exception {
        PlatformLoader previousLoader = GrimAPI.INSTANCE.getLoader();
        try {
            PlatformLoader loader = mock(PlatformLoader.class, RETURNS_DEEP_STUBS);
            when(loader.getPlugin().getDataFolder()).thenReturn(tempDir.toFile());
            GrimPlayerFixture.set(GrimAPI.INSTANCE, "loader", loader);

            GrimPlayer player = GrimPlayerFixture.player();
            User user = mock(User.class);
            when(user.getProfile()).thenReturn(new UserProfile(UUID.randomUUID(), "TestPlayer"));
            GrimPlayerFixture.set(player, "user", user);

            PacketLogger logger = mock(PacketLogger.class, CALLS_REAL_METHODS);
            GrimPlayerFixture.set(logger, "player", player);
            GrimPlayerFixture.set(logger, "filter", PacketLogger.Filter.ALL);
            GrimPlayerFixture.set(logger, "side", PacketLogger.Side.BOTH);
            GrimPlayerFixture.set(logger, "tickCounter", new java.util.concurrent.atomic.AtomicInteger());
            assertTrue(logger.start());

            PacketReceiveEvent cancelledEvent = mock(PacketReceiveEvent.class);
            when(cancelledEvent.getPacketType()).thenReturn(PacketType.Play.Client.ENTITY_ACTION);
            when(cancelledEvent.isCancelled()).thenReturn(true);
            when(cancelledEvent.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
            doReturn(new WrapperPlayClientEntityAction(1, WrapperPlayClientEntityAction.Action.START_FLYING_WITH_ELYTRA, 0))
                    .when(cancelledEvent).getLastUsedWrapper();

            logger.onCancelledPacketReceive(cancelledEvent);
            logger.stop();

            File logsDir = new File(tempDir.toFile(), "logs/packets");
            File[] files = logsDir.listFiles();
            assertNotNull(files);
            assertEquals(1, files.length);
            List<String> lines = Files.readAllLines(files[0].toPath());
            assertEquals(2, lines.size());
            assertTrue(lines.get(1).contains("ENTITY_ACTION"));
            assertTrue(lines.get(1).contains("START_FLYING_WITH_ELYTRA"));
            assertTrue(lines.get(1).contains("cancelled=true"));
        } finally {
            GrimPlayerFixture.set(GrimAPI.INSTANCE, "loader", previousLoader);
        }
    }
}
