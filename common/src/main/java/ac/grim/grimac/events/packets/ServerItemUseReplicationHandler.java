package ac.grim.grimac.events.packets;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.inventory.Inventory;
import ac.grim.grimac.utils.inventory.InventorySlotMapper;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

final class ServerItemUseReplicationHandler {
    private ServerItemUseReplicationHandler() {
    }

    private static boolean serverHasOffhand() {
        return PacketEvents.getAPI().getServerManager().getVersion().isNewerThanOrEquals(ServerVersion.V_1_9);
    }

    static void handleFinishItemUseStatus(GrimPlayer player, PacketSendEvent event) {
        player.sendTransaction();
        final int markedTransaction = player.lastTransactionSent.get();
        player.packetStateData.nextMetaUseSeq();
        player.packetStateData.nextClientUseSeq();

        Runnable task = () -> {
            if (player.packetStateData.slowedByUsingItemTransaction < markedTransaction) {
                player.packetStateData.setSlowedByUsingItem(false);
            }
        };

        player.latencyUtils.addRealTimeTask(markedTransaction, task);
        player.latencyUtils.addRealTimeTask(markedTransaction + 1, task);
        event.getTasksAfterSend().add(player::sendTransaction);
    }

    static void handleSetSlot(GrimPlayer player, PacketSendEvent event, WrapperPlayServerSetSlot slot) {
        int windowId = slot.getWindowId();
        int storageSlot;
        if (windowId == 0) {
            storageSlot = slot.getSlot();
        } else if (windowId == -2) {
            storageSlot = InventorySlotMapper.playerInventorySlotToStorage(slot.getSlot());
        } else {
            return;
        }
        handleActiveHandSlotUpdate(player, event, storageSlot, slot.getItem());
    }

    static void handleSetPlayerInventory(GrimPlayer player, PacketSendEvent event, WrapperPlayServerSetPlayerInventory slot) {
        int storageSlot = InventorySlotMapper.playerInventorySlotToStorage(slot.getSlot());
        handleActiveHandSlotUpdate(player, event, storageSlot, slot.getStack());
    }

    private static void handleActiveHandSlotUpdate(GrimPlayer player, PacketSendEvent event, int storageSlot, ItemStack newItem) {
        if (storageSlot < 0) return;

        int selectedSlot = player.packetStateData.lastSlotSelected;
        boolean isOffhandSlot = storageSlot == Inventory.SLOT_OFFHAND;
        boolean isMainhandSlot = storageSlot == Inventory.HOTBAR_OFFSET + selectedSlot;
        if (!isOffhandSlot && !isMainhandSlot) return;

        boolean legacyClient = player.getClientVersion().isOlderThanOrEquals(ClientVersion.V_1_8);
        if (isOffhandSlot && (legacyClient || !serverHasOffhand())) return;

        ItemType newType = newItem != null ? newItem.getType() : ItemTypes.AIR;
        boolean typeMayHaveChanged;
        if (isOffhandSlot) {
            typeMayHaveChanged = player.packetStateData.lastSentOffHandType != newType;
            player.packetStateData.lastSentOffHandType = newType;
        } else {
            typeMayHaveChanged = player.packetStateData.lastSentMainHandSlot != selectedSlot
                    || player.packetStateData.lastSentMainHandType != newType;
            player.packetStateData.lastSentMainHandSlot = selectedSlot;
            player.packetStateData.lastSentMainHandType = newType;
        }

        // Avoid spamming transactions for RPG lore/NBT updates when neither using an item nor changing ItemType
        if (!player.packetStateData.isSlowedByUsingItem() && !typeMayHaveChanged) {
            return;
        }

        player.sendTransaction();
        final int markedTransaction = player.lastTransactionSent.get();

        if (legacyClient) {
            scheduleLegacySlotReset(player, storageSlot, markedTransaction);
        } else {
            InteractionHand hand = isOffhandSlot ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
            scheduleModernSlotReset(player, storageSlot, hand, newType, markedTransaction);
        }

        event.getTasksAfterSend().add(player::sendTransaction);
    }

