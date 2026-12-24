package ac.grim.grimac.utils.item;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.latency.CompensatedWorld;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.FoodProperties;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemConsumable;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.enchantment.type.EnchantmentTypes;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;

public class LegacyItem extends ItemBehaviour {

    public static final LegacyItem INSTANCE = new LegacyItem();

    @Override
    public boolean canUse(ItemStack item, CompensatedWorld world, GrimPlayer player, InteractionHand hand) {
        final ItemType material = item.getType();
        final ServerVersion serverVersion = PacketEvents.getAPI().getServerManager().getVersion();
        final ClientVersion clientVersion = player.getClientVersion();

        final boolean hasComponents = serverVersion.isNewerThanOrEquals(ServerVersion.V_1_20_5)
                && clientVersion.isNewerThanOrEquals(ClientVersion.V_1_20_5);
        final boolean hasConsumableComponent = serverVersion.isNewerThanOrEquals(ServerVersion.V_1_21_2)
                && clientVersion.isNewerThanOrEquals(ClientVersion.V_1_21_2);

        if (hasConsumableComponent) {
            final ItemConsumable consumable = item.getComponentOr(ComponentTypes.CONSUMABLE, null);
            if (consumable != null) {
                return this.testConsumableComponent(item, world, player, hand, consumable);
            }
        } else if (hasComponents) {
            final FoodProperties foodComponent = item.getComponentOr(ComponentTypes.FOOD, null);
            if (foodComponent != null) {
                return foodComponent.isCanAlwaysEat() || player.food < 20 || player.gamemode == GameMode.CREATIVE;
            }

            // Drinkable items did not have a FOOD component in 1.20.5-1.21.1 before CONSUMABLE arrived in 1.21.2
            if (material == ItemTypes.POTION || material == ItemTypes.MILK_BUCKET) {
                return true;
            }
            if (material == ItemTypes.OMINOUS_BOTTLE
                    && serverVersion.isNewerThanOrEquals(ServerVersion.V_1_21)
                    && clientVersion.isNewerThanOrEquals(ClientVersion.V_1_21)) {
                return true;
            }
        } else if (canUseLegacyEdibleOrDrinkable(item, material, serverVersion, clientVersion, player)) {
            return true;
        }

        if (material == ItemTypes.SHIELD && clientVersion.isNewerThanOrEquals(ClientVersion.V_1_9)) {
            return true;
        }

        final NBTCompound nbt = item.getNBT();
        if (material == ItemTypes.CROSSBOW && nbt != null && nbt.getBoolean("Charged")) {
            return false;
        }

        if (material == ItemTypes.TRIDENT
                && item.getDamageValue() < item.getMaxDamage() - 1
                && clientVersion.isNewerThanOrEquals(ClientVersion.V_1_13)) {
            return item.getEnchantmentLevel(EnchantmentTypes.RIPTIDE) <= 0;
        }

        if (material == ItemTypes.BOW) {
            return canUseLegacyBow(item, clientVersion, player);
        }

        if (material == ItemTypes.CROSSBOW) {
            return false;
        }

        if (material == ItemTypes.SPYGLASS && clientVersion.isNewerThanOrEquals(ClientVersion.V_1_17)) {
            return true;
        }

        if (material == ItemTypes.GOAT_HORN && clientVersion.isNewerThanOrEquals(ClientVersion.V_1_19)) {
            if (serverVersion.isNewerThanOrEquals(ServerVersion.V_1_20_5)) {
                return hasInstrumentComponent(item);
            }
            return nbt != null && nbt.getTagOrNull("instrument") != null;
        }

        // Only 1.8 and below players can block with swords (and 1.21.4+ ViaVersion sword blocking on 1.8 servers)
        if (material.hasAttribute(ItemTypes.ItemAttribute.SWORD)) {
            if (clientVersion.isOlderThanOrEquals(ClientVersion.V_1_8)) {
                return true;
            } else if (serverVersion.isOlderThan(ServerVersion.V_1_9)) {
                return clientVersion.isNewerThanOrEquals(ClientVersion.V_1_21_4);
            }
        }

        return false;
    }

    private static boolean canUseLegacyEdibleOrDrinkable(
            ItemStack item,
            ItemType material,
            ServerVersion serverVersion,
            ClientVersion clientVersion,
            GrimPlayer player
    ) {
        // 1.14 and below players cannot eat in creative, exceptions are potions or milk
        boolean edibleInMode = material.hasAttribute(ItemTypes.ItemAttribute.EDIBLE)
                && (clientVersion.isNewerThanOrEquals(ClientVersion.V_1_15) || player.gamemode != GameMode.CREATIVE);
        if (!edibleInMode && material != ItemTypes.POTION && material != ItemTypes.MILK_BUCKET) {
            return false;
        }

        if (material == ItemTypes.SPLASH_POTION) {
            return false;
        }
        // 1.8 splash potion bit (0x4000)
        if (serverVersion.isOlderThan(ServerVersion.V_1_9) && material == ItemTypes.POTION && (item.getLegacyData() & 0x4000) != 0) {
            return false;
        }

        if (material == ItemTypes.POTION || material == ItemTypes.MILK_BUCKET
                || material == ItemTypes.GOLDEN_APPLE || material == ItemTypes.ENCHANTED_GOLDEN_APPLE
                || material == ItemTypes.HONEY_BOTTLE || material == ItemTypes.SUSPICIOUS_STEW
                || material == ItemTypes.CHORUS_FRUIT) {
            return true;
        }

        return material.hasAttribute(ItemTypes.ItemAttribute.EDIBLE)
                && ((player.platformPlayer != null && player.food < 20) || player.gamemode == GameMode.CREATIVE);
    }

    private static boolean canUseLegacyBow(ItemStack bow, ClientVersion clientVersion, GrimPlayer player) {
        if (clientVersion.isNewerThan(ClientVersion.V_1_8)) {
            return false;
        }
        if (player.gamemode == GameMode.CREATIVE) {
            return true;
        }
        int arrowCount = player.inventory.countArrows();
        if (bow.getEnchantmentLevel(EnchantmentTypes.INFINITY_ARROWS) > 0) {
            return arrowCount >= 1;
        }
        return arrowCount >= 2;
    }
}
