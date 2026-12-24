package ac.grim.grimac.utils.latency;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.inventory.EquipmentType;
import ac.grim.grimac.utils.inventory.Inventory;
import ac.grim.grimac.utils.inventory.inventory.NotImplementedMenu;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientClickWindow;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCreativeInventoryAction;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem;

import java.util.Map;
import java.util.Optional;

final class CompensatedInventoryReceiveHandler {
    private CompensatedInventoryReceiveHandler() {
    }

    static void handleUseItemArmorSwap(CompensatedInventory comp, GrimPlayer player, PacketReceiveEvent event) {
        WrapperPlayClientUseItem item = new WrapperPlayClientUseItem(event);
        ItemStack use = item.getHand() == InteractionHand.MAIN_HAND ? comp.getHeldItem() : comp.getOffHand();
        EquipmentType equipmentType = EquipmentType.getEquipmentSlotForItem(use);
        if (equipmentType == null) return;

        int slot;
        switch (equipmentType) {
            case HEAD -> slot = Inventory.SLOT_HELMET;
            case CHEST -> slot = Inventory.SLOT_CHESTPLATE;
            case LEGS -> slot = Inventory.SLOT_LEGGINGS;
            case FEET -> slot = Inventory.SLOT_BOOTS;
            default -> {
                return;
            }
        }

        ItemStack currentEquippedItem = comp.getByEquipmentType(equipmentType);
        // Only 1.19.4+ clients support swapping with non-empty items
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_19_4) && !currentEquippedItem.isEmpty()) {
            return;
        }

        int swapItemSlot = item.getHand() == InteractionHand.MAIN_HAND
                ? comp.inventory.getSelected() + Inventory.HOTBAR_OFFSET
                : Inventory.SLOT_OFFHAND;

        comp.inventory.getInventoryStorage().handleClientClaimedSlotSet(swapItemSlot);
        comp.inventory.getInventoryStorage().setItem(swapItemSlot, currentEquippedItem);

        comp.inventory.getInventoryStorage().handleClientClaimedSlotSet(slot);
        comp.inventory.getInventoryStorage().setItem(slot, use);
    }

    static void handlePlayerDiggingDrop(CompensatedInventory comp, GrimPlayer player, PacketReceiveEvent event) {
        // 1.8 clients don't predict dropping items
        if (player.getClientVersion().isOlderThanOrEquals(ClientVersion.V_1_8)) return;

        WrapperPlayClientPlayerDigging dig = new WrapperPlayClientPlayerDigging(event);
        if (dig.getAction() == DiggingAction.DROP_ITEM) {
            ItemStack heldItem = comp.getHeldItem();
            if (heldItem != null) {
                heldItem.setAmount(heldItem.getAmount() - 1);
                if (heldItem.getAmount() <= 0) {
                    heldItem = null;
                }
            }
            int heldStorageSlot = Inventory.HOTBAR_OFFSET + player.packetStateData.lastSlotSelected;
            comp.inventory.setHeldItem(heldItem);
            comp.inventory.getInventoryStorage().handleClientClaimedSlotSet(heldStorageSlot);
            if (heldItem == null || heldItem.isEmpty()) {
                comp.inventory.getInventoryStorage().handleClientClaimedEmpty(heldStorageSlot);
            }
        } else if (dig.getAction() == DiggingAction.DROP_ITEM_STACK) {
            int heldStorageSlot = Inventory.HOTBAR_OFFSET + player.packetStateData.lastSlotSelected;
            comp.inventory.setHeldItem(null);
            comp.inventory.getInventoryStorage().handleClientClaimedSlotSet(heldStorageSlot);
            comp.inventory.getInventoryStorage().handleClientClaimedEmpty(heldStorageSlot);
        }
    }

    static void handleCreativeInventoryAction(CompensatedInventory comp, GrimPlayer player, PacketReceiveEvent event) {
        WrapperPlayClientCreativeInventoryAction action = new WrapperPlayClientCreativeInventoryAction(event);
        if (player.gamemode != GameMode.CREATIVE) return;

        boolean valid = action.getSlot() >= 1 &&
                (PacketEvents.getAPI().getServerManager().getVersion().isNewerThan(ServerVersion.V_1_8)
                        ? action.getSlot() <= 45 : action.getSlot() < 45);
        if (valid) {
            comp.inventory.getSlot(action.getSlot()).set(action.getItemStack());
            comp.inventory.getInventoryStorage().handleClientClaimedSlotSet(
                    comp.inventory.getSlot(action.getSlot()).inventoryStorageSlot);
        }
    }

    static void handleClickWindow(CompensatedInventory comp, GrimPlayer player, PacketReceiveEvent event) {
        WrapperPlayClientClickWindow click = new WrapperPlayClientClickWindow(event);
        if (click.getWindowId() != comp.openWindowID || comp.menu instanceof NotImplementedMenu) {
            return;
        }

        Optional<Map<Integer, ItemStack>> slots = click.getSlots();
        slots.ifPresent(map -> map.keySet().forEach(comp::markPlayerSlotAsChanged));

        int button = click.getButton();
        int slot = click.getSlot();
        WrapperPlayClientClickWindow.WindowClickType clickType = click.getWindowClickType();

        int heldStorageSlot = Inventory.HOTBAR_OFFSET + player.packetStateData.lastSlotSelected;
        boolean hadHeld = !comp.inventory.getInventoryStorage().getItem(heldStorageSlot).isEmpty();
        boolean hadOffhand = !comp.inventory.getInventoryStorage().getItem(Inventory.SLOT_OFFHAND).isEmpty();

        if (slot == -1 || slot == -999 || slot < comp.menu.getSlots().size()) {
            comp.menu.doClick(button, slot, clickType);
        }

        if (hadHeld && comp.inventory.getInventoryStorage().getItem(heldStorageSlot).isEmpty()) {
            comp.inventory.getInventoryStorage().handleClientClaimedEmpty(heldStorageSlot);
        }
        if (hadOffhand && comp.inventory.getInventoryStorage().getItem(Inventory.SLOT_OFFHAND).isEmpty()) {
            comp.inventory.getInventoryStorage().handleClientClaimedEmpty(Inventory.SLOT_OFFHAND);
        }
    }
}
