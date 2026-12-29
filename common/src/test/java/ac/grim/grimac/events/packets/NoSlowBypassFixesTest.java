package ac.grim.grimac.events.packets;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseBuf;
import ac.grim.grimac.checks.impl.inventory.InventoryE;
import ac.grim.grimac.checks.impl.movement.NoSlow;
import ac.grim.grimac.checks.impl.packetorder.PacketOrderE;
import ac.grim.grimac.checks.impl.packetorder.PacketOrderProcessor;
import ac.grim.grimac.checks.impl.sprint.ItemUseSprint;
import ac.grim.grimac.checks.impl.sprint.SneakSprint;
import ac.grim.grimac.manager.AttackCooldownHandler;
import ac.grim.grimac.manager.LastInstanceManager;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.anticheat.PlayerDataManager;
import ac.grim.grimac.predictionengine.UncertaintyHandler;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.update.PositionUpdate;
import ac.grim.grimac.utils.anticheat.update.PredictionComplete;
import ac.grim.grimac.utils.inventory.Inventory;
import ac.grim.grimac.utils.item.BowItem;
import ac.grim.grimac.utils.item.ItemBehaviourRegistry;
import ac.grim.grimac.utils.latency.CompensatedCooldown;
import ac.grim.grimac.utils.latency.CompensatedInventory;
import ac.grim.grimac.utils.latency.LatencyUtils;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemConsumable;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.enchantment.type.EnchantmentTypes;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.BlockFace;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetCooldown;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NoSlowBypassFixesTest {

    private GrimPlayer player;
    private User user;
    private CompensatedInventory inventory;
    private NoSlow noSlow;
    private PlayerDataManager originalPlayers;

    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
        player = GrimPlayerFixture.player();
        user = mock(User.class);
        when(user.getClientVersion()).thenAnswer(inv -> player.getClientVersion());
        GrimPlayerFixture.set(player, "user", user);
        GrimPlayerFixture.set(player, "lastInstanceManager", new LastInstanceManager(player));
        GrimPlayerFixture.set(player, "uncertaintyHandler", new UncertaintyHandler(player));
        GrimPlayerFixture.set(player, "latencyUtils", new LatencyUtils(player));
        GrimPlayerFixture.set(player, "placeUseItemPackets", new java.util.ArrayDeque<>());
        GrimPlayerFixture.set(player, "packetOrderProcessor", new PacketOrderProcessor(player));
        AttackCooldownHandler attackCooldown = new AttackCooldownHandler(player);
        GrimPlayerFixture.set(player, "attackCooldown", attackCooldown);
        inventory = new CompensatedInventory(player);
        inventory.isPacketInventoryActive = true;
        GrimPlayerFixture.set(player, "inventory", inventory);
        noSlow = mock(NoSlow.class);
        when(player.checkManager.getNoSlow()).thenReturn(noSlow);
        when(player.checkManager.getCompensatedCooldown()).thenReturn(new CompensatedCooldown(player));
        when(player.getTransactionPing()).thenReturn(50);
        when(player.inVehicle()).thenReturn(false);
        when(player.supportsEndTick()).thenReturn(true);
        originalPlayers = GrimAPI.INSTANCE.getPlayerDataManager();
        PlayerDataManager players = mock(PlayerDataManager.class);
        when(players.getPlayer(user)).thenReturn(player);
        GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", players);
    }

    @AfterEach
    void tearDown() throws ReflectiveOperationException {
        if (originalPlayers != null) {
            GrimPlayerFixture.set(GrimAPI.INSTANCE, "playerDataManager", originalPlayers);
        }
    }

    @Test
    void cancelledHeldItemChangeIsIgnoredByMonitorAndResyncedByPacketOrderEAndInventoryE() throws Exception {
        ItemStack apple = edibleApple();
        inventory.inventory.setHeldItem(apple);
        player.packetStateData.lastSlotSelected = 0;

        PacketOrderE orderE = mock(PacketOrderE.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(orderE, "player", player);
        GrimPlayerFixture.set(orderE, "verbose", new VerboseBuf());
        GrimPlayerFixture.set(orderE, "flags", new java.util.ArrayDeque<Integer>());
        doReturn(true).when(orderE).flag(any(Verbose.Writer.class));
        doReturn(true).when(orderE).shouldModifyPackets();
        when(player.canSkipTicks()).thenReturn(false);
        GrimPlayerFixture.set(player.packetOrderProcessor, "attacking", true);

        PacketReceiveEvent cancelledEvent = receiveEvent(PacketType.Play.Client.HELD_ITEM_CHANGE,
                new WrapperPlayClientHeldItemChange(3));
        orderE.onPacketReceive(cancelledEvent);
        assertTrue(cancelledEvent.isCancelled());
        ArgumentCaptor<PacketWrapper<?>> sent = ArgumentCaptor.forClass(PacketWrapper.class);
        verify(user, times(1)).sendPacket(sent.capture());
        assertInstanceOf(WrapperPlayServerHeldItemChange.class, sent.getValue());
        assertEquals(0, ((WrapperPlayServerHeldItemChange) sent.getValue()).getSlot());

        InventoryE invE = mock(InventoryE.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(invE, "player", player);
        GrimPlayerFixture.set(invE, "lastTransaction", 0L);
        doReturn(true).when(invE).flag(anyString());
        doReturn(true).when(invE).shouldModifyPackets();
        player.hasInventoryOpen = true;
        invE.onPacketReceive(cancelledEvent);
        verify(user, times(1)).sendPacket(any(PacketWrapper.class));

        PacketPlayerUseItemMonitor monitor = new PacketPlayerUseItemMonitor();
        monitor.onPacketReceive(cancelledEvent);
        assertEquals(0, player.packetStateData.lastSlotSelected);
        assertEquals(0, inventory.inventory.getSelected());

        PacketReceiveEvent accepted = receiveEvent(PacketType.Play.Client.HELD_ITEM_CHANGE,
                new WrapperPlayClientHeldItemChange(3));
        monitor.onPacketReceive(accepted);
        assertEquals(3, player.packetStateData.lastSlotSelected);
        assertEquals(3, inventory.inventory.getSelected());
        var startStackField = CompensatedInventory.class.getDeclaredField("startOfTickStack");
        startStackField.setAccessible(true);
        assertEquals(ItemTypes.APPLE, ((ItemStack) startStackField.get(inventory)).getType());
    }

    @Test
    void metaGateAllowsInFlightServerInventoryChangeForOffhandSwap() {
        player.packetStateData.lastSlotSelected = 0;
        inventory.inventory.setHeldItem(ItemStack.EMPTY);
        assertTrue(ItemUseStateHelper.isHandEmptyForMetaGate(player, InteractionHand.MAIN_HAND));

        player.lastTransactionSent.set(12);
        player.lastTransactionReceived.set(10);
        inventory.inventory.getInventoryStorage().handleServerCorrectSlot(Inventory.HOTBAR_OFFSET);
        assertFalse(ItemUseStateHelper.isHandEmptyForMetaGate(player, InteractionHand.MAIN_HAND));

        player.lastTransactionReceived.set(13);
        inventory.inventory.getInventoryStorage().setItem(Inventory.HOTBAR_OFFSET, ItemStack.EMPTY);
        assertTrue(ItemUseStateHelper.isHandEmptyForMetaGate(player, InteractionHand.MAIN_HAND));
    }

    @Test
    void pairedUseItemPreservesFirstHandAndAllowsServerMetadataCorrection() {
        ItemStack apple = edibleApple();
        player.packetStateData.lastSlotSelected = 0;
        inventory.inventory.setHeldItem(apple);
        inventory.inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, apple);

        player.lastTransactionReceived.set(10);
        PacketPlayerDigging.handleUseItem(player, InteractionHand.MAIN_HAND);
        assertTrue(player.packetStateData.isSlowedByUsingItem());
        assertEquals(InteractionHand.MAIN_HAND, player.packetStateData.getItemInUseHand());
        assertEquals(10, player.packetStateData.slowedByUsingItemTransaction);

        player.lastTransactionReceived.set(15);
        PacketPlayerDigging.handleUseItem(player, InteractionHand.OFF_HAND);
        assertEquals(InteractionHand.MAIN_HAND, player.packetStateData.getItemInUseHand());
        assertEquals(10, player.packetStateData.slowedByUsingItemTransaction);

        player.packetStateData.resetItemUseState();
        player.lastTransactionReceived.set(20);
        PacketPlayerDigging.handleUseItem(player, InteractionHand.OFF_HAND);
        PacketPlayerDigging.handleUseItem(player, InteractionHand.MAIN_HAND);
        assertEquals(InteractionHand.OFF_HAND, player.packetStateData.getItemInUseHand());

        PacketPlayerUseItemMonitor.handleHeldItemChange(player, 1);
        new ItemUseTickProcessor(player).onPrePredictionPacketReceive(receiveEvent(PacketType.Play.Client.CLIENT_TICK_END, null));
        assertTrue(player.packetStateData.isSlowedByUsingItem());
        assertEquals(InteractionHand.OFF_HAND, player.packetStateData.getItemInUseHand());
    }

    @Test
    void bowItem1_9AndAdaptiveServerOracleTimeoutWorkWithoutQuickTapFp() {
        assertSame(BowItem.INSTANCE, ItemBehaviourRegistry.getItemBehaviour(player, ItemTypes.BOW));
        ItemStack bow = ItemStack.builder().type(ItemTypes.BOW).amount(1).build();
        ItemStack infinityBow = ItemStack.builder().type(ItemTypes.BOW).amount(1).build();
        infinityBow.setEnchantments(List.of(
                com.github.retrooper.packetevents.protocol.item.enchantment.Enchantment.builder()
                        .type(EnchantmentTypes.INFINITY_ARROWS).level(1).build()));

        assertFalse(BowItem.INSTANCE.canUse(bow, player.compensatedWorld, player, InteractionHand.MAIN_HAND));
        inventory.inventory.getInventoryStorage().setItem(9, ItemStack.builder().type(ItemTypes.ARROW).amount(1).build());
        assertFalse(BowItem.INSTANCE.canUse(bow, player.compensatedWorld, player, InteractionHand.MAIN_HAND));
        assertTrue(BowItem.INSTANCE.canUse(infinityBow, player.compensatedWorld, player, InteractionHand.MAIN_HAND));

        inventory.inventory.getInventoryStorage().setItem(9, ItemStack.builder().type(ItemTypes.ARROW).amount(2).build());
        assertTrue(BowItem.INSTANCE.canUse(bow, player.compensatedWorld, player, InteractionHand.MAIN_HAND));

        inventory.inventory.getInventoryStorage().setItem(9, ItemStack.EMPTY);
        player.gamemode = GameMode.CREATIVE;
        assertTrue(BowItem.INSTANCE.canUse(bow, player.compensatedWorld, player, InteractionHand.MAIN_HAND));
        player.gamemode = GameMode.SURVIVAL;

        player.packetStateData.lastSlotSelected = 0;
        inventory.inventory.setHeldItem(ItemStack.builder().type(ItemTypes.CROSSBOW).amount(1).build());
        assertEquals(1000, ItemUseStateHelper.resolveMetaUseTimeoutMs(player, InteractionHand.MAIN_HAND, 0));

        PacketPlayerDigging.handleUseItem(player, InteractionHand.MAIN_HAND);
        when(player.getTransactionPing()).thenReturn(20);
        assertEquals(100, ItemUseStateHelper.resolveMetaUseTimeoutMs(player, InteractionHand.MAIN_HAND, 0));
        when(player.getTransactionPing()).thenReturn(200);
        assertEquals(150, ItemUseStateHelper.resolveMetaUseTimeoutMs(player, InteractionHand.MAIN_HAND, 0));
        when(player.getTransactionPing()).thenReturn(900);
        assertEquals(250, ItemUseStateHelper.resolveMetaUseTimeoutMs(player, InteractionHand.MAIN_HAND, 0));

        new PacketPlayerDigging().onPacketReceive(receiveEvent(PacketType.Play.Client.PLAYER_DIGGING,
                new WrapperPlayClientPlayerDigging(DiggingAction.RELEASE_USE_ITEM, Vector3i.zero(), BlockFace.DOWN, 0)));
        assertEquals(1000, ItemUseStateHelper.resolveMetaUseTimeoutMs(player, InteractionHand.MAIN_HAND, 0));
    }

    @Test
    void sprintDeMorganAndPacketOrderCancelUseItemWorkCorrectly() throws Exception {
        ItemUseSprint useSprint = mock(ItemUseSprint.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(useSprint, "player", player);
        doReturn(true).when(useSprint).flagWithSetback();

        SneakSprint sneakSprint = mock(SneakSprint.class, CALLS_REAL_METHODS);
        GrimPlayerFixture.set(sneakSprint, "player", player);
        doReturn(true).when(sneakSprint).flagWithSetback();

        PredictionComplete checked = new PredictionComplete(0, mock(PositionUpdate.class), true);
        player.isSprinting = true;
        player.wasTouchingWater = false;
        player.packetStateData.setSlowedByUsingItem(true);
        player.isSlowMovement = true;
        player.sneakingSpeedMultiplier = 0.3f;

        sneakSprint.onPredictionComplete(checked);
        verify(sneakSprint, times(1)).flagWithSetback();

        useSprint.onPredictionComplete(checked);
        useSprint.onPredictionComplete(checked);
        verify(useSprint, times(1)).flagWithSetback();

        player.packetStateData.setSlowedByUsingItem(false);
        useSprint.onPredictionComplete(checked);
        player.packetStateData.setSlowedByUsingItem(true);
        useSprint.onPredictionComplete(checked);
        verify(useSprint, times(1)).flagWithSetback();

        player.wasTouchingWater = true;
        sneakSprint.onPredictionComplete(checked);
        useSprint.onPredictionComplete(checked);
        verify(sneakSprint, times(1)).flagWithSetback();
        verify(useSprint, times(1)).flagWithSetback();

        PacketReceiveEvent cancelUse = receiveEvent(PacketType.Play.Client.PLAYER_DIGGING,
                new WrapperPlayClientPlayerDigging(DiggingAction.CANCEL_USE_ITEM, Vector3i.zero(), BlockFace.DOWN, 0));
        player.packetOrderProcessor.onPacketReceive(cancelUse);
        assertTrue(player.packetOrderProcessor.isReleasing());
    }

    @Test
    void packetPlayerCooldownSandwichesTransactionsAndTicksWhileStandingStill() {
        CompensatedCooldown cooldown = new CompensatedCooldown(player);
        when(player.checkManager.getCompensatedCooldown()).thenReturn(cooldown);
        doAnswer(inv -> {
            player.lastTransactionSent.incrementAndGet();
            return null;
        }).when(player).sendTransaction();

        ResourceLocation shield = ItemTypes.SHIELD.getName();
        ItemStack shieldStack = ItemStack.builder().type(ItemTypes.SHIELD).amount(1).build();
        List<Runnable> afterSend = new ArrayList<>();
        PacketSendEvent sendEvent = mock(PacketSendEvent.class);
        when(sendEvent.getPacketType()).thenReturn(PacketType.Play.Server.SET_COOLDOWN);
        when(sendEvent.getUser()).thenReturn(user);
        when(sendEvent.getServerVersion()).thenReturn(ServerVersion.V_1_21_4);
        when(sendEvent.getTasksAfterSend()).thenReturn(afterSend);
        when(sendEvent.getLastUsedWrapper()).thenCallRealMethod();
        doCallRealMethod().when(sendEvent).setLastUsedWrapper(any());
        sendEvent.setLastUsedWrapper(new WrapperPlayServerSetCooldown(shield, 2));

        player.lastTransactionSent.set(10);
        new PacketPlayerCooldown().onPacketSend(sendEvent);
        int preTx = player.lastTransactionSent.get();
        afterSend.forEach(Runnable::run);
        int postTx = player.lastTransactionSent.get();
        assertEquals(11, preTx);
        assertEquals(12, postTx);

        player.lastTransactionReceived.set(preTx);
        player.latencyUtils.handleNettySyncTransaction(preTx);
        assertTrue(cooldown.hasItem(shieldStack));

        PacketReceiveEvent tickEnd = receiveEvent(PacketType.Play.Client.CLIENT_TICK_END, null);
        cooldown.onPrePredictionPacketReceive(tickEnd);
        cooldown.onPrePredictionPacketReceive(tickEnd);
        assertTrue(cooldown.hasItem(shieldStack), "Cooldown must not expire before client receives SET_COOLDOWN");

        player.lastTransactionReceived.set(postTx);
        player.latencyUtils.handleNettySyncTransaction(postTx);
        cooldown.onPrePredictionPacketReceive(tickEnd);
        assertTrue(cooldown.hasItem(shieldStack));
        cooldown.onPrePredictionPacketReceive(tickEnd);
        assertFalse(cooldown.hasItem(shieldStack));
    }

    private static ItemStack edibleApple() {
        return ItemStack.builder().type(ItemTypes.APPLE).amount(1)
                .component(ComponentTypes.CONSUMABLE, new ItemConsumable(
                        1.6f, ItemConsumable.Animation.EAT,
                        com.github.retrooper.packetevents.protocol.sound.Sounds.ENTITY_GENERIC_EAT,
                        true, List.of()))
                .build();
    }

    private PacketReceiveEvent receiveEvent(PacketTypeCommon type, PacketWrapper<?> wrapper) {
        PacketReceiveEvent event = mock(PacketReceiveEvent.class);
        when(event.getUser()).thenReturn(user);
        when(event.getServerVersion()).thenReturn(ServerVersion.V_1_21_4);
        when(event.getPacketType()).thenReturn(type);
        when(event.isCancelled()).thenCallRealMethod();
        doCallRealMethod().when(event).setCancelled(anyBoolean());
        when(event.getLastUsedWrapper()).thenCallRealMethod();
        doCallRealMethod().when(event).setLastUsedWrapper(any());
        if (wrapper != null) {
            event.setLastUsedWrapper(wrapper);
        }
        return event;
    }
}
