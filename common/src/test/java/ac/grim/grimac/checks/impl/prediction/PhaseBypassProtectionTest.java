package ac.grim.grimac.checks.impl.prediction;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.plugin.GrimPlugin;
import ac.grim.grimac.api.storage.backend.BackendRegistry;
import ac.grim.grimac.checks.impl.combat.Reach;
import ac.grim.grimac.checks.impl.packetorder.PacketOrderO;
import ac.grim.grimac.checks.impl.verbose.VerboseCodecs;
import ac.grim.grimac.manager.PunishmentManager;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.manager.datastore.DataStoreLifecycle;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.PointThreeEstimator;
import ac.grim.grimac.predictionengine.blockeffects.CompensatedGeysers;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.update.PositionUpdate;
import ac.grim.grimac.utils.anticheat.update.PredictionComplete;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.data.SetBackData;
import ac.grim.grimac.utils.data.TeleportData;
import ac.grim.grimac.utils.enums.Pose;
import ac.grim.grimac.utils.latency.CompensatedWorld;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.nmsutil.GetBoundingBox;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v1_16.Chunk_v1_9;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.DataPalette;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateType;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PhaseBypassProtectionTest {
    private ConfigManager originalConfig;
    private DataStoreLifecycle originalDataStoreLifecycle;
    private GrimPlayer player;
    private CompensatedWorld world;
    private SetbackTeleportUtil setback;
    private Phase phase;

    @BeforeAll
    static void initialize() {
        GrimPlayerFixture.initializePacketEvents();
        VerboseCodecs.ensureRegistered();
    }

    @BeforeEach
    void setup() throws ReflectiveOperationException {
        originalConfig = GrimAPI.INSTANCE.getConfigManager().getConfig();
        originalDataStoreLifecycle = GrimAPI.INSTANCE.getDataStoreLifecycle();
        ConfigManager config = mock(ConfigManager.class);
        when(config.getBooleanElse(anyString(), anyBoolean())).thenAnswer(c -> c.getArgument(1));
        when(config.getDoubleElse(anyString(), anyDouble())).thenAnswer(c -> c.getArgument(1));
        when(config.getIntElse(anyString(), anyInt())).thenAnswer(c -> c.getArgument(1));
        when(config.getStringElse(anyString(), anyString())).thenAnswer(c -> c.getArgument(1));
        GrimPlayerFixture.set(GrimAPI.INSTANCE.getConfigManager(), "config", config);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "dataStoreLifecycle", new DataStoreLifecycle(mock(GrimPlugin.class), mock(BackendRegistry.class)));

        player = GrimPlayerFixture.player();
        player.riptideSpinAttackTicks = -1;
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
        when(player.getMovementThreshold()).thenReturn(0.0002);
        when(player.getMaxUpStep()).thenReturn(0.6f);
        when(player.supportsEndTick()).thenReturn(true);
        when(player.checkManager.get(Reach.class)).thenReturn(mock(Reach.class));
        GrimPlayerFixture.set(player, "clientVelocity", new Vector3dm());
        GrimPlayerFixture.set(player, "punishmentManager", mock(PunishmentManager.class));
        GrimPlayerFixture.set(player, "pointThreeEstimator", mock(PointThreeEstimator.class));
        GrimPlayerFixture.set(player, "compensatedGeysers", mock(CompensatedGeysers.class));

        world = new CompensatedWorld(player);
        GrimPlayerFixture.set(player, "compensatedWorld", world);
        BaseChunk section = new Chunk_v1_9(0, DataPalette.createForChunk());
        section.set(0, 0, 0, 0);
        world.chunks.put(0L, new Column(0, 0, new BaseChunk[]{section}, new long[1], 0));

        setBlock(1, 1, 1, StateTypes.STONE);
        setBlock(1, 2, 1, StateTypes.STONE);

        setback = spy(new SetbackTeleportUtil(player));
        doReturn(true).when(setback).executeViolationSetback();
        when(player.getSetbackTeleportUtil()).thenReturn(setback);

        movePlayer(0.7, 1.0, 1.5);
        setback.lastKnownGoodPosition = new SetbackTeleportUtil.SetbackPosWithVector(new Vector3d(0.7, 1.0, 1.5), new Vector3dm());

        phase = new Phase(player);
        when(player.checkManager.get(Phase.class)).thenReturn(phase);
    }

    @AfterEach
    void tearDown() throws ReflectiveOperationException {
        GrimPlayerFixture.set(GrimAPI.INSTANCE.getConfigManager(), "config", originalConfig);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "dataStoreLifecycle", originalDataStoreLifecycle);
    }

    @Test
    void firstLocalWallCrossingAfterFarPositionSeedStillFlags() {
        int cx = 1520 >> 4;
        int cz = -1520 >> 4;
        BaseChunk section = new Chunk_v1_9(0, DataPalette.createForChunk());
        section.set(0, 0, 0, 0);
        BaseChunk[] sections = new BaseChunk[16];
        sections[4] = section;
        world.chunks.put(CompensatedWorld.chunkPositionToLong(cx, cz),
                new Column(cx, cz, sections, new long[16], 0));
        setBlock(1521, 65, -1520, StateTypes.STONE);
        setBlock(1521, 66, -1520, StateTypes.STONE);
        world.onMovementTick();
        world.onMovementTick();
        world.onMovementTick();

        movePlayer(1520.5, 65, -1519.5);
        phase.seedOldBB(player.boundingBox);
        // A later mutation of the caller's box must not change the stored spawn position.
        player.boundingBox.offset(2, 0, 0);
        movePlayer(1522.5, 65, -1519.5);
        phase.onPredictionComplete(prediction(0, false));
        assertEquals(1, phase.getViolations(), 1e-6);
        verify(setback).executeViolationSetback();
        verify(player, never()).timedOut();
    }

    @Test
    void clearingAnUnconsumedSeedDoesNotKeepAPreRespawnWallCrossing() {
        phase.seedOldBB(player.boundingBox);
        phase.clearAnchor();
        setback.hasAcceptedSpawnTeleport = true;
        movePlayer(2.5, 1, 1.5);
        phase.onPredictionComplete(prediction(0, false));
        assertEquals(0, phase.getViolations(), 1e-6);
        movePlayer(1.95, 1, 1.5);
        phase.onPredictionComplete(prediction(0, false));
        assertEquals(1, phase.getViolations(), 1e-6);
        verify(setback).executeViolationSetback();
        verify(player, never()).timedOut();
    }

    @Test
    void firstMicroClipSetbacksImmediatelyAndDoesNotPoisonSafePosition() {
        movePlayer(0.7005, 1.0, 1.5);

        PredictionComplete complete = prediction(0.0005, false);
        phase.onPredictionComplete(complete);
        setback.onPredictionComplete(complete);

        assertEquals(1.0, phase.getViolations(), 1e-6);
        assertTrue(phase.wasDirtyLastTick());
        verify(setback, times(1)).executeViolationSetback();
        assertEquals(0.7, setback.lastKnownGoodPosition.getPos().getX(), 1e-9);
    }

    @Test
    void higherSetbackVlStillProtectsLastKnownGoodPositionFromPoisoning() throws ReflectiveOperationException {
        GrimPlayerFixture.set(phase, "setbackVL", 2.0f);

        movePlayer(0.7005, 1.0, 1.5);
        PredictionComplete tick1 = prediction(0.0005, false);
        phase.onPredictionComplete(tick1);
        setback.onPredictionComplete(tick1);

        verify(setback, never()).executeViolationSetback();
        assertTrue(phase.wasDirtyLastTick());
        assertEquals(0.7, setback.lastKnownGoodPosition.getPos().getX(), 1e-9);

        PredictionComplete tick2 = prediction(0.0005, false);
        phase.onPredictionComplete(tick2);
        verify(setback, times(1)).executeViolationSetback();
        assertEquals(0.7, setback.lastKnownGoodPosition.getPos().getX(), 1e-9);
    }

    @Test
    void pearlEdgeClipPushingDeeperIntoWallFlagsBeforeBlockPushFlip() {
        movePlayer(1.0, 1.0, 1.5);
        PredictionComplete tp = prediction(0.0, true);
        phase.onPredictionComplete(tp);
        setback.onPredictionComplete(tp);
        assertEquals(0.0, phase.getViolations(), 1e-6);
        assertEquals(1.0, setback.lastKnownGoodPosition.getPos().getX(), 1e-9);

        movePlayer(1.05, 1.0, 1.5);
        PredictionComplete deepen = prediction(0.0, false);
        phase.onPredictionComplete(deepen);
        setback.onPredictionComplete(deepen);
        assertEquals(0.0, phase.getViolations(), 1e-6);
        assertTrue(phase.wasDirtyLastTick());
        assertEquals(1.0, setback.lastKnownGoodPosition.getPos().getX(), 1e-9);

        movePlayer(1.27, 1.0, 1.5);
        PredictionComplete push = prediction(0.0, false);
        phase.onPredictionComplete(push);
        setback.onPredictionComplete(push);
        assertEquals(1.0, phase.getViolations(), 1e-6);
        verify(setback, times(1)).executeViolationSetback();
        assertEquals(1.0, setback.lastKnownGoodPosition.getPos().getX(), 1e-9);
    }

    @Test
    void jumpingWhileEdgeClippedCannotResetEntryAnchor() {
        movePlayer(1.0, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, true));

        movePlayer(1.25, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));
        assertEquals(0.0, phase.getViolations(), 1e-6);

        // Jump high enough to exceed MIN_TRACKED_HEIGHT_OVER_FEET on bottom block, then push deeper
        movePlayer(1.25, 1.55, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));
        movePlayer(1.27, 1.45, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));

        assertEquals(1.0, phase.getViolations(), 1e-6);
    }

    @Test
    void pearlEdgeClipExitingBackToEntrySideNeverFlags() {
        movePlayer(1.0, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, true));

        movePlayer(0.85, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));
        movePlayer(0.65, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));

        assertEquals(0.0, phase.getViolations(), 1e-6);
        verify(setback, never()).executeViolationSetback();
    }

    @Test
    void breakingWallWhileEdgeClippedAllowsCleanWalkThrough() {
        movePlayer(1.0, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, true));

        setBlock(1, 1, 1, StateTypes.AIR);
        setBlock(1, 2, 1, StateTypes.AIR);

        movePlayer(2.35, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));

        assertEquals(0.0, phase.getViolations(), 1e-6);
    }

    @Test
    void centeredSandDropAndCaveInAllowFreeExit() {
        movePlayer(1.5, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, true));

        movePlayer(1.9, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));
        movePlayer(2.35, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));
        assertEquals(0.0, phase.getViolations(), 1e-6);

        // Off-center gravel cave-in where entry side (0, 1, 1) is also blocked lets vanilla push east
        setBlock(0, 1, 1, StateTypes.GRAVEL);
        setBlock(0, 2, 1, StateTypes.GRAVEL);
        movePlayer(1.2, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, true));

        movePlayer(1.35, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));
        movePlayer(2.35, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));
        assertEquals(0.0, phase.getViolations(), 1e-6);
    }

    @Test
    void multiBoxStairsAndClosingDoorDoNotFalse() {
        setBlock(1, 2, 1, StateTypes.AIR);
        WrappedBlockState stairs = WrappedBlockState.getByString(
                CompensatedWorld.blockVersion, "minecraft:oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]");
        assertEquals(StateTypes.OAK_STAIRS, stairs.getType());
        world.updateBlock(new Vector3i(1, 1, 1), stairs);

        movePlayer(1.3, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, true));

        movePlayer(1.25, 1.0, 1.56);
        phase.onPredictionComplete(prediction(0.0, false));
        assertEquals(0.0, phase.getViolations(), 1e-6);

        WrappedBlockState lowerDoor = WrappedBlockState.getByString(
                CompensatedWorld.blockVersion, "minecraft:oak_door[facing=east,half=lower,hinge=left,open=false,powered=false]");
        WrappedBlockState upperDoor = WrappedBlockState.getByString(
                CompensatedWorld.blockVersion, "minecraft:oak_door[facing=east,half=upper,hinge=left,open=false,powered=false]");
        assertEquals(StateTypes.OAK_DOOR, lowerDoor.getType());
        assertEquals(StateTypes.OAK_DOOR, upperDoor.getType());
        world.updateBlock(new Vector3i(1, 1, 1), lowerDoor);
        world.updateBlock(new Vector3i(1, 2, 1), upperDoor);

        movePlayer(0.95, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, true));
        movePlayer(1.15, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));
        movePlayer(1.5, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));
        assertEquals(0.0, phase.getViolations(), 1e-6);
    }

    @Test
    void tunnelingThroughThinGlassPaneAndDiagonalSeamAndVClipFlag() {
        WrappedBlockState paneSouth = WrappedBlockState.getByString(
                CompensatedWorld.blockVersion, "minecraft:glass_pane[east=false,north=false,south=true,waterlogged=false,west=false]");
        WrappedBlockState paneNorth = WrappedBlockState.getByString(
                CompensatedWorld.blockVersion, "minecraft:glass_pane[east=false,north=true,south=false,waterlogged=false,west=false]");
        assertEquals(StateTypes.GLASS_PANE, paneSouth.getType());
        assertEquals(StateTypes.GLASS_PANE, paneNorth.getType());
        world.updateBlock(new Vector3i(1, 1, 1), paneSouth);
        world.updateBlock(new Vector3i(1, 2, 1), paneSouth);
        world.updateBlock(new Vector3i(1, 1, 2), paneNorth);
        world.updateBlock(new Vector3i(1, 2, 2), paneNorth);
        world.onMovementTick();
        world.onMovementTick();
        world.onMovementTick();

        movePlayer(1.1, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, true));
        movePlayer(1.9, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));
        verify(setback, times(1)).executeViolationSetback();

        movePlayer(1.1, 1.0, 1.65);
        phase.onPredictionComplete(prediction(0.0, true));
        movePlayer(1.9, 1.0, 2.35);
        phase.onPredictionComplete(prediction(0.0, false));
        verify(setback, times(2)).executeViolationSetback();

        setBlock(3, 2, 3, StateTypes.STONE);
        world.onMovementTick();
        world.onMovementTick();
        world.onMovementTick();
        movePlayer(3.5, 3.1, 3.5);
        phase.onPredictionComplete(prediction(0.0, true));
        movePlayer(3.5, 0.0, 3.5);
        phase.onPredictionComplete(prediction(0.0, false));
        verify(setback, times(3)).executeViolationSetback();
    }

    @Test
    void walkingAroundCornerStepUpAndGroundRiptideDoNotFalseSweptCheck() {
        world.onMovementTick();
        world.onMovementTick();
        world.onMovementTick();

        movePlayer(0.65, 1.0, 1.1);
        phase.onPredictionComplete(prediction(0.0, true));
        movePlayer(1.15, 1.0, 0.5);
        phase.onPredictionComplete(prediction(0.0, false));
        assertEquals(0.0, phase.getViolations(), 1e-6);

        setBlock(1, 1, 1, StateTypes.FLOWER_POT);
        setBlock(1, 2, 1, StateTypes.AIR);
        world.onMovementTick();
        world.onMovementTick();
        world.onMovementTick();
        movePlayer(0.95, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, true));
        movePlayer(2.05, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));
        assertEquals(0.0, phase.getViolations(), 1e-6);

        setBlock(1, 1, 1, StateTypes.STONE);
        world.onMovementTick();
        world.onMovementTick();
        world.onMovementTick();
        movePlayer(0.6, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, true));
        player.packetStateData.tryingToRiptide = true;
        movePlayer(2.5, 1.8, 1.5);
        phase.onPredictionComplete(prediction(0.0, false));
        player.packetStateData.tryingToRiptide = false;
        assertEquals(0.0, phase.getViolations(), 1e-6);
    }

    @Test
    void impossibleStandingOrCrouchingCrawlEntryFlagsWhileWaterAndRiptideDoNot() {
        setBlock(1, 1, 1, StateTypes.AIR);
        setBlock(1, 2, 1, StateTypes.STONE);
        world.onMovementTick();
        world.onMovementTick();
        world.onMovementTick();

        movePlayer(0.65, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, true));

        player.x = 0.85;
        player.y = 1.0;
        player.z = 1.5;
        player.prePose = Pose.STANDING;
        player.prePoseBoundingBox = GetBoundingBox.getBoundingBoxFromPosAndSizeRaw(0.85, 1.0, 1.5, 0.6f, 1.8f);
        player.pose = Pose.SWIMMING;
        player.boundingBox = GetBoundingBox.getBoundingBoxFromPosAndSizeRaw(0.85, 1.0, 1.5, 0.6f, 0.6f);
        phase.onPredictionComplete(prediction(0.0, false));
        verify(setback, times(1)).executeViolationSetback();

        movePlayer(0.65, 1.0, 1.5);
        player.pose = Pose.CROUCHING;
        player.boundingBox = GetBoundingBox.getBoundingBoxFromPosAndSizeRaw(0.65, 1.0, 1.5, 0.6f, 1.5f);
        phase.onPredictionComplete(prediction(0.0, true));

        player.x = 0.85;
        player.prePose = Pose.CROUCHING;
        player.prePoseBoundingBox = GetBoundingBox.getBoundingBoxFromPosAndSizeRaw(0.85, 1.0, 1.5, 0.6f, 1.5f);
        player.pose = Pose.SWIMMING;
        player.boundingBox = GetBoundingBox.getBoundingBoxFromPosAndSizeRaw(0.85, 1.0, 1.5, 0.6f, 0.6f);
        phase.onPredictionComplete(prediction(0.0, false));
        verify(setback, times(2)).executeViolationSetback();

        // Riptide in the rain entering a 1-block gap before server metadata round-trip must not flag
        movePlayer(0.65, 1.0, 1.5);
        phase.onPredictionComplete(prediction(0.0, true));
        player.riptideSpinAttackTicks = 18;
        player.x = 0.85;
        player.prePose = Pose.STANDING;
        player.prePoseBoundingBox = GetBoundingBox.getBoundingBoxFromPosAndSizeRaw(0.85, 1.0, 1.5, 0.6f, 1.8f);
        player.pose = Pose.SWIMMING;
        player.boundingBox = GetBoundingBox.getBoundingBoxFromPosAndSizeRaw(0.85, 1.0, 1.5, 0.6f, 0.6f);
        phase.onPredictionComplete(prediction(0.0, false));
        verify(setback, times(2)).executeViolationSetback();
    }

    @Test
    void packetOrderOIgnoresPreSpawnPongsWithoutAllowingMidTickTeleportBypass() {
        PacketOrderO orderO = new PacketOrderO(player);
        setback.hasAcceptedSpawnTeleport = false;

        PacketReceiveEvent posRot = mock(PacketReceiveEvent.class);
        when(posRot.getPacketType()).thenReturn(PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION);
        PacketReceiveEvent pong = mock(PacketReceiveEvent.class);
        when(pong.getPacketType()).thenReturn(PacketType.Play.Client.PONG);
        PacketReceiveEvent tickEnd = mock(PacketReceiveEvent.class);
        when(tickEnd.getPacketType()).thenReturn(PacketType.Play.Client.CLIENT_TICK_END);

        orderO.onPacketReceive(posRot);
        for (int i = 0; i < 24; i++) {
            orderO.onPacketReceive(pong);
        }
        assertEquals(0.0, orderO.getViolations(), 1e-6);

        setback.hasAcceptedSpawnTeleport = true;
        orderO.onPacketReceive(posRot);
        orderO.onPacketReceive(pong);
        assertEquals(1.0, orderO.getViolations(), 1e-6);

        player.packetStateData.lastPacketWasTeleport = true;
        orderO.onPacketReceive(posRot);
        player.packetStateData.lastPacketWasTeleport = false;
        orderO.onPacketReceive(pong);
        assertEquals(2.0, orderO.getViolations(), 1e-6);

        orderO.onPacketReceive(tickEnd);
        player.packetStateData.lastPacketWasTeleport = true;
        orderO.onPacketReceive(posRot);
        player.packetStateData.lastPacketWasTeleport = false;
        orderO.onPacketReceive(pong);
        assertEquals(2.0, orderO.getViolations(), 1e-6);
    }

    private void setBlock(int x, int y, int z, StateType type) {
        world.updateBlock(new Vector3i(x, y, z), WrappedBlockState.getDefaultState(CompensatedWorld.blockVersion, type));
    }

    private void movePlayer(double x, double y, double z) {
        player.lastX = player.x;
        player.lastY = player.y;
        player.lastZ = player.z;
        player.x = x;
        player.y = y;
        player.z = z;
        player.pose = Pose.STANDING;
        player.prePoseBoundingBox = null;
        player.boundingBox = GetBoundingBox.getBoundingBoxFromPosAndSizeRaw(x, y, z, 0.6f, 1.8f);
    }

    private PredictionComplete prediction(double offset, boolean teleport) {
        SetBackData sb = teleport ? new SetBackData(new TeleportData(new Vector3d(player.x, player.y, player.z), 0, 0, null, RelativeFlag.NONE, 0, 0), 0, 0, null, false, true) : null;
        PositionUpdate update = new PositionUpdate(new Vector3d(player.lastX, player.lastY, player.lastZ),
                new Vector3d(player.x, player.y, player.z), true, sb, null, teleport);
        return new PredictionComplete(offset, update, true);
    }
}
