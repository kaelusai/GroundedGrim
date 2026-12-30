package ac.grim.grimac.events.packets;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsE;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsF;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsG;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsH;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsM;
import ac.grim.grimac.checks.impl.elytra.ElytraFrequency;
import ac.grim.grimac.manager.AttackCooldownHandler;
import ac.grim.grimac.checks.impl.movement.NoSlow;
import ac.grim.grimac.manager.SpectateManager;
import ac.grim.grimac.utils.data.packetentity.PacketEntitySelf;
import ac.grim.grimac.utils.latency.CompensatedCameraEntity;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.PlayerDataManager;
import ac.grim.grimac.utils.anticheat.update.PositionUpdate;
import ac.grim.grimac.utils.latency.CompensatedCooldown;
import ac.grim.grimac.utils.latency.CompensatedInventory;
import ac.grim.grimac.utils.latency.LatencyUtils;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.protocol.world.Difficulty;
import com.github.retrooper.packetevents.protocol.world.dimension.DimensionTypes;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChangeGameState;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRespawn;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateHealth;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemUseStateMachineTest {
    private GrimPlayer player;
    private CompensatedInventory inventory;
    private PacketEntityReplication replication;
    private User user;
    private PlayerDataManager originalPlayers;

    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
        // Ensure CompensatedWorld.blockVersion initializes under GrimPlayerFixture's default V_1_21_4
        assertNotNull(ac.grim.grimac.utils.latency.CompensatedWorld.blockVersion);
    }

    @BeforeEach
    void setup() throws ReflectiveOperationException {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_11);
        player = GrimPlayerFixture.player();
        player.entityID = 100;
        player.food = 10;
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_11);
        GrimPlayerFixture.set(player, "platformPlayer", mock(PlatformPlayer.class));
        GrimPlayerFixture.set(player, "attackCooldown", mock(AttackCooldownHandler.class));
        GrimPlayerFixture.set(player, "latencyUtils", new LatencyUtils(player));
        doAnswer(call -> {
            player.lastTransactionSent.incrementAndGet();
            return null;
        }).when(player).sendTransaction();
        when(player.checkManager.getCompensatedCooldown()).thenReturn(new CompensatedCooldown(player));
        when(player.checkManager.getNoSlow()).thenReturn(mock(NoSlow.class));
        when(player.checkManager.get(BadPacketsM.class)).thenReturn(mock(BadPacketsM.class));

        inventory = new CompensatedInventory(player);
        GrimPlayerFixture.set(player, "inventory", inventory);
        replication = mock(PacketEntityReplication.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(replication, "player", player);

        user = mock(User.class);
        when(user.getClientVersion()).thenAnswer(call -> player.getClientVersion());
        GrimPlayerFixture.set(player, "user", user);
        originalPlayers = GrimAPI.INSTANCE.getPlayerDataManager();
        PlayerDataManager players = mock(PlayerDataManager.class);
        when(players.getPlayer(user)).thenReturn(player);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", players);
    }

    @AfterEach
    void cleanup() throws ReflectiveOperationException {
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", originalPlayers);
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
    }

    @Test
    void useItemMonitorIgnoresCancelledPacketsAndLegacyOffhand() {
        inventory.inventory.setHeldItem(ItemStack.builder().type(ItemTypes.APPLE).amount(4).build());
        inventory.inventory.getInventoryStorage().setItem(45, ItemStack.builder().type(ItemTypes.APPLE).amount(4).build());

        PacketPlayerUseItemMonitor monitor = new PacketPlayerUseItemMonitor();

        PacketReceiveEvent cancelled = mock(PacketReceiveEvent.class);
        when(cancelled.isCancelled()).thenReturn(true);
        when(cancelled.getPacketType()).thenReturn(PacketType.Play.Client.USE_ITEM);
        when(cancelled.getUser()).thenReturn(user);
        monitor.onPacketReceive(cancelled);
        assertFalse(player.packetStateData.isSlowedByUsingItem());

        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_8);
        PacketReceiveEvent legacyOffhand = mock(PacketReceiveEvent.class);
        when(legacyOffhand.isCancelled()).thenReturn(false);
        when(legacyOffhand.getPacketType()).thenReturn(PacketType.Play.Client.USE_ITEM);
        when(legacyOffhand.getUser()).thenReturn(user);
        doReturn(new WrapperPlayClientUseItem(InteractionHand.OFF_HAND)).when(legacyOffhand).getLastUsedWrapper();
        monitor.onPacketReceive(legacyOffhand);
        assertFalse(player.packetStateData.isSlowedByUsingItem());
    }

    @Test
    void clientTickEndIgnoredWhenSupportsEndTickIsFalse() {
        player.packetStateData.lastSlotSelected = 0;
        player.packetStateData.setSlowedByUsingItem(true);
        player.packetStateData.lastSlotSelected = 1;
        ItemUseTickProcessor tickProcessor = new ItemUseTickProcessor(player);
        when(player.supportsEndTick()).thenReturn(false);

        PacketReceiveEvent tickEnd = mock(PacketReceiveEvent.class);
        when(tickEnd.getPacketType()).thenReturn(PacketType.Play.Client.CLIENT_TICK_END);
        when(tickEnd.getUser()).thenReturn(user);
        tickProcessor.onPrePredictionPacketReceive(tickEnd);
        assertTrue(player.packetStateData.isSlowedByUsingItem());

        when(player.supportsEndTick()).thenReturn(true);
        player.packetStateData.lastPacketWasTeleport = true;
        tickProcessor.onPrePredictionPacketReceive(tickEnd);
        assertTrue(player.packetStateData.isSlowedByUsingItem());

        player.packetStateData.lastPacketWasTeleport = false;
        tickProcessor.onPrePredictionPacketReceive(tickEnd);
        assertFalse(player.packetStateData.isSlowedByUsingItem());
    }

    @Test
    void setPlayerInventoryCapturesTypeChangeOnPreAndSkipsRpgLoreTransactions() {
        ItemStack apple = ItemStack.builder().type(ItemTypes.APPLE).amount(4).build();
        ItemStack sword = ItemStack.builder().type(ItemTypes.DIAMOND_SWORD).amount(1).build();
        inventory.inventory.setHeldItem(sword);

        sendSetPlayerInventoryThroughPipeline(0, sword);
        int txBeforeLore = player.lastTransactionSent.get();
        sendSetPlayerInventoryThroughPipeline(0, ItemStack.builder().type(ItemTypes.DIAMOND_SWORD).amount(1).build());
        assertEquals(txBeforeLore, player.lastTransactionSent.get());

        inventory.inventory.setHeldItem(apple);
        player.packetStateData.slowedByUsingItemTransaction = player.lastTransactionReceived.get();
        player.packetStateData.setSlowedByUsingItem(true);
        player.packetStateData.setItemInUseHand(InteractionHand.MAIN_HAND);

        int markedTx = sendSetPlayerInventoryNoAck(0, sword);
        ack(markedTx);
        assertFalse(player.packetStateData.isSlowedByUsingItem());
        // Simulate re-set before T_post with old slowedTx: T_post still knows typeChanged == true
        player.packetStateData.setSlowedByUsingItem(true);
        ack(markedTx + 1);
        assertFalse(player.packetStateData.isSlowedByUsingItem());
    }

    @Test
    void entityStatus9ResetsWithTransactionSandwichAndStatus35DoesNotTouchSlowed() {
        player.packetStateData.slowedByUsingItemTransaction = player.lastTransactionReceived.get();
        player.packetStateData.setSlowedByUsingItem(true);

        // Status 35 = totem pop
        PacketSendEvent status35 = mockSendEvent(PacketType.Play.Server.ENTITY_STATUS,
                new WrapperPlayServerEntityStatus(player.entityID, 35));
        replication.onPacketSend(status35);
        assertTrue(player.packetStateData.isSlowedByUsingItem());

        // Status 9 = finish item use
        List<Runnable> afterSend = new ArrayList<>();
        PacketSendEvent status9 = mockSendEvent(PacketType.Play.Server.ENTITY_STATUS,
                new WrapperPlayServerEntityStatus(player.entityID, 9), afterSend);
        int seqBefore = player.packetStateData.metaUseSeq.get();
        replication.onPacketSend(status9);
        int markedTx = player.lastTransactionSent.get();
        afterSend.forEach(Runnable::run);
        assertEquals(markedTx + 1, player.lastTransactionSent.get());
        assertTrue(player.packetStateData.metaUseSeq.get() > seqBefore);

        ack(markedTx);
        assertFalse(player.packetStateData.isSlowedByUsingItem());

        // If client started a new use after markedTx, T_post must not wipe it
        player.packetStateData.slowedByUsingItemTransaction = markedTx;
        player.packetStateData.setSlowedByUsingItem(true);
        ack(markedTx + 1);
        assertTrue(player.packetStateData.isSlowedByUsingItem());
    }

    @Test
    void openWindowAndBookOnlyResetOn18Clients() {
        player.packetStateData.setSlowedByUsingItem(true);
        replication.onPacketSend(mockSendEvent(PacketType.Play.Server.OPEN_BOOK, null));
        replication.onPacketSend(mockSendEvent(PacketType.Play.Server.OPEN_WINDOW, null));
        assertTrue(player.packetStateData.isSlowedByUsingItem());

        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_8);
        List<Runnable> afterSend = new ArrayList<>();
        replication.onPacketSend(mockSendEvent(PacketType.Play.Server.OPEN_BOOK, null, afterSend));
        int markedTx = player.lastTransactionSent.get();
        afterSend.forEach(Runnable::run);
        ack(markedTx);
        assertFalse(player.packetStateData.isSlowedByUsingItem());
    }

    @Test
    void serverHeldItemChangeUpdatesOnPostTxUnlessClientScrolled() {
        List<Runnable> afterSend = new ArrayList<>();
        replication.onPacketSend(mockSendEvent(PacketType.Play.Server.HELD_ITEM_CHANGE,
                new WrapperPlayServerHeldItemChange(5), afterSend));
        int markedTx = player.lastTransactionSent.get();
        afterSend.forEach(Runnable::run);

        ack(markedTx);
        assertEquals(0, player.packetStateData.lastSlotSelected);
        ack(markedTx + 1);
        assertEquals(5, player.packetStateData.lastSlotSelected);
        assertEquals(5, inventory.inventory.getSelected());

        List<Runnable> afterSend2 = new ArrayList<>();
        replication.onPacketSend(mockSendEvent(PacketType.Play.Server.HELD_ITEM_CHANGE,
                new WrapperPlayServerHeldItemChange(2), afterSend2));
        int markedTx2 = player.lastTransactionSent.get();
        afterSend2.forEach(Runnable::run);
        ack(markedTx2);
        player.packetStateData.lastSlotSelected = 7;
        inventory.inventory.setSelected(7);
        player.packetStateData.lastClientSlotChangeTransaction = markedTx2;
        ack(markedTx2 + 1);
        assertEquals(7, player.packetStateData.lastSlotSelected);
        assertEquals(7, inventory.inventory.getSelected());
    }

    @Test
    void updateHealthUsesLastTransactionSentAndResetsOnDeathAndSpectator() {
        player.lastTransactionSent.set(30);
        player.lastTransactionReceived.set(10);
        player.food = 15;
        player.packetStateData.setSlowedByUsingItem(true);

        List<Runnable> afterSend = new ArrayList<>();
        PacketSendEvent healthEvent = mockSendEvent(PacketType.Play.Server.UPDATE_HEALTH,
                new WrapperPlayServerUpdateHealth(0.0F, 18, 0.0F), afterSend);
        new PacketPlayerJoinAndHealth().onPacketSend(healthEvent);
        int markedTx = player.lastTransactionSent.get();
        afterSend.forEach(Runnable::run);

        assertEquals(15, player.food);
        ack(markedTx);
        assertFalse(player.packetStateData.isSlowedByUsingItem());
        assertEquals(15, player.food);
        ack(markedTx + 1);
        assertEquals(18, player.food);

        player.packetStateData.setSlowedByUsingItem(true);
        PacketSendEvent gameState = mockSendEvent(PacketType.Play.Server.CHANGE_GAME_STATE,
                new WrapperPlayServerChangeGameState(WrapperPlayServerChangeGameState.Reason.CHANGE_GAME_MODE, GameMode.SPECTATOR.getId()));
        new PacketChangeGameState(player).onPreViaPacketSend(gameState);
        ack(player.lastTransactionSent.get());
        assertEquals(GameMode.SPECTATOR, player.gamemode);
        assertFalse(player.packetStateData.isSlowedByUsingItem());
    }

    @Test
    void respawnResetsItemUseStateAndClampsNoSlowBuffer() throws ReflectiveOperationException {
        NoSlow noSlow = player.checkManager.getNoSlow();
        GrimPlayerFixture.set(player, "cameraEntity", mock(CompensatedCameraEntity.class));
        GrimPlayerFixture.set(player, "filterMojangStupidityOnMojangStupidity", new Vector3dm());
        GrimPlayerFixture.set(player, "worldName", "world");
        GrimPlayerFixture.set(player, "possibleEyeHeights", new double[][]{{0.4, 1.62, 1.27}, {1.27, 1.62, 0.4}, {1.62, 1.27, 0.4}});
        player.compensatedEntities.self = new PacketEntitySelf(player);
        doCallRealMethod().when(player).addRealTimeTaskNow(any());
        doCallRealMethod().when(player).addRealTimeTaskNext(any());
        doCallRealMethod().when(player).addRealTimeTask(anyInt(), any());
        when(player.getLastTransactionSent()).thenCallRealMethod();
        when(player.checkManager.get(BadPacketsE.class)).thenReturn(mock(BadPacketsE.class));
        when(player.checkManager.get(BadPacketsF.class)).thenReturn(mock(BadPacketsF.class));
        when(player.checkManager.get(BadPacketsG.class)).thenReturn(mock(BadPacketsG.class));
        when(player.checkManager.get(BadPacketsH.class)).thenReturn(mock(BadPacketsH.class));
        when(player.checkManager.get(ElytraFrequency.class)).thenReturn(mock(ElytraFrequency.class));

        SpectateManager originalSpectate = GrimAPI.INSTANCE.getSpectateManager();
        SpectateManager spectate = mock(SpectateManager.class);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "spectateManager", spectate);
        try {
            player.packetStateData.setSlowedByUsingItem(true);
            WrapperPlayServerRespawn respawn = new WrapperPlayServerRespawn(
                    DimensionTypes.OVERWORLD, "world", Difficulty.NORMAL, 0L, GameMode.SURVIVAL, GameMode.SURVIVAL,
                    false, false, WrapperPlayServerRespawn.KEEP_ALL_DATA, null, null);

            List<Runnable> afterSend = new ArrayList<>();
            PacketSendEvent respawnEvent = mockSendEvent(PacketType.Play.Server.RESPAWN, respawn, afterSend);
            new PacketPlayerRespawn().onPacketSend(respawnEvent);
            int markedTx = player.lastTransactionSent.get();
            afterSend.forEach(Runnable::run);

            ack(markedTx);
            verify(noSlow, never()).clampBufferOnReset();

            ack(markedTx + 1);
            assertFalse(player.packetStateData.isSlowedByUsingItem());
            verify(noSlow, times(1)).clampBufferOnReset();
        } finally {
            GrimPlayerFixture.set(GrimAPI.INSTANCE, "spectateManager", originalSpectate);
        }
    }

    @Test
    void compensatedCooldownDoesNotTickOnTeleport() {
        CompensatedCooldown cooldown = new CompensatedCooldown(player);
        ResourceLocation pearl = ItemTypes.ENDER_PEARL.getName();
        cooldown.addCooldown(pearl, 2, 5);
        player.lastTransactionReceived.set(10);
        ItemStack stack = ItemStack.builder().type(ItemTypes.ENDER_PEARL).build();

        PacketReceiveEvent flying = mock(PacketReceiveEvent.class);
        when(flying.getPacketType()).thenReturn(PacketType.Play.Client.PLAYER_POSITION);
        player.packetStateData.lastPacketWasTeleport = true;
        cooldown.onPrePredictionPacketReceive(flying);
        cooldown.onPrePredictionPacketReceive(flying);
        assertTrue(cooldown.hasItem(stack));

        player.packetStateData.lastPacketWasTeleport = false;
        cooldown.onPrePredictionPacketReceive(flying);
        cooldown.onPrePredictionPacketReceive(flying);
        assertFalse(cooldown.hasItem(stack));
    }

    private void sendSetPlayerInventoryThroughPipeline(int slot, ItemStack item) {
        int txBefore = player.lastTransactionSent.get();
        int markedTx = sendSetPlayerInventoryNoAck(slot, item);
        if (player.lastTransactionSent.get() > txBefore) {
            ack(markedTx);
            ack(player.lastTransactionSent.get());
        }
    }

    private int sendSetPlayerInventoryNoAck(int slot, ItemStack item) {
        List<Runnable> afterSend = new ArrayList<>();
        PacketSendEvent event = mockSendEvent(PacketType.Play.Server.SET_PLAYER_INVENTORY,
                new WrapperPlayServerSetPlayerInventory(slot, item), afterSend);
        replication.onPacketSend(event);
        int markedTx = player.lastTransactionSent.get();
        inventory.onPacketSend(event);
        afterSend.forEach(Runnable::run);
        return markedTx;
    }

    private PacketSendEvent mockSendEvent(PacketType.Play.Server type, Object wrapper) {
        return mockSendEvent(type, wrapper, new ArrayList<>());
    }

    private PacketSendEvent mockSendEvent(PacketType.Play.Server type, Object wrapper, List<Runnable> afterSend) {
        PacketSendEvent event = mock(PacketSendEvent.class);
        when(event.getPacketType()).thenReturn(type);
        when(event.getUser()).thenReturn(user);
        when(event.getServerVersion()).thenReturn(ServerVersion.V_1_21_11);
        when(event.getTasksAfterSend()).thenReturn(afterSend);
        if (wrapper != null) {
            doReturn(wrapper).when(event).getLastUsedWrapper();
        }
        return event;
    }

    private void ack(int tx) {
        player.lastTransactionReceived.set(tx);
        player.latencyUtils.handleNettySyncTransaction(tx);
    }
}
