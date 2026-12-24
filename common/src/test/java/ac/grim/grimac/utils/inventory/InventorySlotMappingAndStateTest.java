package ac.grim.grimac.utils.inventory;

import ac.grim.grimac.manager.AttackCooldownHandler;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.anticheat.update.BlockPlace;
import ac.grim.grimac.utils.inventory.inventory.NotImplementedMenu;
import ac.grim.grimac.utils.latency.CompensatedInventory;
import ac.grim.grimac.utils.latency.LatencyUtils;
import ac.grim.grimac.utils.lists.CorrectingPlayerInventoryStorage;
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
import com.github.retrooper.packetevents.protocol.world.BlockFace;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InventorySlotMappingAndStateTest {
    private GrimPlayer player;
    private CompensatedInventory compensatedInventory;
    private User user;

    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
        assertNotNull(ac.grim.grimac.utils.latency.CompensatedWorld.blockVersion);
    }

    @BeforeEach
    void setup() throws ReflectiveOperationException {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_11);
        player = GrimPlayerFixture.player();
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_11);
        GrimPlayerFixture.set(player, "attackCooldown", mock(AttackCooldownHandler.class));
        GrimPlayerFixture.set(player, "latencyUtils", new LatencyUtils(player));
        compensatedInventory = new CompensatedInventory(player);
        GrimPlayerFixture.set(player, "inventory", compensatedInventory);
        user = mock(User.class);
        when(user.getClientVersion()).thenReturn(ClientVersion.V_1_21_11);
    }

    @AfterEach
    void cleanup() {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
    }

    @Test
    void getBukkitSlotMapsStorageIndicesCorrectly() {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_11);
        for (int s = 0; s <= 3; s++) {
            assertEquals(-1, CorrectingPlayerInventoryStorage.getBukkitSlot(s));
        }
        assertEquals(39, CorrectingPlayerInventoryStorage.getBukkitSlot(Inventory.SLOT_HELMET));
        assertEquals(38, CorrectingPlayerInventoryStorage.getBukkitSlot(Inventory.SLOT_CHESTPLATE));
        assertEquals(37, CorrectingPlayerInventoryStorage.getBukkitSlot(Inventory.SLOT_LEGGINGS));
        assertEquals(36, CorrectingPlayerInventoryStorage.getBukkitSlot(Inventory.SLOT_BOOTS));
        assertEquals(-1, CorrectingPlayerInventoryStorage.getBukkitSlot(8));
        assertEquals(9, CorrectingPlayerInventoryStorage.getBukkitSlot(9));
        assertEquals(35, CorrectingPlayerInventoryStorage.getBukkitSlot(35));
        assertEquals(0, CorrectingPlayerInventoryStorage.getBukkitSlot(36));
        assertEquals(8, CorrectingPlayerInventoryStorage.getBukkitSlot(44));
        assertEquals(40, CorrectingPlayerInventoryStorage.getBukkitSlot(45));
        assertEquals(-1, CorrectingPlayerInventoryStorage.getBukkitSlot(46));

        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_8_8);
        assertEquals(-1, CorrectingPlayerInventoryStorage.getBukkitSlot(45));
    }

    @Test
    void playerInventorySlotMapperMapsAndIgnoresSlotsAbove40() {
        assertEquals(36, InventorySlotMapper.playerInventorySlotToStorage(0));
        assertEquals(44, InventorySlotMapper.playerInventorySlotToStorage(8));
        assertEquals(9, InventorySlotMapper.playerInventorySlotToStorage(9));
        assertEquals(35, InventorySlotMapper.playerInventorySlotToStorage(35));
        assertEquals(7, InventorySlotMapper.playerInventorySlotToStorage(36)); // boots
        assertEquals(6, InventorySlotMapper.playerInventorySlotToStorage(37)); // leggings
        assertEquals(5, InventorySlotMapper.playerInventorySlotToStorage(38)); // chestplate
        assertEquals(4, InventorySlotMapper.playerInventorySlotToStorage(39)); // helmet
        assertEquals(45, InventorySlotMapper.playerInventorySlotToStorage(40)); // offhand
        assertEquals(-1, InventorySlotMapper.playerInventorySlotToStorage(41)); // BODY 1.21.5+
        assertEquals(-1, InventorySlotMapper.playerInventorySlotToStorage(42)); // SADDLE 1.21.5+
        assertEquals(-1, InventorySlotMapper.playerInventorySlotToStorage(-1));
    }

    @Test
    void containerMenuSlotMapperUsesCorrectOffsetForChest() {
        // 3-row chest = 27 container + 36 player = 63 slots
        assertEquals(-1, InventorySlotMapper.containerMenuSlotToPlayerStorage(63, 0));
        assertEquals(-1, InventorySlotMapper.containerMenuSlotToPlayerStorage(63, 26));
        assertEquals(9, InventorySlotMapper.containerMenuSlotToPlayerStorage(63, 27));
        assertEquals(36, InventorySlotMapper.containerMenuSlotToPlayerStorage(63, 54));
        assertEquals(44, InventorySlotMapper.containerMenuSlotToPlayerStorage(63, 62));
        assertEquals(-1, InventorySlotMapper.containerMenuSlotToPlayerStorage(63, 63));
    }

    @Test
    void setPlayerInventoryAndSetSlotMinus2MapCorrectlyAndIgnoreBodyAndSaddle() {
        ItemStack apple = ItemStack.builder().type(ItemTypes.APPLE).amount(4).build();
        ItemStack helmet = ItemStack.builder().type(ItemTypes.DIAMOND_HELMET).amount(1).build();
        ItemStack shield = ItemStack.builder().type(ItemTypes.SHIELD).amount(1).build();
        ItemStack saddle = ItemStack.builder().type(ItemTypes.SADDLE).amount(1).build();

        sendSetPlayerInventory(0, apple);
        sendSetPlayerInventory(39, helmet);
        sendSetPlayerInventory(40, shield);
        assertDoesNotThrow(() -> sendSetPlayerInventory(41, saddle));
        assertDoesNotThrow(() -> sendSetPlayerInventory(42, saddle));

        assertEquals(ItemTypes.APPLE, compensatedInventory.getHeldItem().getType());
        assertEquals(ItemTypes.DIAMOND_HELMET, compensatedInventory.getHelmet().getType());
        assertEquals(ItemTypes.SHIELD, compensatedInventory.getOffHand().getType());

        ItemStack bread = ItemStack.builder().type(ItemTypes.BREAD).amount(2).build();
        sendSetSlot(-2, 0, bread);
        assertDoesNotThrow(() -> sendSetSlot(-2, 41, saddle));
        assertEquals(ItemTypes.BREAD, compensatedInventory.getHeldItem().getType());
    }

    @Test
    void offhandBlockPlaceDoesNotStickSlot45InServerProcessingMap() throws Exception {
        ItemStack stone = ItemStack.builder().type(ItemTypes.STONE).amount(2).build();
        BlockPlace place = mock(BlockPlace.class);
        GrimPlayerFixture.set(place, "hand", InteractionHand.OFF_HAND);
        GrimPlayerFixture.set(place, "itemStack", stone);

        compensatedInventory.markSlotAsResyncing(place);

        Field mapField = CorrectingPlayerInventoryStorage.class.getDeclaredField("serverIsCurrentlyProcessingThesePredictions");
        mapField.setAccessible(true);
        Map<?, ?> serverMap = (Map<?, ?>) mapField.get(compensatedInventory.inventory.getInventoryStorage());
        assertFalse(serverMap.containsKey(Inventory.SLOT_OFFHAND));
    }

    @Test
    void clientClaimedEmptyTracksDropAndClearsOnServerConfirmation() {
        ItemStack apple = ItemStack.builder().type(ItemTypes.APPLE).amount(5).build();
        sendSetPlayerInventory(0, apple);
        assertFalse(compensatedInventory.isClientClaimedEmpty(InteractionHand.MAIN_HAND));

        PacketReceiveEvent dropEvent = mock(PacketReceiveEvent.class);
        when(dropEvent.getPacketType()).thenReturn(PacketType.Play.Client.PLAYER_DIGGING);
        when(dropEvent.getUser()).thenReturn(user);
        doReturn(new WrapperPlayClientPlayerDigging(DiggingAction.DROP_ITEM_STACK, Vector3i.zero(), BlockFace.DOWN, 0))
                .when(dropEvent).getLastUsedWrapper();
        compensatedInventory.onPacketReceive(dropEvent);

        assertTrue(compensatedInventory.getHeldItem().isEmpty());
        assertTrue(compensatedInventory.isClientClaimedEmpty(InteractionHand.MAIN_HAND));

        sendSetSlot(0, 36, ItemStack.EMPTY);
        assertFalse(compensatedInventory.isClientClaimedEmpty(InteractionHand.MAIN_HAND));
    }

    @Test
    void notImplementedMenuDefersFlagMutationToTransactionAndCloseRespectsNeedResend() {
        player.lastTransactionSent.set(20);
        player.lastTransactionReceived.set(10);

        // MenuType 7 = anvil (unsupported menu)
        PacketSendEvent openEvent = mock(PacketSendEvent.class);
        when(openEvent.getPacketType()).thenReturn(PacketType.Play.Server.OPEN_WINDOW);
        when(openEvent.getUser()).thenReturn(user);
        when(openEvent.getServerVersion()).thenReturn(ServerVersion.V_1_21_11);
        doReturn(new WrapperPlayServerOpenWindow(5, 7, Component.empty())).when(openEvent).getLastUsedWrapper();
        compensatedInventory.onPacketSend(openEvent);

        assertTrue(compensatedInventory.isPacketInventoryActive);
        assertFalse(compensatedInventory.needResend);

        player.lastTransactionReceived.set(20);
        player.latencyUtils.handleNettySyncTransaction(20);
        assertInstanceOf(NotImplementedMenu.class, compensatedInventory.menu);
        assertFalse(compensatedInventory.isPacketInventoryActive);
        assertTrue(compensatedInventory.needResend);

        PacketReceiveEvent closeEvent = mock(PacketReceiveEvent.class);
        when(closeEvent.getPacketType()).thenReturn(PacketType.Play.Client.CLOSE_WINDOW);
        compensatedInventory.onPacketReceive(closeEvent);
        assertFalse(compensatedInventory.isPacketInventoryActive);
        assertTrue(compensatedInventory.needResend);

        PacketSendEvent itemsEvent = mock(PacketSendEvent.class);
        when(itemsEvent.getPacketType()).thenReturn(PacketType.Play.Server.WINDOW_ITEMS);
        when(itemsEvent.getUser()).thenReturn(user);
        when(itemsEvent.getServerVersion()).thenReturn(ServerVersion.V_1_21_11);
        List<ItemStack> empty46 = Collections.nCopies(46, ItemStack.EMPTY);
        doReturn(new WrapperPlayServerWindowItems(0, 1, empty46, ItemStack.EMPTY)).when(itemsEvent).getLastUsedWrapper();
        compensatedInventory.onPacketSend(itemsEvent);
        assertTrue(compensatedInventory.isPacketInventoryActive);
        assertFalse(compensatedInventory.needResend);
    }

    private void sendSetPlayerInventory(int slot, ItemStack stack) {
        int tx = player.lastTransactionSent.incrementAndGet();
        PacketSendEvent event = mock(PacketSendEvent.class);
        when(event.getPacketType()).thenReturn(PacketType.Play.Server.SET_PLAYER_INVENTORY);
        when(event.getUser()).thenReturn(user);
        when(event.getServerVersion()).thenReturn(ServerVersion.V_1_21_11);
        doReturn(new WrapperPlayServerSetPlayerInventory(slot, stack)).when(event).getLastUsedWrapper();
        compensatedInventory.onPacketSend(event);
        player.lastTransactionReceived.set(tx);
        player.latencyUtils.handleNettySyncTransaction(tx);
    }

    private void sendSetSlot(int windowId, int slot, ItemStack stack) {
        int tx = player.lastTransactionSent.incrementAndGet();
        PacketSendEvent event = mock(PacketSendEvent.class);
        when(event.getPacketType()).thenReturn(PacketType.Play.Server.SET_SLOT);
        when(event.getUser()).thenReturn(user);
        when(event.getServerVersion()).thenReturn(ServerVersion.V_1_21_11);
        doReturn(new WrapperPlayServerSetSlot(windowId, 1, slot, stack)).when(event).getLastUsedWrapper();
        compensatedInventory.onPacketSend(event);
        player.lastTransactionReceived.set(tx);
        player.latencyUtils.handleNettySyncTransaction(tx);
    }
}