    private static void scheduleLegacySlotReset(GrimPlayer player, int storageSlot, int markedTransaction) {
        player.latencyUtils.addRealTimeTask(markedTransaction, () -> {
            if (storageSlot == Inventory.HOTBAR_OFFSET + player.packetStateData.lastSlotSelected
                    && player.packetStateData.slowedByUsingItemTransaction < markedTransaction) {
                boolean wasUsing = player.packetStateData.isSlowedByUsingItem();
                player.packetStateData.setSlowedByUsingItem(false);
                if (wasUsing && player.isResetItemUsageOnItemUpdate()) {
                    ItemUseStateHelper.scheduleResetItemUsageIfUsing(player);
                }
            }
        });

        player.latencyUtils.addRealTimeTask(markedTransaction + 1, () -> {
            if (storageSlot == Inventory.HOTBAR_OFFSET + player.packetStateData.lastSlotSelected
                    && player.packetStateData.slowedByUsingItemTransaction < markedTransaction) {
                player.packetStateData.setSlowedByUsingItem(false);
            }
        });
    }

    private static void scheduleModernSlotReset(
            GrimPlayer player,
            int storageSlot,
            InteractionHand hand,
            ItemType newType,
            int markedTransaction
    ) {
        AtomicBoolean typeChanged = new AtomicBoolean(false);

        player.latencyUtils.addRealTimeTask(markedTransaction, () -> {
            boolean matchesHand = hand == InteractionHand.OFF_HAND
                    || storageSlot == Inventory.HOTBAR_OFFSET + player.packetStateData.lastSlotSelected;
            if (!matchesHand) return;

            ItemStack current = hand == InteractionHand.OFF_HAND
                    ? player.inventory.getOffHand()
                    : player.inventory.getHeldItem();
            if (!current.is(newType)) {
                typeChanged.set(true);
                if (hand == player.packetStateData.getItemInUseHand()
                        && player.packetStateData.slowedByUsingItemTransaction < markedTransaction) {
                    player.packetStateData.setSlowedByUsingItem(false);
                }
                if (player.isResetItemUsageOnItemUpdate()) {
                    ItemUseStateHelper.scheduleResetItemUsageIfItemChanged(player, hand, newType);
                }
            }
        });

        // Inventory is already updated by T_post, so rely on T_pre's typeChanged check instead of resetting item usage again.
        player.latencyUtils.addRealTimeTask(markedTransaction + 1, () -> {
            if (typeChanged.get()
                    && hand == player.packetStateData.getItemInUseHand()
                    && player.packetStateData.slowedByUsingItemTransaction < markedTransaction) {
                player.packetStateData.setSlowedByUsingItem(false);
            }
        });
    }

    static void handleWindowItems(GrimPlayer player, PacketSendEvent event, WrapperPlayServerWindowItems items) {
        if (items.getWindowId() != 0) return;

        player.sendTransaction();
        final int markedTransaction = player.lastTransactionSent.get();
        final List<ItemStack> slotItems = items.getItems();

        if (player.getClientVersion().isOlderThanOrEquals(ClientVersion.V_1_8)) {
            player.latencyUtils.addRealTimeTask(markedTransaction, () -> {
                if (player.packetStateData.slowedByUsingItemTransaction < markedTransaction) {
                    boolean wasUsing = player.packetStateData.isSlowedByUsingItem();
                    player.packetStateData.setSlowedByUsingItem(false);
                    if (wasUsing && player.isResetItemUsageOnItemUpdate()) {
                        ItemUseStateHelper.scheduleResetItemUsageIfUsing(player);
                    }
                }
            });
            player.latencyUtils.addRealTimeTask(markedTransaction + 1, () -> {
                if (player.packetStateData.slowedByUsingItemTransaction < markedTransaction) {
                    player.packetStateData.setSlowedByUsingItem(false);
                }
            });
        } else {
            scheduleModernWindowItemsReset(player, slotItems, markedTransaction);
        }

        event.getTasksAfterSend().add(player::sendTransaction);
    }

