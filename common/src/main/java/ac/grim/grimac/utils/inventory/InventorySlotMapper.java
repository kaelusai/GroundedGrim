package ac.grim.grimac.utils.inventory;

public final class InventorySlotMapper {
    private static final int PLAYER_MAIN_INV_SIZE = 36;

    private InventorySlotMapper() {
    }

    /**
     * Maps a PlayerInventory protocol slot (SET_PLAYER_INVENTORY / SET_SLOT window -2)
     * to a Grim storage slot index, or -1 if out of bounds / unsupported (e.g. 1.21.5+ BODY/SADDLE >= 41).
     */
    public static int playerInventorySlotToStorage(int protocolSlot) {
        if (protocolSlot >= 0 && protocolSlot <= 8) {
            return protocolSlot + Inventory.HOTBAR_OFFSET;
        }
        if (protocolSlot >= 9 && protocolSlot <= 35) {
            return protocolSlot;
        }
        if (protocolSlot >= 36 && protocolSlot <= 39) {
            // protocol 36..39 (boots..helmet) maps to storage 7..4
            return (Inventory.SLOT_BOOTS - (protocolSlot - 36));
        }
        if (protocolSlot == 40) {
            return Inventory.SLOT_OFFHAND;
        }
        return -1;
    }

    /**
     * Maps a player inventory menu slot (window 0, 0..45) to its underlying storage slot,
     * ignoring the crafting result slot (0) and out-of-range indices.
     */
    public static int playerMenuSlotToStorage(Inventory inventory, int menuSlot) {
        if (menuSlot <= 0 || menuSlot >= inventory.getSlots().size()) {
            return -1;
        }
        return inventory.getSlot(menuSlot).inventoryStorageSlot;
    }

    /**
     * Maps a slot index from a non-player container menu (whose last 36 slots are player slots 9..44)
     * to a Grim storage slot index, or -1 if the slot belongs to the container itself.
     */
    public static int containerMenuSlotToPlayerStorage(int totalMenuSlots, int menuSlot) {
        if (totalMenuSlots < PLAYER_MAIN_INV_SIZE) {
            return -1;
        }
        int nonPlayerInvSize = totalMenuSlots - PLAYER_MAIN_INV_SIZE;
        if (menuSlot < nonPlayerInvSize || menuSlot >= totalMenuSlots) {
            return -1;
        }
        return menuSlot - nonPlayerInvSize + Inventory.ITEMS_START;
    }
}
