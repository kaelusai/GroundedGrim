package ac.grim.grimac.utils.latency;

import ac.grim.grimac.checks.GrimProcessor;
import ac.grim.grimac.checks.type.PacketReceiveListener;
import ac.grim.grimac.checks.type.PacketSendListener;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.anticheat.update.BlockPlace;
import ac.grim.grimac.utils.inventory.EquipmentType;
import ac.grim.grimac.utils.inventory.Inventory;
import ac.grim.grimac.utils.inventory.InventorySlotMapper;
import ac.grim.grimac.utils.inventory.inventory.AbstractContainerMenu;
import ac.grim.grimac.utils.inventory.inventory.MenuType;
import ac.grim.grimac.utils.inventory.inventory.NotImplementedMenu;
import ac.grim.grimac.utils.lists.CorrectingPlayerInventoryStorage;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenHorseWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import lombok.Getter;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

// Updated to support modern 1.17 protocol
public class CompensatedInventory extends GrimProcessor implements PacketReceiveListener, PacketSendListener {
    private static final int PLAYER_INVENTORY_CASE = -1;
    private static final int UNSUPPORTED_INVENTORY_CASE = -2;
    // "Temporarily" public for debugging
    public final Inventory inventory;
    // "Temporarily" public for debugging
    public AbstractContainerMenu menu;
    // Not all inventories are supported due to complexity and version differences
    public volatile boolean isPacketInventoryActive = true;
    public volatile boolean needResend = false;
    public int stateID = 0; // Don't mess up the last sent state ID by changing it
    public int openWindowID = 0;
    // Special values:
    // Player inventory is -1
    // Unsupported inventory is -2
    private int packetSendingInventorySize = PLAYER_INVENTORY_CASE;

    // The item held at the start of the current client tick (processed at the end of the previous tick)
    // also updated before slot changes to account for the delay when using hotbar keybinds
    // Currently only used by 1.21.11+ players to handle attribute swapping items with the ATTACK_RANGE Component
    @Getter
    private ItemStack startOfTickStack = ItemStack.EMPTY;

    public CompensatedInventory(GrimPlayer player) {
        super(player);

        CorrectingPlayerInventoryStorage storage = new CorrectingPlayerInventoryStorage(player, 46);
        inventory = new Inventory(player, storage);

        menu = inventory;
    }

    // Meant for 1.17+ clients who send changed slots, making the server not send the entire inventory
    void markPlayerSlotAsChanged(int clicked) {
        // Player inventory
        if (openWindowID == 0) {
            int storageSlot = InventorySlotMapper.playerMenuSlotToStorage(inventory, clicked);
            if (storageSlot >= 0) {
                inventory.getInventoryStorage().handleClientClaimedSlotSet(storageSlot);
            }
            return;
        }

        // We don't know size of the inventory, so we can't do anything
        // We will resync later.
        if (menu instanceof NotImplementedMenu) return;

        int playerInvSlotClicked = InventorySlotMapper.containerMenuSlotToPlayerStorage(menu.getSlots().size(), clicked);
        if (playerInvSlotClicked >= 0) {
            inventory.getInventoryStorage().handleClientClaimedSlotSet(playerInvSlotClicked);
        }
    }

    public ItemStack getItemInHand(InteractionHand hand) {
        return hand == InteractionHand.MAIN_HAND ? getHeldItem() : getOffHand();
    }

    public boolean isClientClaimedEmpty(InteractionHand hand) {
        int storageSlot = hand == InteractionHand.OFF_HAND
                ? Inventory.SLOT_OFFHAND
                : Inventory.HOTBAR_OFFSET + player.packetStateData.lastSlotSelected;
        return inventory.getInventoryStorage().isClientClaimedEmpty(storageSlot);
    }

    public boolean isServerChangeInFlight(InteractionHand hand) {
        int storageSlot = hand == InteractionHand.OFF_HAND
                ? Inventory.SLOT_OFFHAND
                : Inventory.HOTBAR_OFFSET + player.packetStateData.lastSlotSelected;
        return inventory.getInventoryStorage().isServerChangeInFlight(storageSlot);
    }

    public void applyHeldItemChange(int slot) {
        if (slot > 8 || slot < 0) return;
        this.startOfTickStack = getHeldItem();
        inventory.setSelected(slot);
    }

