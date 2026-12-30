package ac.grim.grimac.events.packets;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsN;
import ac.grim.grimac.checks.impl.prediction.Phase;
import ac.grim.grimac.manager.CheckManager;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.platform.api.PlatformLoader;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.api.scheduler.EntityScheduler;
import ac.grim.grimac.platform.api.scheduler.PlatformScheduler;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.PlayerDataManager;
import ac.grim.grimac.utils.anticheat.update.PositionUpdate;
import ac.grim.grimac.utils.anticheat.update.PredictionComplete;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.IntToObjectPair;
import ac.grim.grimac.utils.data.VehicleData;
import ac.grim.grimac.utils.data.packetentity.PacketEntity;
import ac.grim.grimac.utils.data.packetentity.PacketEntitySelf;
import ac.grim.grimac.utils.enums.Pose;
import ac.grim.grimac.utils.latency.CompensatedEntities;
import ac.grim.grimac.utils.latency.CompensatedWorld;
import ac.grim.grimac.utils.latency.FreezeDetector;
import ac.grim.grimac.utils.latency.LatencyUtils;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.nmsutil.GetBoundingBox;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.protocol.world.Difficulty;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.protocol.world.dimension.DimensionTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRespawn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class PacketServerTeleportTest {
    private ConfigManager originalConfig;
    private PlayerDataManager originalPlayers;
    private PlatformLoader originalLoader;

    @BeforeAll
    static void initialize() {
        GrimPlayerFixture.initializePacketEvents();
        assertNotNull(CompensatedWorld.blockVersion);
    }

    @BeforeEach
    void setupConfig() throws Exception {
        originalConfig = GrimAPI.INSTANCE.getConfigManager().getConfig();
        originalPlayers = GrimAPI.INSTANCE.getPlayerDataManager();
        originalLoader = GrimAPI.INSTANCE.getLoader();
        ConfigManager config = mock(ConfigManager.class);
        when(config.getBooleanElse(anyString(), anyBoolean())).thenAnswer(c -> c.getArgument(1));
        when(config.getDoubleElse(anyString(), anyDouble())).thenAnswer(c -> c.getArgument(1));
        when(config.getIntElse(anyString(), anyInt())).thenAnswer(c -> c.getArgument(1));
        when(config.getStringElse(anyString(), anyString())).thenAnswer(c -> c.getArgument(1));
        GrimPlayerFixture.set(GrimAPI.INSTANCE.getConfigManager(), "config", config);
    }

    @AfterEach
    void restoreState() throws Exception {
        GrimPlayerFixture.set(GrimAPI.INSTANCE.getConfigManager(), "config", originalConfig);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", originalPlayers);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "loader", originalLoader);
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
    }

    @Test
    void firstPositionSeedsPhaseWithoutTouchingWorldOrBorder() throws Exception {
        GrimPlayer player = createPlayer();
        Phase phase = player.checkManager.get(Phase.class);

        PacketServerTeleport.initializeFirstPosition(player, 1520.5, 65.0, -1519.5, 90.0f, 0.0f);
        verify(player.checkManager, never()).get(PacketWorldBorder.class);

        assertEquals(1520.2, player.boundingBox.minX, 1e-6);
        assertEquals(65.0, player.boundingBox.minY, 1e-6);
        assertEquals(-1519.8, player.boundingBox.minZ, 1e-6);

        player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, 1520.7, 65.0, -1519.5);
        PositionUpdate update = new PositionUpdate(
                new Vector3d(1520.5, 65.0, -1519.5), new Vector3d(1520.7, 65.0, -1519.5), true, null, null, false);
        assertDoesNotThrow(() -> phase.onPredictionComplete(new PredictionComplete(0, update, true)));
        verify(player, never()).timedOut();

        SimpleCollisionBox anchored = phaseOldBB(phase);
        assertNotNull(anchored);
        assertEquals(1520.4, anchored.minX, 1e-6);
        assertEquals(65.0, anchored.minY, 1e-6);
        assertEquals(-1519.8, anchored.minZ, 1e-6);
    }

    @Test
    void firstPositionIgnoresNonFiniteCoordsAndLegacy17AppliesEyeHeightOffset() throws Exception {
        GrimPlayer player = createPlayer();
        PacketServerTeleport.initializeFirstPosition(player, Double.NaN, 65.0, Double.POSITIVE_INFINITY, 0f, 0f);
        assertEquals(0.0, player.x, 1e-6);
        assertEquals(0.0, player.z, 1e-6);

        User user = registerPlayer(player);
        PacketSendEvent event = mockTeleportEvent(user, ServerVersion.V_1_7_10, 100.5, 66.62, -100.5);
        new PacketServerTeleport().onPacketSend(event);

        assertEquals(100.5, player.x, 1e-6);
        assertEquals(65.0, player.y, 1e-6);
        assertEquals(-100.5, player.z, 1e-6);
        assertEquals(65.0, player.boundingBox.minY, 1e-6);
    }

    @Test
    void doubleJoinAndPostRespawnTeleportSeedAtTransactionOrder() throws Exception {
        GrimPlayer player = createPlayer();
        User user = registerPlayer(player);
        Phase phase = player.checkManager.get(Phase.class);
        PacketServerTeleport listener = new PacketServerTeleport();

        PacketSendEvent first = mockTeleportEvent(user, ServerVersion.V_1_21_11, 0.5, 64.0, 0.5);
        listener.onPacketSend(first);
        first.getTasksAfterSend().forEach(Runnable::run);

        phase.clearAnchor();
        assertNull(phaseOldBB(phase));

        PacketSendEvent second = mockTeleportEvent(user, ServerVersion.V_1_21_11, 1520.5, 65.0, -1519.5);
        listener.onPacketSend(second);
        int secondTx = player.lastTransactionSent.get();
        second.getTasksAfterSend().forEach(Runnable::run);

        assertEquals(0.2, player.boundingBox.minX, 1e-6);

        player.lastTransactionReceived.set(secondTx);
        player.latencyUtils.handleNettySyncTransaction(secondTx);

        assertEquals(1520.2, player.boundingBox.minX, 1e-6);
        assertEquals(65.0, player.boundingBox.minY, 1e-6);
        assertEquals(-1519.8, player.boundingBox.minZ, 1e-6);

        player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, 1520.7, 65.0, -1519.5);
        PositionUpdate update = new PositionUpdate(
                new Vector3d(1520.5, 65.0, -1519.5), new Vector3d(1520.7, 65.0, -1519.5), true, null, null, false);
        assertDoesNotThrow(() -> phase.onPredictionComplete(new PredictionComplete(0, update, true)));
        verify(player, never()).timedOut();
    }

    @Test
    void firstRelativeTeleportUsesTheEntityDestinationOnceAndWaitsForConfirmation() throws Exception {
        for (ClientVersion version : List.of(ClientVersion.V_1_8, ClientVersion.V_1_16_4, ClientVersion.V_1_21_11)) {
            GrimPlayer player = createPlayer();
            when(player.getClientVersion()).thenReturn(version);
            User user = registerPlayer(player);
            var tasks = mockServerPosition(player);
            var listener = new PacketServerTeleport();
            var packet = mockTeleportEvent(user, ServerVersion.V_1_16_5, 2, 65, -2);
            var original = (WrapperPlayServerPlayerPositionAndLook) packet.getLastUsedWrapper();
            original.setRelative(RelativeFlag.X, true);
            original.setRelative(RelativeFlag.Z, true);
            original.setRelative(RelativeFlag.PITCH, true);
            original.setTeleportId(42);
            listener.onPacketSend(packet);
            verify(packet).setCancelled(true);
            var util = player.getSetbackTeleportUtil();
            assertTrue(util.pendingTeleports.isEmpty());
            assertNull(util.lastKnownGoodPosition);
            assertTrue(util.shouldBlockMovement());
            assertEquals(1, tasks.size());
            tasks.remove().run();
            var captor = org.mockito.ArgumentCaptor.forClass(WrapperPlayServerPlayerPositionAndLook.class);
            verify(user).sendPacket(captor.capture());
            var absolute = captor.getValue();
            assertEquals(42, absolute.getTeleportId());
            assertTrue(absolute.isRelativeFlag(RelativeFlag.PITCH));
            assertFalse(absolute.isRelativeFlag(RelativeFlag.X));
            assertFalse(absolute.isRelativeFlag(RelativeFlag.Z));
            assertEquals(new Vector3d(1520.5, 65, -1519.5), absolute.getPosition());
            var sent = mockTeleportEvent(user, ServerVersion.V_1_16_5, 0, 0, 0);
            doReturn(absolute).when(sent).getLastUsedWrapper();
            listener.onPacketSend(sent);
            assertEquals(1, util.pendingTeleports.size());
            assertEquals(absolute.getPosition(), util.lastKnownGoodPosition.getPos());
            assertFalse(util.hasAcceptedSpawnTeleport);
            player.lastTransactionReceived.set(player.lastTransactionSent.get());
            assertTrue(util.checkTeleportQueue(1520.5, 65, -1519.5, 90, 0).isTeleport());
            assertTrue(util.hasAcceptedSpawnTeleport);
        }
    }

    @Test
    void temporaryInvalidSpawnCoordinatesRetryWithoutDroppingMotionOrAbsoluteAxes() throws Exception {
        GrimPlayer player = createPlayer();
        User user = registerPlayer(player);
        var tasks = mockServerPosition(player);
        var event = mockTeleportEvent(user, ServerVersion.V_1_21_11, 2, 65, -1519.5);
        var original = (WrapperPlayServerPlayerPositionAndLook) event.getLastUsedWrapper();
        original.setRelative(RelativeFlag.X, true);
        original.setRelative(RelativeFlag.ROTATE_DELTA, true);
        original.setDeltaMovement(new Vector3d(0.1, 0.2, 0.3));
        original.setTeleportId(51);
        new PacketServerTeleport().onPacketSend(event);
        verify(event).setCancelled(true);

        when(player.platformPlayer.getPosition()).thenReturn(new Vector3d(Double.NaN, 0, 0), new Vector3d(1550.5, 95, 10));
        tasks.remove().run();
        verify(user, never()).sendPacket(any(WrapperPlayServerPlayerPositionAndLook.class));
        assertTrue(player.getSetbackTeleportUtil().shouldBlockMovement());
        assertEquals(1, tasks.size());
        tasks.remove().run();
        var sent = org.mockito.ArgumentCaptor.forClass(WrapperPlayServerPlayerPositionAndLook.class);
        verify(user).sendPacket(sent.capture());
        assertEquals(new Vector3d(1550.5, 65, -1519.5), sent.getValue().getPosition());
        assertEquals(51, sent.getValue().getTeleportId());
        assertTrue(sent.getValue().isRelativeFlag(RelativeFlag.ROTATE_DELTA));
        assertEquals(original.getDeltaMovement(), sent.getValue().getDeltaMovement());
        assertTrue(tasks.isEmpty());
    }

    @Test
    void invalidRelativeSpawnStopsRetryingAndWaitsForANewServerDestination() throws Exception {
        GrimPlayer player = createPlayer();
        User user = registerPlayer(player);
        var tasks = mockServerPosition(player);
        when(player.platformPlayer.getPosition()).thenReturn(null);
        var packet = mockTeleportEvent(user, ServerVersion.V_1_16_5, 0, 0, 0);
        ((WrapperPlayServerPlayerPositionAndLook) packet.getLastUsedWrapper()).setRelative(RelativeFlag.Y, true);
        var listener = new PacketServerTeleport();
        listener.onPacketSend(packet);
        for (int attempt = 0; attempt < 5; attempt++) tasks.remove().run();
        assertTrue(tasks.isEmpty());
        verify(user, never()).sendPacket(any(WrapperPlayServerPlayerPositionAndLook.class));
        var util = player.getSetbackTeleportUtil();
        assertNull(util.lastKnownGoodPosition);
        assertTrue(util.shouldBlockMovement());

        listener.onPacketSend(mockTeleportEvent(user, ServerVersion.V_1_16_5, 1520.5, 65, -1519.5));
        player.lastTransactionReceived.set(player.lastTransactionSent.get());
        assertTrue(util.checkTeleportQueue(1520.5, 65, -1519.5, 90, 0).isTeleport());
    }

    @Test
    void respawnCancelsAnOlderRelativeRetryButACancelledRespawnPreservesIt() throws Exception {
        GrimPlayer player = createPlayer();
        User user = registerPlayer(player);
        var tasks = mockServerPosition(player);
        var packet = mockTeleportEvent(user, ServerVersion.V_1_16_5, 2, 65, -2);
        ((WrapperPlayServerPlayerPositionAndLook) packet.getLastUsedWrapper()).setRelative(RelativeFlag.X, true);
        new PacketServerTeleport().onPacketSend(packet);
        var cancelled = respawnEvent(player);
        when(cancelled.isCancelled()).thenReturn(true);
        new PacketPlayerRespawn().onPacketSend(cancelled);
        when(player.platformPlayer.getPosition()).thenReturn(null);
        tasks.remove().run();
        assertEquals(1, tasks.size());

        sendRespawn(player);
        when(player.platformPlayer.getPosition()).thenReturn(new Vector3d(1550.5, 95, 10));
        tasks.remove().run();
        verify(user, never()).sendPacket(any(WrapperPlayServerPlayerPositionAndLook.class));
        assertTrue(tasks.isEmpty());
    }

    @Test
    void newerServerPositionSupersedesDeferredRelativeSpawn() throws Exception {
        GrimPlayer player = createPlayer();
        User user = registerPlayer(player);
        var tasks = mockServerPosition(player);
        var listener = new PacketServerTeleport();
        var packet = mockTeleportEvent(user, ServerVersion.V_1_16_5, 2, 65, -2);
        ((WrapperPlayServerPlayerPositionAndLook) packet.getLastUsedWrapper()).setRelative(RelativeFlag.X, true);
        listener.onPacketSend(packet);
        listener.onPacketSend(mockTeleportEvent(user, ServerVersion.V_1_16_5, 20.5, 65, -19.5));
        tasks.remove().run();
        verify(user, never()).sendPacket(any(WrapperPlayServerPlayerPositionAndLook.class));
        assertEquals(1, player.getSetbackTeleportUtil().pendingTeleports.size());
        assertEquals(20.5, player.getSetbackTeleportUtil().lastKnownGoodPosition.getPos().getX());
    }

    private static ArrayDeque<Runnable> mockServerPosition(GrimPlayer player) throws Exception {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        player.platformPlayer = mock(PlatformPlayer.class);
        when(player.platformPlayer.isOnline()).thenReturn(true);
        when(player.platformPlayer.getPosition()).thenReturn(new Vector3d(1520.5, 71, -1519.5));
        PlatformLoader loader = mock(PlatformLoader.class);
        PlatformScheduler scheduler = mock(PlatformScheduler.class);
        EntityScheduler entities = mock(EntityScheduler.class);
        when(loader.getScheduler()).thenReturn(scheduler);
        when(scheduler.getEntityScheduler()).thenReturn(entities);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "loader", loader);
        doAnswer(call -> {
            tasks.add(call.getArgument(2));
            return null;
        }).when(entities).execute(eq(player.platformPlayer), any(), any(), any(), eq(1L));
        doAnswer(call -> {
            call.<Runnable>getArgument(0).run();
            return null;
        }).when(player).runSafely(any());
        return tasks;
    }

    @Test
    void absoluteRespawnTeleportToleratesVehicleIdPendingTransactionCleanup() throws Exception {
        GrimPlayer player = createPlayer();
        User user = registerPlayer(player);
        PacketServerTeleport listener = new PacketServerTeleport();
        listener.onPacketSend(mockTeleportEvent(user, ServerVersion.V_1_21_11, 0.5, 64.0, 0.5));

        var setback = player.getSetbackTeleportUtil();
        setback.hasAcceptedSpawnTeleport = false;
        setback.lastKnownGoodPosition = null;
        player.checkManager.get(Phase.class).clearAnchor();
        player.compensatedEntities.serverPlayerVehicle = 77;

        listener.onPacketSend(mockTeleportEvent(user, ServerVersion.V_1_21_11, 1520.5, 65.0, -1519.5));
        assertEquals(new Vector3d(1520.5, 65.0, -1519.5), setback.lastKnownGoodPosition.getPos());
        int transaction = player.lastTransactionSent.get();
        player.lastTransactionReceived.set(transaction);
        player.latencyUtils.handleNettySyncTransaction(transaction);
        assertEquals(1520.2, player.boundingBox.minX, 1e-6);
        assertEquals(-1519.8, player.boundingBox.minZ, 1e-6);
        assertFalse(setback.hasAcceptedSpawnTeleport);
        verify(player, never()).timedOut();
    }

    @Test
    void modernVehiclePreservesAnExistingSafePosition() throws Exception {
        GrimPlayer player = createPlayer();
        User user = registerPlayer(player);
        PacketServerTeleport listener = new PacketServerTeleport();
        listener.onPacketSend(mockTeleportEvent(user, ServerVersion.V_1_21_11, 0.5, 64.0, 0.5));
        player.compensatedEntities.serverPlayerVehicle = 77;
        listener.onPacketSend(mockTeleportEvent(user, ServerVersion.V_1_21_11, 1520.5, 65.0, -1519.5));
        assertEquals(new Vector3d(0.5, 64, 0.5), player.getSetbackTeleportUtil().lastKnownGoodPosition.getPos());
    }

    @Test
    void relativePositionWithKnownServerAnchorAddsTheOffsetExactlyOnce() throws Exception {
        GrimPlayer player = createPlayer();
        User user = registerPlayer(player);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_16_4);
        PacketServerTeleport listener = new PacketServerTeleport();
        listener.onPacketSend(mockTeleportEvent(user, ServerVersion.V_1_16_5, 1520.5, 65, -1519.5));
        PacketSendEvent next = mockTeleportEvent(user, ServerVersion.V_1_16_5, 1.0, 65, -1519.5);
        var teleport = (WrapperPlayServerPlayerPositionAndLook) next.getLastUsedWrapper();
        teleport.setRelative(RelativeFlag.X, true);
        listener.onPacketSend(next);
        assertEquals(new Vector3d(1521.5, 65, -1519.5), player.getSetbackTeleportUtil().lastKnownGoodPosition.getPos());
    }

    private static PacketSendEvent respawnEvent(GrimPlayer player) {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_16_5);
        var respawn = new WrapperPlayServerRespawn(DimensionTypes.OVERWORLD, "world_spawn", Difficulty.NORMAL,
                0L, GameMode.SURVIVAL, GameMode.SURVIVAL, false, false, WrapperPlayServerRespawn.KEEP_ALL_DATA, null, null);
        PacketSendEvent event = mock(PacketSendEvent.class);
        when(event.getPacketType()).thenReturn(PacketType.Play.Server.RESPAWN);
        when(event.getUser()).thenReturn(player.user);
        when(event.getServerVersion()).thenReturn(ServerVersion.V_1_16_5);
        doReturn(respawn).when(event).getLastUsedWrapper();
        when(event.getTasksAfterSend()).thenReturn(new ArrayList<>());
        return event;
    }

    private static void sendRespawn(GrimPlayer player) {
        var event = respawnEvent(player);
        new PacketPlayerRespawn().onPacketSend(event);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    @Test
    void cancelledRespawnKeepsThePendingTeleportAndOpenWindow() throws Exception {
        GrimPlayer player = playerInRemovedCart();
        var util = player.getSetbackTeleportUtil();
        var target = util.getRequiredSetBack();
        int expectedTx = player.lastTransactionSent.get();
        player.hasInventoryOpen = true;
        player.compensatedEntities.serverPlayerVehicle = 84;
        var event = respawnEvent(player);
        new PacketPlayerWindow().onPacketSend(event);
        // A HIGHEST listener can still cancel a packet that reached LOWEST.
        when(event.isCancelled()).thenReturn(true);
        var respawn = new PacketPlayerRespawn();
        respawn.onPacketSend(event);

        assertEquals(expectedTx, player.lastTransactionSent.get());
        assertTrue(event.getTasksAfterSend().isEmpty());
        assertSame(target, util.getRequiredSetBack());
        assertTrue(util.hasAcceptedSpawnTeleport);
        assertEquals(84, player.compensatedEntities.serverPlayerVehicle);
        assertTrue(player.hasInventoryOpen);
        assertTrue(util.checkTeleportQueue(1520.5, 65, -1519.5, 90, 0).isTeleport());
        assertTrue(target.isComplete());
        assertEquals(PacketListenerPriority.MONITOR, respawn.getPriority());
    }

    @Test
    void realRespawnRejectsOldPlayerAndVehicleConfirmations() throws Exception {
        GrimPlayer player = playerInRemovedCart();
        var util = player.getSetbackTeleportUtil();
        assertTrue(util.wasRecentTeleportDestination(1520.5, 65, -1519.5));
        player.vehicleData.vehicleTeleports.add(new IntToObjectPair<>(1, Vector3d.zero()));
        sendRespawn(player);

        assertTrue(player.vehicleData.vehicleTeleports.isEmpty());
        assertFalse(util.wasRecentTeleportDestination(1520.5, 65, -1519.5));
        assertFalse(util.checkTeleportQueue(1520.5, 65, -1519.5, 90, 0).isTeleport());
        assertFalse(util.hasAcceptedSpawnTeleport);
        assertNull(util.lastKnownGoodPosition);
        assertNull(util.getRequiredSetBack());
        assertTrue(util.pendingTeleports.isEmpty());
        assertTrue(util.shouldBlockMovement());
    }

    @Test
    void respawnClearsTheOldServerMountBeforeBothNewTeleports() throws Exception {
        GrimPlayer player = createPlayer();
        User user = registerPlayer(player);
        var listener = new PacketServerTeleport();
        listener.onPacketSend(mockTeleportEvent(user, ServerVersion.V_1_21_11, 0.5, 64, 0.5));
        player.compensatedEntities.serverPlayerVehicle = 77;
        sendRespawn(player);

        var util = player.getSetbackTeleportUtil();
        assertNull(player.compensatedEntities.serverPlayerVehicle);
        assertNull(util.lastKnownGoodPosition);
        listener.onPacketSend(mockTeleportEvent(user, ServerVersion.V_1_21_11, 1520.5, 65, -1519.5));
        int first = player.lastTransactionSent.get();
        var second = mockTeleportEvent(user, ServerVersion.V_1_21_11, 1550.5, 65, -1519.5);
        ((WrapperPlayServerPlayerPositionAndLook) second.getLastUsedWrapper()).setTeleportId(2);
        listener.onPacketSend(second);

        player.lastTransactionReceived.set(first);
        assertTrue(util.checkTeleportQueue(1520.5, 65, -1519.5, 90, 0).isTeleport());
        player.lastTransactionReceived.set(player.lastTransactionSent.get());
        assertTrue(util.checkTeleportQueue(1550.5, 65, -1519.5, 90, 0).isTeleport());
        assertTrue(util.getRequiredSetBack().isComplete());
    }

    @Test
    void acceptedDismountTeleportSetsSafePositionAndWalkingBoxBeforeFirstMove() throws Exception {
        GrimPlayer player = playerInRemovedCart();
        receivePositionAndLook(player, 1520.5);

        assertTrue(player.getSetbackTeleportUtil().getRequiredSetBack().isComplete());
        assertEquals(new Vector3d(1520.5, 65.0, -1519.5), player.getSetbackTeleportUtil().lastKnownGoodPosition.getPos());
        assertEquals(1520.5, player.x);
        assertEquals(65.0, player.y);
        assertEquals(-1519.5, player.z);
        assertEquals(player.x, player.lastX);
        assertEquals(player.y, player.lastY);
        assertEquals(player.z, player.lastZ);
        assertEquals(1520.2, player.boundingBox.minX, 1e-6);
        assertEquals(66.8, player.boundingBox.maxY, 1e-6);
        assertEquals(-1519.8, phaseOldBB(player.checkManager.get(Phase.class)).minZ, 1e-6);
        verify(player, never()).timedOut();
    }

    @Test
    void mountedMovementCannotOverrideThePendingDismountDestination() throws Exception {
        GrimPlayer player = playerInRemovedCart();
        receivePositionAndLook(player, 1520.7);
        assertFalse(player.getSetbackTeleportUtil().getRequiredSetBack().isComplete());
        assertEquals(20.9, player.x);
        assertEquals(-19.5, player.z);
        assertEquals(1520.5, player.getSetbackTeleportUtil().lastKnownGoodPosition.getPos().getX());
    }

    @Test
    void activeMountAndGrimSetbackKeepTheirExistingPositionHandling() throws Exception {
        GrimPlayer mounted = playerInRemovedCart();
        mounted.compensatedEntities.serverPlayerVehicle = 77;
        receivePositionAndLook(mounted, 1520.5);
        assertTrue(mounted.getSetbackTeleportUtil().getRequiredSetBack().isComplete());
        assertEquals(20.9, mounted.x);

        GrimPlayer setback = playerInRemovedCart();
        setback.getSetbackTeleportUtil().getRequiredSetBack().setPlugin(false);
        receivePositionAndLook(setback, 1520.5);
        assertTrue(setback.getSetbackTeleportUtil().getRequiredSetBack().isComplete());
        assertEquals(20.9, setback.x);
    }

    @Test
    void aNewerTeleportPreventsCommittingAnOlderConfirmation() throws Exception {
        GrimPlayer player = playerInRemovedCart();
        new PacketServerTeleport().onPacketSend(mockTeleportEvent(player.user, ServerVersion.V_1_16_5, 5, 65, 5));
        receivePositionAndLook(player, 1520.5);
        assertFalse(player.getSetbackTeleportUtil().getRequiredSetBack().isComplete());
        assertEquals(20.9, player.x);
        assertEquals(5, player.getSetbackTeleportUtil().lastKnownGoodPosition.getPos().getX());
    }

    @Test
    void skippingAnOlderTeleportDoesNotTurnTheConfirmedDismountIntoAGrimSetback() throws Exception {
        GrimPlayer player = playerInRemovedCart();
        BadPacketsN ignored = mock(BadPacketsN.class);
        when(player.checkManager.get(BadPacketsN.class)).thenReturn(ignored);
        var latest = mockTeleportEvent(player.user, ServerVersion.V_1_16_5, 1550.5, 65, -1519.5);
        ((WrapperPlayServerPlayerPositionAndLook) latest.getLastUsedWrapper()).setTeleportId(2);
        new PacketServerTeleport().onPacketSend(latest);

        var util = player.getSetbackTeleportUtil();
        assertEquals(2, util.pendingTeleports.size());
        player.lastTransactionReceived.set(player.lastTransactionSent.get());
        receivePositionAndLook(player, 1550.5);

        verify(ignored).flag();
        assertTrue(util.pendingTeleports.isEmpty());
        assertTrue(util.getRequiredSetBack().isPlugin());
        assertTrue(util.getRequiredSetBack().isComplete());
        assertEquals(1550.5, player.x);
        assertEquals(1550.5, util.lastKnownGoodPosition.getPos().getX());
    }

    private GrimPlayer playerInRemovedCart() throws Exception {
        GrimPlayer player = createPlayer();
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_16_4);
        User user = registerPlayer(player);
        player.clientVelocity = new Vector3dm();
        GrimPlayerFixture.set(player, "freezeDetector", mock(FreezeDetector.class));
        GrimPlayerFixture.set(player, "queuedBreaks", new ArrayDeque<>());
        GrimPlayerFixture.set(player, "placeUseItemPackets", new ArrayDeque<>());
        GrimPlayerFixture.set(player, "filterMojangStupidityOnMojangStupidity", new Vector3dm());
        PacketServerTeleport listener = new PacketServerTeleport();
        listener.onPacketSend(mockTeleportEvent(user, ServerVersion.V_1_16_5, 20.9, 65, -19.5));
        player.lastTransactionReceived.set(player.lastTransactionSent.get());
        assertTrue(player.getSetbackTeleportUtil().checkTeleportQueue(20.9, 65, -19.5, 90, 0).isTeleport());

        // The server has removed the cart but its compensated entity is still present.
        PacketEntity minecart = player.compensatedEntities.addEntity(
                77, UUID.randomUUID(), EntityTypes.MINECART, new Vector3d(20.9, 65, -19.5), 0f, 0);
        player.compensatedEntities.self.mount(minecart);
        when(player.inVehicle()).thenReturn(true);
        player.compensatedEntities.serverPlayerVehicle = null;
        listener.onPacketSend(mockTeleportEvent(user, ServerVersion.V_1_16_5, 1520.5, 65, -1519.5));
        player.lastTransactionReceived.set(player.lastTransactionSent.get());
        return player;
    }

    private static void receivePositionAndLook(GrimPlayer player, double x) {
        PacketReceiveEvent packet = mock(PacketReceiveEvent.class);
        when(packet.getUser()).thenReturn(player.user);
        when(packet.getConnectionState()).thenReturn(ConnectionState.PLAY);
        when(packet.getClientVersion()).thenReturn(ClientVersion.V_1_16_4);
        when(packet.getPacketType()).thenReturn(PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION);
        doReturn(new WrapperPlayClientPlayerFlying(true, true, false, new Location(x, 65, -1519.5, 90, 0)))
                .when(packet).getLastUsedWrapper();
        new CheckManagerListener().onPacketReceive(packet);
    }

    @Test
    void removingRiddenVehicleMarksVehicleSwitch() throws Exception {
        GrimPlayer player = createPlayer();
        PacketEntity minecart = player.compensatedEntities.addEntity(
                77, UUID.randomUUID(), EntityTypes.MINECART, new Vector3d(10, 64, 10), 0f, 0);
        player.compensatedEntities.self.mount(minecart);
        player.vehicleData.wasVehicleSwitch = false;

        player.compensatedEntities.removeEntity(77);

        assertTrue(player.vehicleData.wasVehicleSwitch);
        assertNull(player.compensatedEntities.self.getRiding());
    }

    @Test
    void oversizedSweptBoxSkipsTunnelingCheckInsteadOfDisconnecting() throws Exception {
        GrimPlayer player = createPlayer();
        Phase phase = player.checkManager.get(Phase.class);
        player.getSetbackTeleportUtil().hasAcceptedSpawnTeleport = true;

        player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, 1520.5, 65.0, -1519.5);
        PositionUpdate update = new PositionUpdate(
                new Vector3d(0.0, 0.0, 0.0), new Vector3d(1520.5, 65.0, -1519.5), true, null, null, false);
        assertDoesNotThrow(() -> phase.onPredictionComplete(new PredictionComplete(0, update, true)));
        verify(player, never()).timedOut();
    }

    private GrimPlayer createPlayer() throws Exception {
        GrimPlayer player = GrimPlayerFixture.player();
        player.pose = Pose.STANDING;
        player.boundingBox = new SimpleCollisionBox(-0.3, 0.0, -0.3, 0.3, 1.8, 0.3);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_11);
        GrimPlayerFixture.set(player, "vehicleData", new VehicleData());
        GrimPlayerFixture.set(player, "latencyUtils", new LatencyUtils(player));
        CompensatedWorld world = new CompensatedWorld(player);
        GrimPlayerFixture.set(player, "compensatedWorld", world);
        CompensatedEntities entities = new CompensatedEntities(player);
        entities.self = new PacketEntitySelf(player);
        GrimPlayerFixture.set(player, "compensatedEntities", entities);
        SetbackTeleportUtil setback = new SetbackTeleportUtil(player);
        when(player.getSetbackTeleportUtil()).thenReturn(setback);
        doAnswer(call -> {
            player.lastTransactionSent.incrementAndGet();
            return null;
        }).when(player).sendTransaction();

        CheckManager checks = mock(CheckManager.class);
        PacketWorldBorder border = mock(PacketWorldBorder.class);
        when(border.getMinX()).thenReturn(-30_000_000.0);
        when(border.getMinZ()).thenReturn(-30_000_000.0);
        when(border.getMaxX()).thenReturn(30_000_000.0);
        when(border.getMaxZ()).thenReturn(30_000_000.0);
        when(checks.get(PacketWorldBorder.class)).thenReturn(border);
        GrimPlayerFixture.set(player, "checkManager", checks);

        Phase phase = new Phase(player);
        when(checks.get(Phase.class)).thenReturn(phase);
        return player;
    }

    private User registerPlayer(GrimPlayer player) throws Exception {
        User user = mock(User.class);
        when(user.getClientVersion()).thenAnswer(call -> player.getClientVersion());
        GrimPlayerFixture.set(player, "user", user);
        PlayerDataManager players = mock(PlayerDataManager.class);
        when(players.getPlayer(user)).thenReturn(player);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", players);
        return user;
    }

    private static PacketSendEvent mockTeleportEvent(User user, ServerVersion serverVersion, double x, double y, double z) {
        WrapperPlayServerPlayerPositionAndLook wrapper = new WrapperPlayServerPlayerPositionAndLook(
                x, y, z, 90.0f, 0.0f, (byte) 0, 1, false);
        PacketSendEvent event = mock(PacketSendEvent.class);
        when(event.getPacketType()).thenReturn(PacketType.Play.Server.PLAYER_POSITION_AND_LOOK);
        when(event.getUser()).thenReturn(user);
        when(event.getServerVersion()).thenReturn(serverVersion);
        doReturn(wrapper).when(event).getLastUsedWrapper();
        List<Runnable> afterSend = new ArrayList<>();
        when(event.getTasksAfterSend()).thenReturn(afterSend);
        return event;
    }

    private static SimpleCollisionBox phaseOldBB(Phase phase) throws Exception {
        Field field = Phase.class.getDeclaredField("oldBB");
        field.setAccessible(true);
        return (SimpleCollisionBox) field.get(phase);
    }
}
