package ac.grim.grimac.utils.latency;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.plugin.GrimPlugin;
import ac.grim.grimac.api.storage.backend.BackendRegistry;
import ac.grim.grimac.checks.impl.combat.Reach;
import ac.grim.grimac.checks.impl.prediction.Phase;
import ac.grim.grimac.manager.PunishmentManager;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.manager.datastore.DataStoreLifecycle;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.PointThreeEstimator;
import ac.grim.grimac.predictionengine.blockeffects.CompensatedGeysers;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.update.PositionUpdate;
import ac.grim.grimac.utils.anticheat.update.PredictionComplete;
import ac.grim.grimac.utils.change.PlayerBlockHistory;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.data.BlockPlaceSnapshot;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.nmsutil.GetBoundingBox;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.world.BlockFace;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v1_16.Chunk_v1_9;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.DataPalette;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedList;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RevertedBlockPhaseTest {
    private static final Vector3i WALL_BOTTOM = new Vector3i(1, 1, 1);
    private static final Vector3i WALL_TOP = new Vector3i(1, 2, 1);
    private static final Vector3i OTHER_BLOCK = new Vector3i(2, 1, 1);

    private ConfigManager originalConfig;
    private DataStoreLifecycle originalDataStoreLifecycle;
    private GrimPlayer player;
    private CompensatedWorld world;
    private SetbackTeleportUtil setback;
    private Phase phase;
    private WrappedBlockState stone;

    @BeforeAll
    static void initialize() {
        GrimPlayerFixture.initializePacketEvents();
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
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
        when(player.checkManager.get(Reach.class)).thenReturn(mock(Reach.class));
        GrimPlayerFixture.set(player, "clientVelocity", new Vector3dm());
        GrimPlayerFixture.set(player, "punishmentManager", mock(PunishmentManager.class));
        GrimPlayerFixture.set(player, "pointThreeEstimator", mock(PointThreeEstimator.class));
        GrimPlayerFixture.set(player, "compensatedGeysers", mock(CompensatedGeysers.class));
        GrimPlayerFixture.set(player, "blockHistory", new PlayerBlockHistory());
        GrimPlayerFixture.set(player, "latencyUtils", new LatencyUtils(player));
        GrimPlayerFixture.set(player, "placeUseItemPackets", new LinkedList<BlockPlaceSnapshot>());

        world = new CompensatedWorld(player);
        GrimPlayerFixture.set(player, "compensatedWorld", world);
        BaseChunk section = new Chunk_v1_9(0, DataPalette.createForChunk());
        section.set(0, 0, 0, 0);
        world.chunks.put(0L, new Column(0, 0, new BaseChunk[]{section}, new long[1], 0));

        stone = WrappedBlockState.getDefaultState(CompensatedWorld.blockVersion, StateTypes.STONE);
        world.updateBlock(WALL_BOTTOM, stone);
        world.updateBlock(WALL_TOP, stone);
        world.updateBlock(OTHER_BLOCK, stone);

        setback = spy(new SetbackTeleportUtil(player));
        doReturn(true).when(setback).executeBlockRevertResync(anyDouble(), anyDouble(), anyDouble());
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
    void revertedBlockResetsPhaseOldBBAndSafePositionOnModernClients() {
        world.updateBlock(WALL_TOP, 0);
        WrapperPlayClientPlayerDigging finish = new WrapperPlayClientPlayerDigging(
                DiggingAction.FINISHED_DIGGING, WALL_BOTTOM, BlockFace.WEST, 1);

        world.startPredicting();
        world.updateBlock(WALL_BOTTOM, 0);
        world.stopPredicting(finish);

        movePlayer(1.2, 1.0, 1.5);
        world.onMovementTick();
        PredictionComplete insideTick = new PredictionComplete(0.0,
                new PositionUpdate(new Vector3d(0.7, 1.0, 1.5), new Vector3d(1.2, 1.0, 1.5), true, null, null, false), true);
        phase.onPredictionComplete(insideTick);
        setback.onPredictionComplete(insideTick);
        assertEquals(1.2, setback.lastKnownGoodPosition.getPos().getX(), 1e-9);

        world.handlePredictionConfirmation(1);
        assertEquals(StateTypes.STONE, world.getBlock(WALL_BOTTOM).getType());
        assertEquals(0.7, player.x, 1e-9);
        assertEquals(0.7, setback.lastKnownGoodPosition.getPos().getX(), 1e-9);

        movePlayer(0.7005, 1.0, 1.5);
        phase.onPredictionComplete(new PredictionComplete(0.0005,
                new PositionUpdate(new Vector3d(0.7, 1.0, 1.5), new Vector3d(0.7005, 1.0, 1.5), true, null, null, false), true));
        assertEquals(1.0, phase.getViolations(), 1e-6);
    }

    @Test
    void duplicateSequenceDoesNotDropEarlierPredictedBlockRevert() {
        WrapperPlayClientPlayerDigging digWall = new WrapperPlayClientPlayerDigging(
                DiggingAction.FINISHED_DIGGING, WALL_BOTTOM, BlockFace.WEST, 7);
        WrapperPlayClientPlayerDigging digOther = new WrapperPlayClientPlayerDigging(
                DiggingAction.FINISHED_DIGGING, OTHER_BLOCK, BlockFace.WEST, 7);

        world.startPredicting();
        world.updateBlock(WALL_BOTTOM, 0);
        world.stopPredicting(digWall);

        world.startPredicting();
        world.updateBlock(OTHER_BLOCK, 0);
        world.stopPredicting(digOther);

        world.handlePredictionConfirmation(7);

        assertEquals(StateTypes.STONE, world.getBlock(WALL_BOTTOM).getType());
        assertEquals(StateTypes.STONE, world.getBlock(OTHER_BLOCK).getType());
    }

    @Test
    void delayedAckAfterCrossingThroughPredictedAirForcesResyncBack() {
        WrapperPlayClientPlayerDigging digBottom = new WrapperPlayClientPlayerDigging(
                DiggingAction.FINISHED_DIGGING, WALL_BOTTOM, BlockFace.WEST, 1);

        world.startPredicting();
        world.updateBlock(WALL_BOTTOM, 0);
        world.stopPredicting(digBottom);

        movePlayer(1.5, 1.0, 1.5);
        world.onMovementTick();
        movePlayer(2.35, 1.0, 1.5);
        world.onMovementTick();

        world.handlePredictionConfirmation(1);

        assertEquals(StateTypes.STONE, world.getBlock(WALL_BOTTOM).getType());
        verify(setback, times(1)).executeBlockRevertResync(0.7, 1.0, 1.5);
    }

    @Test
    void replacingBlockAfterCrossingPredictedAirStillForcesResync() {
        WrapperPlayClientPlayerDigging dig = new WrapperPlayClientPlayerDigging(
                DiggingAction.FINISHED_DIGGING, WALL_BOTTOM, BlockFace.WEST, 1);
        WrapperPlayClientPlayerBlockPlacement placeBack = new WrapperPlayClientPlayerBlockPlacement(
                InteractionHand.MAIN_HAND, WALL_BOTTOM, BlockFace.WEST, new Vector3f(), null, false, 2);

        world.startPredicting();
        world.updateBlock(WALL_BOTTOM, 0);
        world.stopPredicting(dig);

        movePlayer(1.5, 1.0, 1.5);
        world.onMovementTick();
        movePlayer(2.35, 1.0, 1.5);
        world.onMovementTick();

        // Client puts stone back before ACK so revertBlock sees no diff, but crossing must still resync
        world.startPredicting();
        world.updateBlock(WALL_BOTTOM, stone);
        world.stopPredicting(placeBack);

        world.handlePredictionConfirmation(2);

        verify(setback, times(1)).executeBlockRevertResync(0.7, 1.0, 1.5);
    }

    @Test
    void singleTickTunnelThroughBrokenGlassPaneStillForcesResync() {
        WrappedBlockState pane = WrappedBlockState.getDefaultState(CompensatedWorld.blockVersion, StateTypes.GLASS_PANE);
        world.updateBlock(WALL_BOTTOM, pane);
        world.updateBlock(WALL_TOP, 0);
        movePlayer(1.1, 1.0, 1.5);

        WrapperPlayClientPlayerDigging dig = new WrapperPlayClientPlayerDigging(
                DiggingAction.FINISHED_DIGGING, WALL_BOTTOM, BlockFace.WEST, 1);
        world.startPredicting();
        world.updateBlock(WALL_BOTTOM, 0);
        world.stopPredicting(dig);

        // Single-tick crossing skips stopping inside the pane's [1.4375, 1.5625] box
        movePlayer(1.9, 1.0, 1.5);
        world.onMovementTick();

        world.handlePredictionConfirmation(1);

        verify(setback, times(1)).executeBlockRevertResync(1.1, 1.0, 1.5);
    }

    @Test
    void backingOutWalkingAroundOrJumpingOnTopDoesNotForceResync() {
        world.updateBlock(WALL_TOP, 0);
        WrapperPlayClientPlayerDigging digBottom = new WrapperPlayClientPlayerDigging(
                DiggingAction.FINISHED_DIGGING, WALL_BOTTOM, BlockFace.WEST, 1);

        world.startPredicting();
        world.updateBlock(WALL_BOTTOM, 0);
        world.stopPredicting(digBottom);

        movePlayer(0.9, 1.0, 1.5);
        world.onMovementTick();
        movePlayer(0.5, 1.0, 1.5);
        world.onMovementTick();
        movePlayer(0.5, 1.0, 0.4);
        world.onMovementTick();
        movePlayer(1.65, 1.0, 0.4);
        world.onMovementTick();

        world.handlePredictionConfirmation(1);

        assertEquals(StateTypes.STONE, world.getBlock(WALL_BOTTOM).getType());
        verify(setback, never()).executeBlockRevertResync(anyDouble(), anyDouble(), anyDouble());
    }

    @Test
    void deferredConfirmationBeforeQueuedPlaceImmediatelyRevertsDoor() {
        WrappedBlockState closedDoor = WrappedBlockState.getByString(
                CompensatedWorld.blockVersion, "minecraft:oak_door[facing=east,half=lower,hinge=left,open=false,powered=false]");
        WrappedBlockState openDoor = WrappedBlockState.getByString(
                CompensatedWorld.blockVersion, "minecraft:oak_door[facing=east,half=lower,hinge=left,open=true,powered=false]");
        assertEquals(StateTypes.OAK_DOOR, closedDoor.getType());
        assertEquals(StateTypes.OAK_DOOR, openDoor.getType());
        world.updateBlock(WALL_BOTTOM, closedDoor);

        WrapperPlayClientPlayerBlockPlacement place = new WrapperPlayClientPlayerBlockPlacement(
                InteractionHand.MAIN_HAND, WALL_BOTTOM, BlockFace.WEST, new Vector3f(), null, false, 1);
        player.placeUseItemPackets.add(new BlockPlaceSnapshot(place, false));

        world.handlePredictionConfirmation(1);

        player.placeUseItemPackets.poll();
        world.startPredicting();
        world.updateBlock(WALL_BOTTOM, openDoor);
        world.stopPredicting(place);
        world.clearDeferredConfirmationIfQueueEmpty();

        assertEquals(closedDoor.getGlobalId(), world.getBlock(WALL_BOTTOM).getGlobalId());
    }

    @Test
    void legacyClientRevertWithoutDigAckForcesResyncWhileLegitDoorOpenCloseDoesNot() throws ReflectiveOperationException {
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_16_4);
        world = new CompensatedWorld(player);
        GrimPlayerFixture.set(player, "compensatedWorld", world);
        BaseChunk section = new Chunk_v1_9(0, DataPalette.createForChunk());
        section.set(0, 0, 0, 0);
        world.chunks.put(0L, new Column(0, 0, new BaseChunk[]{section}, new long[1], 0));
        world.updateBlock(WALL_BOTTOM, stone);

        WrapperPlayClientPlayerDigging finish = new WrapperPlayClientPlayerDigging(
                DiggingAction.FINISHED_DIGGING, WALL_BOTTOM, BlockFace.WEST, 0);

        movePlayer(0.7, 1.0, 1.5);
        world.startPredicting();
        world.updateBlock(WALL_BOTTOM, 0);
        world.stopPredicting(finish);
        world.handleBlockBreakPrediction(finish);

        movePlayer(1.3, 1.0, 1.5);
        world.onMovementTick();
        world.updateBlock(WALL_BOTTOM, stone);
        verify(setback, times(1)).executeBlockRevertResync(0.7, 1.0, 1.5);

        // 1.16.4 door opened, walked through, then closed before the first server OPEN arrives
        clearInvocations(setback);
        WrappedBlockState closedDoor = WrappedBlockState.getByString(
                CompensatedWorld.blockVersion, "minecraft:oak_door[facing=east,half=lower,hinge=left,open=false,powered=false]");
        WrappedBlockState openDoor = WrappedBlockState.getByString(
                CompensatedWorld.blockVersion, "minecraft:oak_door[facing=east,half=lower,hinge=left,open=true,powered=false]");
        assertEquals(StateTypes.OAK_DOOR, closedDoor.getType());
        assertEquals(StateTypes.OAK_DOOR, openDoor.getType());
        world.updateBlock(WALL_BOTTOM, closedDoor);

        movePlayer(0.7, 1.0, 1.5);
        world.startPredicting();
        world.updateBlock(WALL_BOTTOM, openDoor);
        world.stopPredicting(null);

        movePlayer(1.2, 1.0, 1.5);
        world.onMovementTick();
        movePlayer(1.8, 1.0, 1.5);
        world.onMovementTick();

        world.startPredicting();
        world.updateBlock(WALL_BOTTOM, closedDoor);
        world.stopPredicting(null);

        world.updateBlock(WALL_BOTTOM, openDoor);
        world.updateBlock(WALL_BOTTOM, closedDoor);
        verify(setback, never()).executeBlockRevertResync(anyDouble(), anyDouble(), anyDouble());
    }

    private void movePlayer(double x, double y, double z) {
        player.lastX = player.x;
        player.lastY = player.y;
        player.lastZ = player.z;
        player.x = x;
        player.y = y;
        player.z = z;
        player.boundingBox = GetBoundingBox.getBoundingBoxFromPosAndSizeRaw(x, y, z, 0.6f, 1.8f);
    }
}