    public int countArrows() {
        if (isPacketInventoryActive || player.platformPlayer == null) {
            return inventory.countArrows();
        }
        int total = 0;
        for (ItemStack stack : player.platformPlayer.getInventory().getContents()) {
            if (stack != null && !stack.isEmpty() && Inventory.isArrowType(stack.getType())) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    /**
     * Marks that the server has updated a slot by the specified ID in the specified inventory ID.
     * @param clicked the updated slot
     * @param windowID the inventory ID
     */
    private void markServerForChangingSlot(int clicked, int windowID) {
        // Unsupported inventory
        if (packetSendingInventorySize == UNSUPPORTED_INVENTORY_CASE) return;
        // Player inventory
        if (packetSendingInventorySize == PLAYER_INVENTORY_CASE || windowID == 0) {
            // Result slot isn't included in storage, we must ignore it
            int storageSlot = InventorySlotMapper.playerMenuSlotToStorage(inventory, clicked);
            if (storageSlot >= 0) {
                inventory.getInventoryStorage().handleServerCorrectSlot(storageSlot);
            }
            return;
        }
        int playerInvSlotClicked = InventorySlotMapper.containerMenuSlotToPlayerStorage(packetSendingInventorySize, clicked);
        if (playerInvSlotClicked >= 0) {
            inventory.getInventoryStorage().handleServerCorrectSlot(playerInvSlotClicked);
        }
    }

    public ItemStack getHeldItem() {
        ItemStack item = isPacketInventoryActive || player.platformPlayer == null ? inventory.getHeldItem() :
                player.platformPlayer.getInventory().getItemInHand();
        return item == null ? ItemStack.EMPTY : item;
    }

    public ItemStack getOffHand() {
        if (PacketEvents.getAPI().getServerManager().getVersion().isOlderThan(ServerVersion.V_1_9))
            return ItemStack.EMPTY;
        ItemStack item = isPacketInventoryActive || player.platformPlayer == null ? inventory.getOffhand() :
                player.platformPlayer.getInventory().getItemInOffHand();
        return item == null ? ItemStack.EMPTY : item;
    }

    public ItemStack getHelmet() {
        ItemStack item = isPacketInventoryActive || player.platformPlayer == null ? inventory.getHelmet() :
                player.platformPlayer.getInventory().getHelmet();
        return item == null ? ItemStack.EMPTY : item;
    }

    public ItemStack getChestplate() {
        ItemStack item = isPacketInventoryActive || player.platformPlayer == null ? inventory.getChestplate() :
                player.platformPlayer.getInventory().getChestplate();
        return item == null ? ItemStack.EMPTY : item;
    }

    public ItemStack getLeggings() {
        ItemStack item = isPacketInventoryActive || player.platformPlayer == null ? inventory.getLeggings() :
                player.platformPlayer.getInventory().getLeggings();
        return item == null ? ItemStack.EMPTY : item;
    }

    public ItemStack getBoots() {
        ItemStack item = isPacketInventoryActive || player.platformPlayer == null ? inventory.getBoots() :
                player.platformPlayer.getInventory().getBoots();
        return item == null ? ItemStack.EMPTY : item;
    }

    ItemStack getByEquipmentType(EquipmentType type) {
        return switch (type) {
            case HEAD -> getHelmet();
            case CHEST -> getChestplate();
            case LEGS -> getLeggings();
            case FEET -> getBoots();
            case OFFHAND -> getOffHand();
            case MAINHAND -> getHeldItem();
        };
    }

    public boolean hasItemType(ItemType type) {
        if (isPacketInventoryActive || player.platformPlayer == null)
            return inventory.hasItemType(type);

        // Fall back to platform inventories
        for (ItemStack itemStack : player.platformPlayer.getInventory().getContents()) {
            if (itemStack != null && itemStack.getType() == type) return true;
        }
        return false;
    }

    @Override
    public void onPacketReceive(final PacketReceiveEvent event) {
        if (event.getPacketType() == PacketType.Play.Client.USE_ITEM) {
            CompensatedInventoryReceiveHandler.handleUseItemArmorSwap(this, player, event);
        } else if (event.getPacketType() == PacketType.Play.Client.PLAYER_DIGGING) {
            CompensatedInventoryReceiveHandler.handlePlayerDiggingDrop(this, player, event);
        } else if (event.getPacketType() == PacketType.Play.Client.CREATIVE_INVENTORY_ACTION) {
            CompensatedInventoryReceiveHandler.handleCreativeInventoryAction(this, player, event);
        } else if (event.getPacketType() == PacketType.Play.Client.CLICK_WINDOW && !event.isCancelled()) {
            CompensatedInventoryReceiveHandler.handleClickWindow(this, player, event);
        } else if (event.getPacketType() == PacketType.Play.Client.CLOSE_WINDOW) {
            this.closeActiveInventory();
        } else if (isTickPacket(event.getPacketType())) {
            this.startOfTickStack = getHeldItem();
        }
    }

    public void markSlotAsResyncing(BlockPlace place) {
        // Update held item tracking
        if (place.hand == InteractionHand.MAIN_HAND) {
            inventory.getInventoryStorage().handleClientClaimedSlotSet(Inventory.HOTBAR_OFFSET + player.packetStateData.lastSlotSelected);
        } else {
            inventory.getInventoryStorage().handleClientClaimedSlotSet(Inventory.SLOT_OFFHAND);
        }
    }

    public void onBlockPlace(BlockPlace place) {
        if (player.gamemode != GameMode.CREATIVE && place.itemStack.getType() != ItemTypes.POWDER_SNOW_BUCKET) {
            markSlotAsResyncing(place);
            place.itemStack.setAmount(place.itemStack.getAmount() - 1);
        }
    }

    @Override
    public void onPacketSend(final PacketSendEvent event) {
        // Not 1:1 MCP, based on Wiki.VG to be simpler as we need less logic...
        // For example, we don't need permanent storage, only storing data until the client closes the window
        // We also don't need a lot of server-sided only logic
        if (event.getPacketType() == PacketType.Play.Server.OPEN_WINDOW) {
            WrapperPlayServerOpenWindow open = new WrapperPlayServerOpenWindow(event);

            MenuType menuType = MenuType.getMenuType(open.getType());

            AbstractContainerMenu newMenu;
            if (PacketEvents.getAPI().getServerManager().getVersion().isNewerThanOrEquals(ServerVersion.V_1_14)) {
                newMenu = MenuType.getMenuFromID(player, inventory, menuType);
            } else {
                newMenu = MenuType.getMenuFromString(player, inventory, open.getLegacyType(), open.getLegacySlots(), open.getHorseId());
            }

            packetSendingInventorySize = newMenu instanceof NotImplementedMenu ? UNSUPPORTED_INVENTORY_CASE : newMenu.getSlots().size();

            // There doesn't seem to be a check against using 0 as the window ID - let's consider that an invalid packet
            // It will probably mess up a TON of logic both client and server sided, so don't do that!
            player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> {
                openWindowID = open.getContainerId();
                menu = newMenu;
                isPacketInventoryActive = !(newMenu instanceof NotImplementedMenu);
                needResend = newMenu instanceof NotImplementedMenu;
            });
        }

        // I'm not implementing this lol
        if (event.getPacketType() == PacketType.Play.Server.OPEN_HORSE_WINDOW) {
            WrapperPlayServerOpenHorseWindow open = new WrapperPlayServerOpenHorseWindow(event);

            packetSendingInventorySize = UNSUPPORTED_INVENTORY_CASE;
            player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> {
                isPacketInventoryActive = false;
                needResend = true;
                openWindowID = open.getWindowId();
            });
        }

        // 1:1 MCP
        if (event.getPacketType() == PacketType.Play.Server.CLOSE_WINDOW) {
            packetSendingInventorySize = PLAYER_INVENTORY_CASE;

            // Disregard provided window ID, client doesn't care...
            // We need to do this because the client doesn't send a packet when closing the window
            player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), this::closeActiveInventory);
        }

        // Should be 1:1 MCP
        if (event.getPacketType() == PacketType.Play.Server.WINDOW_ITEMS) {
            WrapperPlayServerWindowItems items = new WrapperPlayServerWindowItems(event);
            stateID = items.getStateId();

            List<ItemStack> slots = items.getItems();
            for (int i = 0; i < slots.size(); i++) {
                markServerForChangingSlot(i, items.getWindowId());
            }

            final int cachedPacketInvSize = packetSendingInventorySize;
            final AtomicBoolean updatedValue = new AtomicBoolean();
            player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> {
                // Never true when the inventory is unsupported.
                // Vanilla ALWAYS sends the entire inventory to resync, this is a valid thing to check
                // 01/07/2025: Somehow, the server sends a window id 0 update when the player is not in their inventory?
                // I guess just revert isPacketInventoryActive if the player has a NotImplementedMenu open?
                // Regardless, the client does accept this packet and updates its inventory, so we must do the same.
                boolean forceUpdate = slots.size() == cachedPacketInvSize || items.getWindowId() == 0;
                if (!isPacketInventoryActive && forceUpdate) {
                    isPacketInventoryActive = true;
                    updatedValue.set(true);
                    if (menu.equals(inventory)) {
                        needResend = false;
                    }
                }
            });

            if (items.getWindowId() == 0) { // Player inventory
                player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> {
                    if (!isPacketInventoryActive) return;
                    // Mods can add slots to the player's own inventory, Trinkets does. Theirs come after the vanilla
                    // ones, and SET_SLOT already leaves them alone
                    int trackedSlots = Math.min(slots.size(), inventory.getSlots().size());
                    for (int i = 0; i < trackedSlots; i++) {
                        inventory.getSlot(i).set(slots.get(i));
                    }
                    if (items.getCarriedItem().isPresent()) {
                        inventory.setCarried(items.getCarriedItem().get());
                    }
                });
            } else {
                player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> {
                    if (!isPacketInventoryActive) return;
                    if (items.getWindowId() == openWindowID) {
                        for (int i = 0; i < slots.size(); i++) {
                            menu.getSlot(i).set(slots.get(i));
                        }
                    }
                    if (items.getCarriedItem().isPresent()) {
                        inventory.setCarried(items.getCarriedItem().get());
                    }
                });
            }

            player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> {
                // The server sent a packet for the player's inventory when they had another inventory open - revert.
                if (updatedValue.get() && !menu.equals(inventory)) {
                    isPacketInventoryActive = false;
                }
            });
        }

        // This packet replaces SET_SLOT for player inventory for 1.21.2+
        if (event.getPacketType() == PacketType.Play.Server.SET_PLAYER_INVENTORY) {
            WrapperPlayServerSetPlayerInventory slot = new WrapperPlayServerSetPlayerInventory(event);
            final int storageSlot = InventorySlotMapper.playerInventorySlotToStorage(slot.getSlot());
            if (storageSlot >= 0) {
                final ItemStack item = slot.getStack();
                inventory.getInventoryStorage().handleServerCorrectSlot(storageSlot);

                player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> {
                    if (!isPacketInventoryActive) return;
                    inventory.getInventoryStorage().setItem(storageSlot, item);
                });
            }
        }

        // Also 1:1 MCP
        if (event.getPacketType() == PacketType.Play.Server.SET_SLOT) {
            // Only edit hotbar (36 to 44) if window ID is 0
            // Set cursor by putting -1 as window ID and as slot
            // Window ID -2 means any slot can be used
            WrapperPlayServerSetSlot slot = new WrapperPlayServerSetSlot(event);
            final int slotID = slot.getSlot();
            final int inventoryID = slot.getWindowId();
            final ItemStack item = slot.getItem();

            if (inventoryID == -2) { // Direct inventory change
                int storageSlot = InventorySlotMapper.playerInventorySlotToStorage(slotID);
                if (storageSlot >= 0) {
                    inventory.getInventoryStorage().handleServerCorrectSlot(storageSlot);
                }
            } else if (inventoryID == 0) { // Inventory change through window ID, no crafting result
                int storageSlot = InventorySlotMapper.playerMenuSlotToStorage(inventory, slotID);
                if (storageSlot >= 0) {
                    inventory.getInventoryStorage().handleServerCorrectSlot(storageSlot);
                }
            } else {
                markServerForChangingSlot(slotID, inventoryID);
            }

            stateID = slot.getStateId();

            player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> {
                if (!isPacketInventoryActive) return;
                if (inventoryID == -1) { // Carried item
                    inventory.setCarried(item);
                } else if (inventoryID == -2) { // Direct inventory change (only applied if valid slot)
                    int storageSlot = InventorySlotMapper.playerInventorySlotToStorage(slotID);
                    if (storageSlot >= 0 && storageSlot < inventory.getInventoryStorage().getSize()) {
                        inventory.getInventoryStorage().setItem(storageSlot, item);
                    }
                } else if (inventoryID == 0) { // Player inventory
                    // This packet can only be used to edit the hotbar and offhand of the player's inventory if
                    // window ID is set to 0 (slots 36 through 45) if the player is in creative, with their inventory open,
                    // and not in their survival inventory tab. Otherwise, when window ID is 0, it can edit any slot in the player's inventory.
                    if (slotID >= 0 && slotID <= 45) {
                        inventory.getSlot(slotID).set(item);
                    }
                } else if (inventoryID == openWindowID) { // Opened inventory (if not valid, client crashes)
                    menu.getSlot(slotID).set(item);
                }
            });
        }
    }

    /**
     * Closes the player's currently open inventory on the client by resetting to the player's inventory.
     */
    private void closeActiveInventory() {
        if (!needResend) {
            isPacketInventoryActive = true;
        }
        openWindowID = 0;
        menu = inventory;
        menu.setCarried(ItemStack.EMPTY); // Reset carried item
    }
}
