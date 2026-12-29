package ac.grim.grimac.utils.item;

import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import ac.grim.grimac.utils.latency.CompensatedInventory;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.FoodProperties;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemBlocksAttacks;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemConsumable;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemEquippable;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemInstrument;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.enchantment.type.EnchantmentTypes;
import com.github.retrooper.packetevents.protocol.item.instrument.Instruments;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemBehaviourTest {
    private GrimPlayer player;
    private CompensatedInventory inventory;

    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
        assertNotNull(ac.grim.grimac.utils.latency.CompensatedWorld.blockVersion);
    }

    @BeforeEach
    void setup() throws ReflectiveOperationException {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_11);
        player = GrimPlayerFixture.player();
        player.food = 10;
        player.gamemode = GameMode.SURVIVAL;
        GrimPlayerFixture.set(player, "platformPlayer", mock(PlatformPlayer.class));
        inventory = mock(CompensatedInventory.class);
        GrimPlayerFixture.set(player, "inventory", inventory);
    }

    @AfterEach
    void cleanup() {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
    }

    @Test
    void consumableTruncatesConsumeTicksToInt() {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_5);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_5);

        ItemConsumable zeroTick = mock(ItemConsumable.class);
        when(zeroTick.getConsumeSeconds()).thenReturn(0.04F);
        ItemStack instant = ItemStack.builder().type(ItemTypes.STICK)
                .component(ComponentTypes.CONSUMABLE, zeroTick).build();
        assertFalse(ItemBehaviourRegistry.getItemBehaviour(player, instant.getType())
                .canUse(instant, player.compensatedWorld, player, InteractionHand.MAIN_HAND));

        ItemConsumable oneTick = mock(ItemConsumable.class);
        when(oneTick.getConsumeSeconds()).thenReturn(0.05F);
        ItemStack valid = ItemStack.builder().type(ItemTypes.STICK)
                .component(ComponentTypes.CONSUMABLE, oneTick).build();
        assertTrue(ItemBehaviourRegistry.getItemBehaviour(player, valid.getType())
                .canUse(valid, player.compensatedWorld, player, InteractionHand.MAIN_HAND));
    }

    @Test
    void shieldUsesBlocksAttacksOnlyWhenBothSidesAre1215Plus() {
        ItemStack plainShield = ItemStack.builder().type(ItemTypes.SHIELD).build();
        plainShield.unsetComponent(ComponentTypes.BLOCKS_ATTACKS);
        ItemBlocksAttacks blocksAttacks = mock(ItemBlocksAttacks.class);
        ItemStack blockingShield = ItemStack.builder().type(ItemTypes.SHIELD)
                .component(ComponentTypes.BLOCKS_ATTACKS, blocksAttacks).build();
        ItemEquippable swappable = mock(ItemEquippable.class);
        when(swappable.isSwappable()).thenReturn(true);
        ItemStack swappableShield = ItemStack.builder().type(ItemTypes.SHIELD)
                .component(ComponentTypes.BLOCKS_ATTACKS, blocksAttacks)
                .component(ComponentTypes.EQUIPPABLE, swappable).build();

        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_5);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_5);
        assertFalse(canUse(plainShield));
        assertTrue(canUse(blockingShield));
        assertFalse(canUse(swappableShield));

        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_5);
        assertTrue(canUse(plainShield));

        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_5);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_4);
        assertTrue(canUse(plainShield));
    }

    @Test
    void legacyComponentGatesPreventFallbackAndSupportOminousBottle() {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_20_5);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_2);
        player.food = 20;
        FoodProperties notAlwaysEat = new FoodProperties(4, 2.0F, false);
        ItemStack customGapple = ItemStack.builder().type(ItemTypes.GOLDEN_APPLE)
                .component(ComponentTypes.FOOD, notAlwaysEat).build();
        assertFalse(canUse(customGapple));
        player.food = 19;
        assertTrue(canUse(customGapple));

        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21);
        assertTrue(canUse(ItemStack.builder().type(ItemTypes.OMINOUS_BOTTLE).build()));

        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_2);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_2);
        ItemStack foodWithoutConsumable = ItemStack.builder().type(ItemTypes.GOLDEN_APPLE)
                .component(ComponentTypes.FOOD, notAlwaysEat).build();
        foodWithoutConsumable.unsetComponent(ComponentTypes.CONSUMABLE);
        ItemStack strippedOminous = ItemStack.builder().type(ItemTypes.OMINOUS_BOTTLE).build();
        strippedOminous.unsetComponent(ComponentTypes.CONSUMABLE);
        assertFalse(canUse(foodWithoutConsumable));
        assertFalse(canUse(strippedOminous));
    }

    @Test
    void legacySplashPotionTridentAndGoatHornFollowVersionRules() {
        // 1.8 splash potion bit 0x4000
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_8_8);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_8);
        ItemStack splash = ItemStack.builder().type(ItemTypes.POTION).legacyData(16384).build();
        ItemStack drinkable = ItemStack.builder().type(ItemTypes.POTION).legacyData(8193).build();
        assertFalse(canUse(splash));
        assertTrue(canUse(drinkable));

        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_13);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_13);
        ItemStack trident = ItemStack.builder().type(ItemTypes.TRIDENT).build();
        assertTrue(canUse(trident));
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_12_2);
        assertFalse(canUse(trident));

        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_5);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_5);
        ItemStack emptyHorn = ItemStack.builder().type(ItemTypes.GOAT_HORN).build();
        emptyHorn.unsetComponent(ComponentTypes.INSTRUMENT);
        emptyHorn.unsetComponent(ComponentTypes.ITEM_INSTRUMENT);
        ItemStack validHorn = ItemStack.builder().type(ItemTypes.GOAT_HORN)
                .component(ComponentTypes.ITEM_INSTRUMENT, new ItemInstrument(Instruments.PONDER_GOAT_HORN)).build();
        assertFalse(canUse(emptyHorn));
        assertTrue(canUse(validHorn));

        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_20_4);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_20_3);
        assertFalse(canUse(emptyHorn));
        NBTCompound nbt = new NBTCompound();
        nbt.setTag("instrument", new NBTString("minecraft:ponder_goat_horn"));
        ItemStack nbtHorn = ItemStack.builder().type(ItemTypes.GOAT_HORN).nbt(nbt).build();
        assertTrue(canUse(nbtHorn));
    }

    @Test
    void bowCanUseWorksAcrossLegacyAndModernClients() {
        when(PacketEvents.getAPI().getServerManager().getVersion()).thenReturn(ServerVersion.V_1_21_4);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_8);

        ItemStack bow = ItemStack.builder().type(ItemTypes.BOW).build();
        ItemStack infinityBow = spy(ItemStack.builder().type(ItemTypes.BOW).build());
        doReturn(1).when(infinityBow).getEnchantmentLevel(EnchantmentTypes.INFINITY_ARROWS);

        when(inventory.countArrows()).thenReturn(0);
        assertFalse(canUse(bow));
        assertFalse(canUse(infinityBow));

        when(inventory.countArrows()).thenReturn(1);
        assertFalse(canUse(bow));
        assertTrue(canUse(infinityBow));

        when(inventory.countArrows()).thenReturn(2);
        assertTrue(canUse(bow));

        player.gamemode = GameMode.CREATIVE;
        when(inventory.countArrows()).thenReturn(0);
        assertTrue(canUse(bow));

        player.gamemode = GameMode.SURVIVAL;
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_9);
        when(inventory.countArrows()).thenReturn(1);
        assertFalse(canUse(bow));
        when(inventory.countArrows()).thenReturn(64);
        assertTrue(canUse(bow));
    }

    private boolean canUse(ItemStack item) {
        return ItemBehaviourRegistry.getItemBehaviour(player, item.getType())
                .canUse(item, player.compensatedWorld, player, InteractionHand.MAIN_HAND);
    }
}
