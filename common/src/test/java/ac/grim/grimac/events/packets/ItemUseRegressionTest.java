package ac.grim.grimac.events.packets;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.checks.impl.movement.NoSlow;
import ac.grim.grimac.manager.AttackCooldownHandler;
import ac.grim.grimac.platform.api.PlatformLoader;
import ac.grim.grimac.platform.api.manager.ItemResetHandler;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.api.scheduler.PacketLoopScheduler;
import ac.grim.grimac.platform.api.scheduler.PlatformScheduler;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.PlayerDataManager;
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
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.protocol.world.BlockFace;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemUseRegressionTest {
    private GrimPlayer player;
    private CompensatedInventory inventory;
    private PlatformPlayer platformPlayer;
    private ItemResetHandler resetHandler;
    private User user;
    private PlayerDataManager originalPlayers;
    private PlatformLoader originalLoader;

    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
        assertNotNull(ac.grim.grimac.utils.latency.CompensatedWorld.blockVersion);
    }

    @BeforeEach
    void setup() throws ReflectiveOperationException {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_11);
        player = GrimPlayerFixture.player();
        player.entityID = 100;
        player.food = 10;
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_11);
        when(player.supportsEndTick()).thenReturn(true);
        when(player.isResetItemUsageOnItemUpdate()).thenReturn(true);
        when(player.isResetItemUsageOnItemUse()).thenReturn(true);
        when(player.isResetItemUsageOnAttack()).thenReturn(true);

        platformPlayer = mock(PlatformPlayer.class);
        GrimPlayerFixture.set(player, "platformPlayer", platformPlayer);
        GrimPlayerFixture.set(player, "attackCooldown", mock(AttackCooldownHandler.class));
        GrimPlayerFixture.set(player, "latencyUtils", new LatencyUtils(player));
        doAnswer(call -> {
            player.lastTransactionSent.incrementAndGet();
            return null;
        }).when(player).sendTransaction();
        when(player.checkManager.getCompensatedCooldown()).thenReturn(new CompensatedCooldown(player));
        when(player.checkManager.getNoSlow()).thenReturn(mock(NoSlow.class));

        inventory = new CompensatedInventory(player);
        GrimPlayerFixture.set(player, "inventory", inventory);

        user = mock(User.class);
        when(user.getClientVersion()).thenAnswer(call -> player.getClientVersion());
        GrimPlayerFixture.set(player, "user", user);

        originalPlayers = GrimAPI.INSTANCE.getPlayerDataManager();
        originalLoader = GrimAPI.INSTANCE.getLoader();

        PlayerDataManager players = mock(PlayerDataManager.class);
        when(players.getPlayer(user)).thenReturn(player);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", players);

        resetHandler = mock(ItemResetHandler.class);
        PacketLoopScheduler packetLoopScheduler = mock(PacketLoopScheduler.class);
        when(packetLoopScheduler.run(any(), any(), any())).thenAnswer(call -> {
            ((Runnable) call.getArgument(2)).run();
            return null;
        });
        PlatformScheduler scheduler = mock(PlatformScheduler.class);
        when(scheduler.getPacketLoopScheduler()).thenReturn(packetLoopScheduler);
        PlatformLoader loader = mock(PlatformLoader.class);
        when(loader.getScheduler()).thenReturn(scheduler);
        when(loader.getItemResetHandler()).thenReturn(resetHandler);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "loader", loader);
    }

    @AfterEach
    void cleanup() throws ReflectiveOperationException {
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", originalPlayers);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "loader", originalLoader);
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
    }

    @Test
    void staleInventoryResyncWithSameActiveItemTypeDoesNotCancelEating() {
        inventory.inventory.setHeldItem(ItemStack.builder().type(ItemTypes.DIAMOND_SWORD).amount(1).build());
        when(resetHandler.getItemUsageHand(platformPlayer)).thenReturn(InteractionHand.MAIN_HAND);
        when(resetHandler.getItemUsageType(platformPlayer)).thenReturn(ItemTypes.APPLE);

        List<Runnable> afterSend = new ArrayList<>();
        PacketSendEvent event = mockSendEvent(PacketType.Play.Server.SET_SLOT, afterSend);
        WrapperPlayServerSetSlot slot = new WrapperPlayServerSetSlot(0, 0, 36,
                ItemStack.builder().type(ItemTypes.APPLE).amount(3).build());
        ServerItemUseReplicationHandler.handleSetSlot(player, event, slot);
        int markedTx = player.lastTransactionSent.get();
        afterSend.forEach(Runnable::run);

        ack(markedTx);
        verify(resetHandler, never()).resetItemUsage(platformPlayer);
    }

    @Test
    void setSlotWithDifferentItemTypeStillResetsEvenWhenNotSlowedByGrim() {
        inventory.inventory.setHeldItem(ItemStack.builder().type(ItemTypes.CROSSBOW).amount(1).build());
        player.packetStateData.setSlowedByUsingItem(false);
        when(resetHandler.getItemUsageHand(platformPlayer)).thenReturn(InteractionHand.MAIN_HAND);
        when(resetHandler.getItemUsageType(platformPlayer)).thenReturn(ItemTypes.CROSSBOW);

        List<Runnable> afterSend = new ArrayList<>();
        PacketSendEvent event = mockSendEvent(PacketType.Play.Server.SET_SLOT, afterSend);
        WrapperPlayServerSetSlot slot = new WrapperPlayServerSetSlot(0, 0, 36,
                ItemStack.builder().type(ItemTypes.STONE).amount(1).build());
        ServerItemUseReplicationHandler.handleSetSlot(player, event, slot);
        int markedTx = player.lastTransactionSent.get();
        afterSend.forEach(Runnable::run);

        ack(markedTx);
        verify(resetHandler, times(1)).resetItemUsage(platformPlayer);
    }

    @Test
    void windowItemsFailsSafeAndResetsWhenPlatformCannotReportActiveItemType() {
        inventory.inventory.setHeldItem(ItemStack.builder().type(ItemTypes.AIR).build());
        when(resetHandler.getItemUsageHand(platformPlayer)).thenReturn(InteractionHand.MAIN_HAND);
        when(resetHandler.getItemUsageType(platformPlayer)).thenReturn(null);

        List<ItemStack> items = new ArrayList<>();
        for (int i = 0; i < 46; i++) {
            items.add(i == 36 ? ItemStack.builder().type(ItemTypes.APPLE).amount(1).build() : ItemStack.EMPTY);
        }
        List<Runnable> afterSend = new ArrayList<>();
        PacketSendEvent event = mockSendEvent(PacketType.Play.Server.WINDOW_ITEMS, afterSend);
        ServerItemUseReplicationHandler.handleWindowItems(player, event, new WrapperPlayServerWindowItems(0, 0, items, null));
        int markedTx = player.lastTransactionSent.get();
        afterSend.forEach(Runnable::run);

        ack(markedTx);
        verify(resetHandler, times(1)).resetItemUsage(platformPlayer);
    }

    @Test
    void sameTickDualHandFallthroughPreservesMainHandUseButLaterTickOffhandResetsIt() {
        inventory.inventory.setHeldItem(ItemStack.builder().type(ItemTypes.CROSSBOW).amount(1).build());
        inventory.inventory.getInventoryStorage().setItem(45, ItemStack.builder().type(ItemTypes.APPLE).amount(4).build());

        PacketPlayerUseItemMonitor monitor = new PacketPlayerUseItemMonitor();
        ItemUseTickProcessor tickProcessor = new ItemUseTickProcessor(player);

        monitor.onPacketReceive(useItemEvent(InteractionHand.MAIN_HAND));
        verify(resetHandler, times(1)).resetItemUsage(platformPlayer);
        clearInvocations(resetHandler);

        when(resetHandler.getItemUsageHand(platformPlayer)).thenReturn(InteractionHand.MAIN_HAND);

        monitor.onPacketReceive(useItemEvent(InteractionHand.OFF_HAND));
        verify(resetHandler, never()).resetItemUsage(platformPlayer);

        monitor.onPacketReceive(useItemEvent(InteractionHand.OFF_HAND));
        verify(resetHandler, times(1)).resetItemUsage(platformPlayer);
        clearInvocations(resetHandler);

        monitor.onPacketReceive(useItemEvent(InteractionHand.MAIN_HAND));
        clearInvocations(resetHandler);

        PacketReceiveEvent tickEnd = mock(PacketReceiveEvent.class);
        when(tickEnd.getPacketType()).thenReturn(PacketType.Play.Client.CLIENT_TICK_END);
        when(tickEnd.getUser()).thenReturn(user);
        tickProcessor.onPrePredictionPacketReceive(tickEnd);

        monitor.onPacketReceive(useItemEvent(InteractionHand.OFF_HAND));
        verify(resetHandler, times(1)).resetItemUsage(platformPlayer);
    }

    @Test
    void silentIdlePongBetweenMainAndOffhandUseClosesLegacyCrossbowBypass() {
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_20_3);
        when(player.supportsEndTick()).thenReturn(false);
        inventory.inventory.setHeldItem(ItemStack.builder().type(ItemTypes.CROSSBOW).amount(1).build());
        inventory.inventory.getInventoryStorage().setItem(45, ItemStack.builder().type(ItemTypes.APPLE).amount(4).build());

        PacketPlayerUseItemMonitor monitor = new PacketPlayerUseItemMonitor();
        player.lastTransactionReceived.set(99);
        monitor.onPacketReceive(useItemEvent(InteractionHand.MAIN_HAND));
        clearInvocations(resetHandler);

        when(resetHandler.getItemUsageHand(platformPlayer)).thenReturn(InteractionHand.MAIN_HAND);
        player.lastTransactionReceived.set(100);
        monitor.onPacketReceive(useItemEvent(InteractionHand.OFF_HAND));
        verify(resetHandler, times(1)).resetItemUsage(platformPlayer);
    }

    @Test
    void attackAndStabDoNotThrowWhenPlatformPlayerIsNull() throws ReflectiveOperationException {
        GrimPlayerFixture.set(player, "platformPlayer", null);
        ac.grim.grimac.utils.latency.CompensatedEntities entities = new ac.grim.grimac.utils.latency.CompensatedEntities(player);
        entities.self = new ac.grim.grimac.utils.data.packetentity.PacketEntitySelf(player);
        entities.entityMap.put(42, mock(ac.grim.grimac.utils.data.packetentity.PacketEntity.class));
        GrimPlayerFixture.set(player, "compensatedEntities", entities);

        PacketPlayerAttack listener = new PacketPlayerAttack();

        PacketReceiveEvent stab = mock(PacketReceiveEvent.class);
        when(stab.getPacketType()).thenReturn(PacketType.Play.Client.PLAYER_DIGGING);
        when(stab.getUser()).thenReturn(user);
        doReturn(new WrapperPlayClientPlayerDigging(DiggingAction.STAB, new Vector3i(0, 0, 0), BlockFace.UP, 0))
                .when(stab).getLastUsedWrapper();
        assertDoesNotThrow(() -> listener.onPacketReceive(stab));

        PacketReceiveEvent attack = mock(PacketReceiveEvent.class);
        when(attack.getPacketType()).thenReturn(PacketType.Play.Client.INTERACT_ENTITY);
        when(attack.getUser()).thenReturn(user);
        doReturn(new WrapperPlayClientInteractEntity(
                42, WrapperPlayClientInteractEntity.InteractAction.ATTACK, InteractionHand.MAIN_HAND, Optional.empty(), Optional.empty()))
                .when(attack).getLastUsedWrapper();
        assertDoesNotThrow(() -> listener.onPacketReceive(attack));
        verify(resetHandler, never()).resetItemUsage(any());
    }

    private PacketReceiveEvent useItemEvent(InteractionHand hand) {
        PacketReceiveEvent event = mock(PacketReceiveEvent.class);
        when(event.isCancelled()).thenReturn(false);
        when(event.getPacketType()).thenReturn(PacketType.Play.Client.USE_ITEM);
        when(event.getUser()).thenReturn(user);
        doReturn(new WrapperPlayClientUseItem(hand)).when(event).getLastUsedWrapper();
        return event;
    }

    private PacketSendEvent mockSendEvent(PacketType.Play.Server type, List<Runnable> afterSend) {
        PacketSendEvent event = mock(PacketSendEvent.class);
        when(event.getPacketType()).thenReturn(type);
        when(event.getUser()).thenReturn(user);
        when(event.getServerVersion()).thenReturn(ServerVersion.V_1_21_11);
        when(event.getTasksAfterSend()).thenReturn(afterSend);
        return event;
    }

    private void ack(int tx) {
        player.lastTransactionReceived.set(tx);
        player.latencyUtils.handleNettySyncTransaction(tx);
    }
}
