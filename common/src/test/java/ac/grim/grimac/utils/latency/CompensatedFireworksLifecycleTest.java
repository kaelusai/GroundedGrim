package ac.grim.grimac.utils.latency;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsE;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsF;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsG;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsH;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsM;
import ac.grim.grimac.checks.impl.elytra.ElytraFrequency;
import ac.grim.grimac.events.packets.PacketEntityReplication;
import ac.grim.grimac.events.packets.PacketPlayerJoinAndHealth;
import ac.grim.grimac.events.packets.PacketPlayerRespawn;
import ac.grim.grimac.manager.LastInstanceManager;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.manager.SpectateManager;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.PointThreeEstimator;
import ac.grim.grimac.predictionengine.SneakingEstimator;
import ac.grim.grimac.predictionengine.UncertaintyHandler;
import ac.grim.grimac.predictionengine.blockeffects.CompensatedGeysers;
import ac.grim.grimac.predictionengine.predictions.PredictionEngineElytra;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.PlayerDataManager;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.TrackerData;
import ac.grim.grimac.utils.data.VectorData;
import ac.grim.grimac.utils.data.packetentity.PacketEntity;
import ac.grim.grimac.utils.data.packetentity.PacketEntitySelf;
import ac.grim.grimac.utils.data.packetentity.PacketEntityUnHittable;
import ac.grim.grimac.utils.math.TrigHandler;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.nmsutil.ReachUtils;
import ac.grim.grimac.utils.nmsutil.StuckSpeed;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.Difficulty;
import com.github.retrooper.packetevents.protocol.world.dimension.DimensionTypes;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerJoinGame;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRespawn;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CompensatedFireworksLifecycleTest {
    private GrimPlayer player;
    private CompensatedFireworks fireworks;
    private PacketEntityReplication replication;
    private SetbackTeleportUtil setbackUtil;
    private User user;
    private List<Runnable> scheduledNettyTasks;
    private PlayerDataManager originalPlayerDataManager;
    private SpectateManager originalSpectateManager;

    @BeforeAll
    static void initializePacketEvents() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        setServerVersion(ServerVersion.V_1_21_4);
        player = GrimPlayerFixture.player();
        user = mock(User.class);
        when(user.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);

        GrimPlayerFixture.set(player, "user", user);
        GrimPlayerFixture.set(player, "entityID", 42);
        GrimPlayerFixture.set(player, "lastTransactionSent", new AtomicInteger(10));
        GrimPlayerFixture.set(player, "lastTransactionReceived", new AtomicInteger(10));
        GrimPlayerFixture.set(player, "latencyUtils", new LatencyUtils(player));
        GrimPlayerFixture.set(player, "cameraEntity", mock(CompensatedCameraEntity.class));
        GrimPlayerFixture.set(player, "filterMojangStupidityOnMojangStupidity", new Vector3dm());
        GrimPlayerFixture.set(player, "worldName", "world_rtp");
        GrimPlayerFixture.set(player, "dimensionType", DimensionTypes.OVERWORLD);
        GrimPlayerFixture.set(player, "possibleEyeHeights", new double[][]{{0.4, 1.62, 1.27}, {1.27, 1.62, 0.4}, {1.62, 1.27, 0.4}});
        GrimPlayerFixture.set(player, "compensatedGeysers", mock(CompensatedGeysers.class));
        GrimPlayerFixture.set(player, "dashableEntities", mock(CompensatedDashableEntities.class));
        GrimPlayerFixture.set(player, "vehicleData", new ac.grim.grimac.utils.data.VehicleData());

        GrimPlayerFixture.set(player.compensatedWorld, "activePistons", new java.util.HashSet<>());
        GrimPlayerFixture.set(player.compensatedWorld, "openShulkerBoxes", new java.util.HashSet<>());
        GrimPlayerFixture.set(player.compensatedWorld, "chunks", new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>());

        GrimPlayerFixture.set(player.compensatedEntities, "entityMap", new Int2ObjectOpenHashMap<PacketEntity>());
        GrimPlayerFixture.set(player.compensatedEntities, "serverPositionsMap", new Int2ObjectOpenHashMap<TrackerData>());
        GrimPlayerFixture.set(player.compensatedEntities, "entitiesRemovedThisTick", new it.unimi.dsi.fastutil.ints.IntArraySet());
        player.compensatedEntities.self = new PacketEntitySelf(player);
        GrimPlayerFixture.set(player.compensatedEntities, "player", player);
        doCallRealMethod().when(player.compensatedEntities).updateEntityMetadata(anyInt(), any());
        doCallRealMethod().when(player.compensatedEntities).removeEntity(anyInt());
        doCallRealMethod().when(player.compensatedEntities).getEntity(anyInt());

        fireworks = new CompensatedFireworks(player);
        replication = mock(PacketEntityReplication.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        GrimPlayerFixture.set(replication, "player", player);
        GrimPlayerFixture.set(replication, "hasSentPreWavePacket", new java.util.concurrent.atomic.AtomicBoolean(true));
        GrimPlayerFixture.set(replication, "despawnedEntitiesThisTransaction", new ArrayList<>());
        GrimPlayerFixture.set(replication, "maxFireworkBoostPing", 1000);
        setbackUtil = mock(SetbackTeleportUtil.class);
        GrimPlayerFixture.set(player, "fireworks", fireworks);
        GrimPlayerFixture.set(player, "packetEntityReplication", replication);
        when(player.getSetbackTeleportUtil()).thenReturn(setbackUtil);

        scheduledNettyTasks = new ArrayList<>();
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(player).runSafely(any());
        doAnswer(inv -> {
            scheduledNettyTasks.add(inv.getArgument(0));
            return null;
        }).when(player).runNettyTaskInMs(any(), anyInt());
        doAnswer(inv -> {
            player.lastTransactionSent.incrementAndGet();
            return null;
        }).when(player).sendTransaction();
        doCallRealMethod().when(player).addRealTimeTaskNow(any());
        doCallRealMethod().when(player).addRealTimeTaskNext(any());
        doCallRealMethod().when(player).addRealTimeTask(anyInt(), any());
        when(player.getLastTransactionSent()).thenCallRealMethod();

        when(player.checkManager.get(BadPacketsE.class)).thenReturn(mock(BadPacketsE.class));
        when(player.checkManager.get(BadPacketsF.class)).thenReturn(mock(BadPacketsF.class));
        when(player.checkManager.get(BadPacketsG.class)).thenReturn(mock(BadPacketsG.class));
        when(player.checkManager.get(BadPacketsH.class)).thenReturn(mock(BadPacketsH.class));
        when(player.checkManager.get(BadPacketsM.class)).thenReturn(mock(BadPacketsM.class));
        when(player.checkManager.get(ElytraFrequency.class)).thenReturn(mock(ElytraFrequency.class));

        originalPlayerDataManager = GrimAPI.INSTANCE.getPlayerDataManager();
        PlayerDataManager pdm = mock(PlayerDataManager.class);
        when(pdm.getPlayer(user)).thenReturn(player);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", pdm);

        originalSpectateManager = GrimAPI.INSTANCE.getSpectateManager();
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "spectateManager", mock(SpectateManager.class));
    }

    @AfterEach
    void tearDown() throws ReflectiveOperationException {
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", originalPlayerDataManager);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "spectateManager", originalSpectateManager);
        setServerVersion(ServerVersion.V_1_21_4);
    }

    @Test
    void respawnClosesThePreviousWindowButDoesNotEraseANewerServerMountOnAck() {
        setServerVersion(ServerVersion.V_1_16);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_16);
        player.hasInventoryOpen = true;
        player.compensatedEntities.serverPlayerVehicle = 12;
        var respawn = new WrapperPlayServerRespawn(DimensionTypes.OVERWORLD, "world_spawn", Difficulty.NORMAL,
                0L, GameMode.SURVIVAL, GameMode.SURVIVAL, false, false, WrapperPlayServerRespawn.KEEP_ALL_DATA, null, null);
        List<Runnable> afterSend = new ArrayList<>();
        new PacketPlayerRespawn().onPacketSend(mockSendEvent(PacketType.Play.Server.RESPAWN, respawn, afterSend));
        assertNull(player.compensatedEntities.serverPlayerVehicle);
        assertTrue(player.hasInventoryOpen);
        afterSend.forEach(Runnable::run);
        player.compensatedEntities.serverPlayerVehicle = 77;

        ack(player.lastTransactionSent.get());
        assertFalse(player.hasInventoryOpen);
        assertEquals(77, player.compensatedEntities.serverPlayerVehicle);
    }

    @Test
    void crossWorldRespawnClearsFireworksOnNextTxAndPreservesNewWorldRocket() {
        setServerVersion(ServerVersion.V_1_16);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_16);

        fireworks.addNewFirework(100);
        WrapperPlayServerRespawn respawn = new WrapperPlayServerRespawn(
                DimensionTypes.OVERWORLD, "world_spawn", Difficulty.NORMAL, 0L, GameMode.SURVIVAL, GameMode.SURVIVAL,
                false, false, WrapperPlayServerRespawn.KEEP_ALL_DATA, null, null);

        List<Runnable> afterSend = new ArrayList<>();
        new PacketPlayerRespawn().onPacketSend(mockSendEvent(PacketType.Play.Server.RESPAWN, respawn, afterSend));
        int t1 = player.lastTransactionSent.get();
        afterSend.forEach(Runnable::run);
        int t2 = player.lastTransactionSent.get();
        assertEquals(t1 + 1, t2);

        player.latencyUtils.addRealTimeTask(t2, () -> fireworks.addNewFirework(200));

        ack(t1);
        assertTrue(fireworks.hasFirework(100));

        ack(t2);
        assertFalse(fireworks.hasFirework(100));
        assertTrue(fireworks.hasFirework(200));
    }

    @Test
    void sameWorldRespawnClearsOnlyWhenAppropriateByKeepFlagAndVersion() {
        // SkinsRestorer-style fake respawn keeps tracked data in the same world.
        fireworks.addNewFirework(101);
        sendRespawnAndAck("world_rtp", WrapperPlayServerRespawn.KEEP_ALL_DATA);
        assertTrue(fireworks.hasFirework(101));

        sendRespawnAndAck("world_rtp", (byte) 0);
        assertFalse(fireworks.hasFirework(101));

        setServerVersion(ServerVersion.V_1_12_2);
        fireworks.addNewFirework(102);
        sendRespawnAndAck("world_rtp", WrapperPlayServerRespawn.KEEP_ALL_DATA);
        assertFalse(fireworks.hasFirework(102));

        setServerVersion(ServerVersion.V_1_21_4);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_15_2);
        fireworks.addNewFirework(103);
        sendRespawnAndAck("world_rtp", WrapperPlayServerRespawn.KEEP_ALL_DATA);
        assertFalse(fireworks.hasFirework(103));
    }

    @Test
    void joinGameClearsActiveAndQueuedFireworksWithoutWipingNewOnes() {
        fireworks.addNewFirework(300);
        int oldTx = player.lastTransactionSent.get();
        // Queued stale task from before reconfiguration
        player.latencyUtils.addRealTimeTask(oldTx + 1, () -> fireworks.addNewFirework(301));

        WrapperPlayServerJoinGame joinGame = new WrapperPlayServerJoinGame(
                42, false, GameMode.SURVIVAL, GameMode.SURVIVAL, List.of("world_new"),
                null, DimensionTypes.OVERWORLD, Difficulty.NORMAL, "world_new", 0L, 20, 10, 10,
                false, true, false, false, false, null, 0, false);

        List<Runnable> afterSend = new ArrayList<>();
        new PacketPlayerJoinAndHealth().onPacketSend(mockSendEvent(PacketType.Play.Server.JOIN_GAME, joinGame, afterSend));
        assertTrue(fireworks.hasFirework(300));
        assertEquals(1, afterSend.size());

        afterSend.forEach(Runnable::run);
        int joinTx = player.lastTransactionSent.get();
        player.latencyUtils.addRealTimeTask(joinTx, () -> fireworks.addNewFirework(302));

        ack(joinTx);
        assertFalse(fireworks.hasFirework(300));
        assertFalse(fireworks.hasFirework(301));
        assertTrue(fireworks.hasFirework(302));

        // Fresh login (lastTransactionSent == 0) skips unnecessary post-send transaction
        player.lastTransactionSent.set(0);
        List<Runnable> freshAfterSend = new ArrayList<>();
        new PacketPlayerJoinAndHealth().onPacketSend(mockSendEvent(PacketType.Play.Server.JOIN_GAME, joinGame, freshAfterSend));
        assertTrue(freshAfterSend.isEmpty());
    }

    @Test
    void preSpawnPongFreezeAndPendingSetbackSwallowingAreCaughtUntilDestroyAcked() {
        int rocketId = 500;
        player.isGliding = true;
        player.compensatedEntities.serverPositionsMap.put(rocketId,
                new TrackerData(0, 0, 0, 0, 0, EntityTypes.FIREWORK_ROCKET, 10));
        player.compensatedEntities.entityMap.put(rocketId,
                new PacketEntityUnHittable(player, null, EntityTypes.FIREWORK_ROCKET, 0, 0, 0));

        // Freeze PONG at 9 (< T_spawn 10) so attach metadata queues instead of running immediately.
        player.lastTransactionReceived.set(9);

        List<EntityData<?>> attachMeta = List.of(new EntityData<>(9, EntityDataTypes.OPTIONAL_INT, Optional.of(42)));
        replication.onPacketSend(mockSendEvent(PacketType.Play.Server.ENTITY_METADATA,
                new WrapperPlayServerEntityMetadata(rocketId, attachMeta), new ArrayList<>()));
        assertFalse(fireworks.hasFirework(rocketId));
        assertTrue(fireworks.hasServerAttachedFirework(rocketId));

        List<Runnable> afterDestroy = new ArrayList<>();
        replication.onPacketSend(mockSendEvent(PacketType.Play.Server.DESTROY_ENTITIES,
                new WrapperPlayServerDestroyEntities(new int[]{rocketId}), afterDestroy));
        afterDestroy.forEach(Runnable::run);
        int destroyTx = player.lastTransactionSent.get();
        assertEquals(11, destroyTx);
        assertEquals(1, scheduledNettyTasks.size());

        assertFalse(fireworks.hasFirework(rocketId));
        scheduledNettyTasks.get(0).run();
        assertTrue(fireworks.hasUnackedExpiredDestroy());
        verify(setbackUtil, times(1)).executeViolationSetback();

        ack(10);
        assertTrue(fireworks.hasFirework(rocketId));
        assertTrue(fireworks.hasUnackedExpiredDestroy());

        PacketReceiveEvent moveEvent = mock(PacketReceiveEvent.class);
        when(moveEvent.getPacketType()).thenReturn(PacketType.Play.Client.PLAYER_POSITION);
        fireworks.onPrePredictionPacketReceive(moveEvent);
        verify(setbackUtil, times(2)).executeViolationSetback();

        ack(destroyTx);
        assertFalse(fireworks.hasUnackedExpiredDestroy());
        fireworks.onPrePredictionPacketReceive(moveEvent);
        verify(setbackUtil, times(2)).executeViolationSetback();
    }

    @Test
    void honestPingDestroyingFireworkNeverTriggersSetback() {
        int rocketId = 501;
        player.isGliding = true;
        player.compensatedEntities.serverPositionsMap.put(rocketId,
                new TrackerData(0, 0, 0, 0, 0, EntityTypes.FIREWORK_ROCKET, 10));
        player.compensatedEntities.entityMap.put(rocketId,
                new PacketEntityUnHittable(player, null, EntityTypes.FIREWORK_ROCKET, 0, 0, 0));

        List<EntityData<?>> attachMeta = List.of(new EntityData<>(9, EntityDataTypes.OPTIONAL_INT, Optional.of(42)));
        replication.onPacketSend(mockSendEvent(PacketType.Play.Server.ENTITY_METADATA,
                new WrapperPlayServerEntityMetadata(rocketId, attachMeta), new ArrayList<>()));
        assertTrue(fireworks.hasFirework(rocketId));

        List<Runnable> afterDestroy = new ArrayList<>();
        replication.onPacketSend(mockSendEvent(PacketType.Play.Server.DESTROY_ENTITIES,
                new WrapperPlayServerDestroyEntities(new int[]{rocketId}), afterDestroy));
        afterDestroy.forEach(Runnable::run);
        assertEquals(1, scheduledNettyTasks.size());

        ack(player.lastTransactionSent.get());
        scheduledNettyTasks.forEach(Runnable::run);

        assertFalse(fireworks.hasUnackedExpiredDestroy());
        verify(setbackUtil, never()).executeViolationSetback();
    }

    @Test
    void metadataDetachArmsDestroyExpiryGuardAndStaleTimersAbortOnRespawnOrDisconnect() {
        int rocketId = 502;
        player.isGliding = true;
        player.compensatedEntities.serverPositionsMap.put(rocketId,
                new TrackerData(0, 0, 0, 0, 0, EntityTypes.FIREWORK_ROCKET, 10));
        player.compensatedEntities.entityMap.put(rocketId,
                new PacketEntityUnHittable(player, null, EntityTypes.FIREWORK_ROCKET, 0, 0, 0));

        replication.onPacketSend(mockSendEvent(PacketType.Play.Server.ENTITY_METADATA,
                new WrapperPlayServerEntityMetadata(rocketId,
                        List.of(new EntityData<>(9, EntityDataTypes.OPTIONAL_INT, Optional.of(42)))), new ArrayList<>()));
        assertTrue(fireworks.hasServerAttachedFirework(rocketId));

        List<Runnable> afterDetach = new ArrayList<>();
        replication.onPacketSend(mockSendEvent(PacketType.Play.Server.ENTITY_METADATA,
                new WrapperPlayServerEntityMetadata(rocketId,
                        List.of(new EntityData<>(9, EntityDataTypes.OPTIONAL_INT, Optional.empty()))), afterDetach));
        assertFalse(fireworks.hasServerAttachedFirework(rocketId));
        assertEquals(1, afterDetach.size());
        assertEquals(1, scheduledNettyTasks.size());
        afterDetach.forEach(Runnable::run);

        WrapperPlayServerRespawn respawn = new WrapperPlayServerRespawn(
                DimensionTypes.OVERWORLD, "world_other", Difficulty.NORMAL, 0L, GameMode.SURVIVAL, GameMode.SURVIVAL,
                false, false, WrapperPlayServerRespawn.KEEP_ALL_DATA, null, null);
        new PacketPlayerRespawn().onPacketSend(mockSendEvent(PacketType.Play.Server.RESPAWN, respawn, new ArrayList<>()));

        scheduledNettyTasks.get(0).run();
        assertFalse(fireworks.hasUnackedExpiredDestroy());
        verify(setbackUtil, never()).executeViolationSetback();
    }

    @Test
    void doubleRespawnUsesSendSideWorldToPreserveOrClearServerAttachedFireworks() {
        WrapperPlayServerRespawn toB = new WrapperPlayServerRespawn(
                DimensionTypes.OVERWORLD, "world_b", Difficulty.NORMAL, 0L, GameMode.SURVIVAL, GameMode.SURVIVAL,
                false, false, WrapperPlayServerRespawn.KEEP_ALL_DATA, null, null);
        new PacketPlayerRespawn().onPacketSend(mockSendEvent(PacketType.Play.Server.RESPAWN, toB, new ArrayList<>()));

        int rocketInB = 510;
        player.compensatedEntities.serverPositionsMap.put(rocketInB,
                new TrackerData(0, 0, 0, 0, 0, EntityTypes.FIREWORK_ROCKET, player.lastTransactionSent.get()));
        replication.onPacketSend(mockSendEvent(PacketType.Play.Server.ENTITY_METADATA,
                new WrapperPlayServerEntityMetadata(rocketInB,
                        List.of(new EntityData<>(9, EntityDataTypes.OPTIONAL_INT, Optional.of(42)))), new ArrayList<>()));
        assertTrue(fireworks.hasServerAttachedFirework(rocketInB));

        // player.worldName is still "world_rtp" because the first RESPAWN is unacked.
        WrapperPlayServerRespawn stayInB = new WrapperPlayServerRespawn(
                DimensionTypes.OVERWORLD, "world_b", Difficulty.NORMAL, 0L, GameMode.SURVIVAL, GameMode.SURVIVAL,
                false, false, WrapperPlayServerRespawn.KEEP_ALL_DATA, null, null);
        new PacketPlayerRespawn().onPacketSend(mockSendEvent(PacketType.Play.Server.RESPAWN, stayInB, new ArrayList<>()));
        assertTrue(fireworks.hasServerAttachedFirework(rocketInB));

        WrapperPlayServerRespawn backToA = new WrapperPlayServerRespawn(
                DimensionTypes.OVERWORLD, "world_rtp", Difficulty.NORMAL, 0L, GameMode.SURVIVAL, GameMode.SURVIVAL,
                false, false, WrapperPlayServerRespawn.KEEP_ALL_DATA, null, null);
        new PacketPlayerRespawn().onPacketSend(mockSendEvent(PacketType.Play.Server.RESPAWN, backToA, new ArrayList<>()));
        assertFalse(fireworks.hasServerAttachedFirework(rocketInB));
    }

    @Test
    void metadataDetachUnrelatedIndexAndIdReuseBehaveSafely() {
        int rocketId = 600;
        PacketEntity rocket = new PacketEntityUnHittable(player, null, EntityTypes.FIREWORK_ROCKET, 0, 0, 0);
        player.compensatedEntities.entityMap.put(rocketId, rocket);

        assertEquals(CompensatedFireworks.FireworkAttachState.UNCHANGED,
                CompensatedFireworks.parseAttachState(List.of(new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0)), 42));

        player.compensatedEntities.updateEntityMetadata(rocketId,
                List.of(new EntityData<>(9, EntityDataTypes.OPTIONAL_INT, Optional.of(42))));
        assertTrue(fireworks.hasFirework(rocketId));

        player.compensatedEntities.updateEntityMetadata(rocketId,
                List.of(new EntityData<>(9, EntityDataTypes.OPTIONAL_INT, Optional.empty())));
        assertTrue(fireworks.hasFirework(rocketId));
        fireworks.onPredictionComplete(null);
        assertFalse(fireworks.hasFirework(rocketId));

        // Pre-1.14 uses metadata index 7 (Integer), 1.14-1.16.5 uses index 8 (Optional<Integer>).
        setServerVersion(ServerVersion.V_1_13_2);
        player.compensatedEntities.updateEntityMetadata(rocketId,
                List.of(new EntityData<>(7, EntityDataTypes.INT, 42)));
        assertTrue(fireworks.hasFirework(rocketId));
        player.compensatedEntities.updateEntityMetadata(rocketId,
                List.of(new EntityData<>(7, EntityDataTypes.INT, 0)));
        fireworks.onPredictionComplete(null);
        assertFalse(fireworks.hasFirework(rocketId));

        setServerVersion(ServerVersion.V_1_16_5);
        player.compensatedEntities.updateEntityMetadata(rocketId,
                List.of(new EntityData<>(8, EntityDataTypes.OPTIONAL_INT, Optional.of(42))));
        assertTrue(fireworks.hasFirework(rocketId));
        player.compensatedEntities.updateEntityMetadata(rocketId,
                List.of(new EntityData<>(8, EntityDataTypes.OPTIONAL_INT, Optional.of(999))));
        fireworks.onPredictionComplete(null);
        assertFalse(fireworks.hasFirework(rocketId));

        fireworks.addNewFirework(rocketId);
        fireworks.removeFirework(rocketId);
        fireworks.addNewFirework(rocketId);
        fireworks.onPredictionComplete(null);
        assertTrue(fireworks.hasFirework(rocketId));
    }

    @Test
    void entityMapPruningPreservesLiveRocketsAndOneTickGraceWhileRemovingGhosts() {
        int liveRocketId = 699;
        int removedRocketId = 700;
        int ghostId = 701;
        int replacedTypeId = 702;

        player.compensatedEntities.entityMap.put(liveRocketId,
                new PacketEntityUnHittable(player, null, EntityTypes.FIREWORK_ROCKET, 0, 0, 0));
        player.compensatedEntities.entityMap.put(replacedTypeId,
                new PacketEntityUnHittable(player, null, EntityTypes.ARROW, 0, 0, 0));

        fireworks.addNewFirework(liveRocketId);
        fireworks.addNewFirework(removedRocketId);
        fireworks.addNewFirework(ghostId);
        fireworks.addNewFirework(replacedTypeId);

        fireworks.removeFirework(removedRocketId);
        assertTrue(fireworks.hasFirework(removedRocketId));

        fireworks.onPredictionComplete(null);
        assertTrue(fireworks.hasFirework(liveRocketId));
        assertFalse(fireworks.hasFirework(removedRocketId));
        assertFalse(fireworks.hasFirework(ghostId));
        assertFalse(fireworks.hasFirework(replacedTypeId));
    }

    @Test
    void pointThreeEstimatorDoesNotUnconditionallySkipOnFireworks() throws ReflectiveOperationException {
        when(player.canSkipTicks()).thenReturn(true);
        player.clientVelocity = new Vector3dm();
        GrimPlayerFixture.set(player, "lastInstanceManager", new LastInstanceManager(player));
        GrimPlayerFixture.set(player, "uncertaintyHandler", new UncertaintyHandler(player));
        player.isGliding = false;
        player.wasGliding = false;
        fireworks.addNewFirework(800);

        PointThreeEstimator estimator = new PointThreeEstimator(player);
        assertFalse(estimator.determineCanSkipTick(0.1F, Collections.emptySet()));

        player.wasGliding = true;
        assertFalse(estimator.determineCanSkipTick(0.1F, Collections.emptySet()));

        player.wasGliding = false;
        estimator.updatePlayerGliding();
        assertFalse(estimator.determineCanSkipTick(0.1F, Collections.emptySet()));
    }

    @Test
    void hybridFireworksCapsSimulatedRocketsPreservesClientVelocityAndAvoidsDoubleBoost() throws ReflectiveOperationException {
        player.isGliding = player.wasGliding = true;
        player.stuckSpeedMultiplier = StuckSpeed.NONE;
        player.yaw = -90;
        player.lastYaw = -95;
        player.clientVelocity = new Vector3dm(0.5, -0.1, 0.2);
        when(player.canGlide()).thenReturn(true);
        when(player.getPossibleVelocitiesMinusKnockback()).thenCallRealMethod();
        when(player.getPossibleVelocities()).thenCallRealMethod();
        GrimPlayerFixture.set(player, "lastInstanceManager", new LastInstanceManager(player));
        GrimPlayerFixture.set(player, "trigHandler", new TrigHandler(player));
        GrimPlayerFixture.set(player, "uncertaintyHandler", new UncertaintyHandler(player));
        PointThreeEstimator p3 = mock(PointThreeEstimator.class);
        when(p3.canPredictNextVerticalMovement()).thenReturn(true);
        GrimPlayerFixture.set(player, "pointThreeEstimator", p3);
        SneakingEstimator sneaking = mock(SneakingEstimator.class);
        when(sneaking.getSneakingPotentialHiddenVelocity()).thenReturn(new SimpleCollisionBox());
        when(player.checkManager.get(SneakingEstimator.class)).thenReturn(sneaking);

        for (int i = 0; i < 50; i++) {
            int id = 900 + i;
            player.compensatedEntities.entityMap.put(id, new PacketEntity(player, null, EntityTypes.FIREWORK_ROCKET, 0, 0, 0));
            fireworks.addNewFirework(id);
        }
        assertEquals(PredictionEngineElytra.MAX_SIMULATED_FIREWORKS,
                PredictionEngineElytra.cappedFireworksForBoost(player));

        Vector3dm init = player.clientVelocity.clone();
        fireworks.onPredictionComplete(null);

        // Must preserve unboosted clientVelocity and generate capped candidates for 2 trig modes.
        assertEquals(0.0, player.clientVelocity.distance(init), 1e-9);
        assertEquals(PredictionEngineElytra.MAX_SIMULATED_FIREWORKS * 2, fireworks.possibleVelocities.size());

        PredictionEngineElytra engine = new PredictionEngineElytra();
        List<VectorData> results = engine.applyInputsToVelocityPossibilities(
                player, player.getPossibleVelocitiesMinusKnockback(), 0);

        Vector3dm look = ReachUtils.getLook(player, player.yaw, player.pitch);
        Vector3dm expected = init.clone();
        for (int i = 0; i < 3; i++) {
            CompensatedFireworks.boost(expected, look);
        }
        expected = PredictionEngineElytra.getElytraMovement(player, expected, look).multiply(0.99F, 0.98F, 0.99F);
        Vector3dm finalExpected = expected;
        assertTrue(results.stream().anyMatch(v -> v.isFireworkBoost() && v.vector.distance(finalExpected) < 1e-9));

        // On 1.16.4, fetchPossibleStartTickVectors must not re-boost candidates already in fireworks.possibleVelocities.
        fireworks.clear();
        player.compensatedEntities.entityMap.clear();
        player.compensatedEntities.entityMap.put(999, new PacketEntity(player, null, EntityTypes.FIREWORK_ROCKET, 0, 0, 0));
        fireworks.addNewFirework(999);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_16_4);
        player.yaw = -90;
        player.lastYaw = -90;
        player.pitch = 0;
        player.lastPitch = 0;
        player.clientVelocity = new Vector3dm(0.0, 0.0, 0.0);
        fireworks.onPredictionComplete(null);

        Set<VectorData> startVectors = engine.fetchPossibleStartTickVectors(player);
        Vector3dm singleBoost = CompensatedFireworks.boost(new Vector3dm(0, 0, 0), ReachUtils.getLook(player, -90, 0));
        Vector3dm doubleBoost = CompensatedFireworks.boost(singleBoost.clone(), ReachUtils.getLook(player, -90, 0));
        assertTrue(startVectors.stream().anyMatch(v -> v.isFireworkBoost() && v.vector.distance(singleBoost) < 1e-6));
        assertFalse(startVectors.stream().anyMatch(v -> v.vector.distance(doubleBoost) < 1e-3),
                "1.16.4 must not double-boost a single rocket");
    }

    private void sendRespawnAndAck(String worldName, byte keptData) {
        WrapperPlayServerRespawn respawn = new WrapperPlayServerRespawn(
                DimensionTypes.OVERWORLD, worldName, Difficulty.NORMAL, 0L, GameMode.SURVIVAL, GameMode.SURVIVAL,
                false, false, keptData, null, null);
        List<Runnable> afterSend = new ArrayList<>();
        new PacketPlayerRespawn().onPacketSend(mockSendEvent(PacketType.Play.Server.RESPAWN, respawn, afterSend));
        afterSend.forEach(Runnable::run);
        ack(player.lastTransactionSent.get());
    }

    private void ack(int tx) {
        player.lastTransactionReceived.set(tx);
        player.latencyUtils.handleNettySyncTransaction(tx);
    }

    private static void setServerVersion(ServerVersion version) {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(version);
    }

    private PacketSendEvent mockSendEvent(PacketTypeCommon type, PacketWrapper<?> wrapper, List<Runnable> afterSend) {
        ServerVersion serverVersion = PacketEvents.getAPI().getServerManager().getVersion();
        PacketSendEvent event = mock(PacketSendEvent.class);
        when(event.getPacketType()).thenReturn(type);
        when(event.getUser()).thenReturn(user);
        doReturn(wrapper).when(event).getLastUsedWrapper();
        when(event.getTasksAfterSend()).thenReturn(afterSend);
        when(event.getServerVersion()).thenReturn(serverVersion);
        return event;
    }
}