    private static void scheduleModernWindowItemsReset(GrimPlayer player, List<ItemStack> slotItems, int markedTransaction) {
        AtomicBoolean offhandChanged = new AtomicBoolean(false);
        AtomicBoolean mainhandChanged = new AtomicBoolean(false);

        player.latencyUtils.addRealTimeTask(markedTransaction, () -> {
            if (slotItems.size() > Inventory.SLOT_OFFHAND) {
                ItemStack newOffhand = slotItems.get(Inventory.SLOT_OFFHAND);
                ItemType newType = newOffhand != null ? newOffhand.getType() : ItemTypes.AIR;
                if (!player.inventory.getOffHand().is(newType)) {
                    offhandChanged.set(true);
                    if (player.packetStateData.getItemInUseHand() == InteractionHand.OFF_HAND
                            && player.packetStateData.slowedByUsingItemTransaction < markedTransaction) {
                        player.packetStateData.setSlowedByUsingItem(false);
                    }
                    if (player.isResetItemUsageOnItemUpdate()) {
                        ItemUseStateHelper.scheduleResetItemUsageIfItemChanged(player, InteractionHand.OFF_HAND, newType);
                    }
                }
            }

            int heldMenuSlot = player.packetStateData.lastSlotSelected + Inventory.HOTBAR_OFFSET;
            if (heldMenuSlot >= 0 && heldMenuSlot < slotItems.size()) {
                ItemStack newHeld = slotItems.get(heldMenuSlot);
                ItemType newType = newHeld != null ? newHeld.getType() : ItemTypes.AIR;
                if (!player.inventory.getHeldItem().is(newType)) {
                    mainhandChanged.set(true);
                    if (player.packetStateData.getItemInUseHand() == InteractionHand.MAIN_HAND
                            && player.packetStateData.slowedByUsingItemTransaction < markedTransaction) {
                        player.packetStateData.setSlowedByUsingItem(false);
                    }
                    if (player.isResetItemUsageOnItemUpdate()) {
                        ItemUseStateHelper.scheduleResetItemUsageIfItemChanged(player, InteractionHand.MAIN_HAND, newType);
                    }
                }
            }
        });

        player.latencyUtils.addRealTimeTask(markedTransaction + 1, () -> {
            if (player.packetStateData.slowedByUsingItemTransaction >= markedTransaction) return;

            if (offhandChanged.get() && player.packetStateData.getItemInUseHand() == InteractionHand.OFF_HAND) {
                player.packetStateData.setSlowedByUsingItem(false);
            }
            if (mainhandChanged.get() && player.packetStateData.getItemInUseHand() == InteractionHand.MAIN_HAND) {
                player.packetStateData.setSlowedByUsingItem(false);
            }
        });
    }

    // Only 1.8 and below clients stop using items when a window or book is opened server-side
    static void handleOpenWindowOrBook(GrimPlayer player, PacketSendEvent event) {
        if (player.getClientVersion().isNewerThan(ClientVersion.V_1_8)) return;

        player.sendTransaction();
        final int markedTransaction = player.lastTransactionSent.get();
        Runnable task = () -> {
            if (player.packetStateData.slowedByUsingItemTransaction < markedTransaction) {
                player.packetStateData.setSlowedByUsingItem(false);
            }
        };
        player.latencyUtils.addRealTimeTask(markedTransaction, task);
        player.latencyUtils.addRealTimeTask(markedTransaction + 1, task);
        event.getTasksAfterSend().add(player::sendTransaction);
    }

    static void handleServerHeldItemChange(GrimPlayer player, PacketSendEvent event, WrapperPlayServerHeldItemChange held) {
        int slot = held.getSlot();
        if (slot < 0 || slot > 8) return;

        player.sendTransaction();
        final int markedTransaction = player.lastTransactionSent.get();
        player.latencyUtils.addRealTimeTask(markedTransaction + 1, () -> {
            if (player.packetStateData.lastClientSlotChangeTransaction < markedTransaction) {
                player.packetStateData.lastSlotSelected = (byte) slot;
                player.inventory.inventory.setSelected(slot);
            }
        });
        event.getTasksAfterSend().add(player::sendTransaction);
    }
}
