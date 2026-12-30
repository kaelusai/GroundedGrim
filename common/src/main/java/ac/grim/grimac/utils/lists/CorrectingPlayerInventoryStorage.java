package ac.grim.grimac.utils.lists;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.inventory.Inventory;
import ac.grim.grimac.utils.inventory.InventoryStorage;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.ItemStack;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * This is responsible for lag compensation of the player's inventory
 * Since I don't want to spend months finding version differences in inventory
 * Or copy (and debug) over around 5k lines of code to accomplish inventories
 * Grim uses a hybrid system for inventories - we lag compensate but rely on the server
 * for the ultimate source of truth, and resync if what we found is different from what the server sees
 * <p>
 * This also patches most desync's that happen with inventories on some versions like 1.8 or
 * other desync's introduced by mojang or viabackwards
 *
 * <p>
 * To accomplish this we:
 * - Track items changed when the player swaps or moves items in a basic inventory
 * - Track items when the player has placed a block, for example
 * - Track other item predictions by the client
 * <p>
 * There is somewhat of a race condition
 * The server's inventory state can only truly be read at the start of the tick
 * However, we read inventories async for performance reasons
 * This shouldn't cause any negative issues in practice, but it technically is wrong
 * <p>
 * Apply this only to the player's inventory for simplicity reasons
 * Horses and stuff, the metadata for saddles is server authoritative
 * No inventory directly affects us other than the player's inventory.
 */
public class CorrectingPlayerInventoryStorage extends InventoryStorage {

    // Fabric can return the generic menu key for a chest of a particular size.
    private static final Set<String> SUPPORTED_INVENTORIES = Set.of(
            "CHEST", "DISPENSER", "DROPPER", "PLAYER", "ENDER_CHEST", "SHULKER_BOX", "BARREL", "CRAFTING", "CREATIVE",
            "HOPPER", "GENERIC_9X1", "GENERIC_9X2", "GENERIC_9X3", "GENERIC_9X4", "GENERIC_9X5", "GENERIC_9X6"
    );
    private static final int MAX_REFRESH_ATTEMPTS = 3;
    private final AtomicBoolean scanning = new AtomicBoolean();
    private int refreshAttemptsLeft;
    private final GrimPlayer player;
    // The key for this map is the inventory slot ID
    // The value for this map is the transaction that we care about
    // Returns -1 if the entry is null
    private final Map<Integer, Integer> serverIsCurrentlyProcessingThesePredictions = new ConcurrentHashMap<>();
    // A list of predictions the client has made for inventory changes
    // Remove if the server rejects these changes
    private final Map<Integer, Integer> pendingFinalizedSlot = new ConcurrentHashMap<>();
    // Slots emptied by client-predicted DROP/CLICK actions (distinct from pendingFinalizedSlot)
    private final Map<Integer, Integer> clientClaimedEmptySlots = new ConcurrentHashMap<>();
    // lastTransactionReceived at the last write to each slot. A write from the server gets here as soon as the client
    // could have it, so the client surely has it once it has answered one more transaction
    private final int[] lastWrite;

    public CorrectingPlayerInventoryStorage(GrimPlayer player, int size) {
        super(size);
        this.player = player;
        this.lastWrite = new int[size];
    }

    private static int currentTick() {
        return GrimAPI.INSTANCE.getTickManager() != null ? GrimAPI.INSTANCE.getTickManager().currentTick : 0;
    }

    // 1.17+ clients send what slots they have changed.  This makes our jobs much easier.
    // Required as server now only sends changes if client disagrees with them.
    public void handleClientClaimedSlotSet(int slotID) {
        if (slotID >= 0 && slotID <= Inventory.ITEMS_END) {
            pendingFinalizedSlot.put(slotID, currentTick() + 5);
        }
    }

    public void handleClientClaimedEmpty(int slotID) {
        if (slotID >= 0 && slotID <= Inventory.ITEMS_END) {
            clientClaimedEmptySlots.put(slotID, currentTick() + 5);
        }
    }

    public boolean isClientClaimedEmpty(int slotID) {
        return clientClaimedEmptySlots.containsKey(slotID);
    }

    public void handleServerCorrectSlot(int slotID) {
        if (slotID >= 0 && slotID <= Inventory.ITEMS_END) {
            serverIsCurrentlyProcessingThesePredictions.put(slotID, player.lastTransactionSent.get());
        }
    }

    // This is more meant for pre-1.17 clients, but mojang fucked up netcode AGAIN in 1.17, so
    // we must use this for 1.17 clients as well... at least you tried Mojang.
    @Override
    public void setItem(int item, ItemStack stack) {
        // If there is a more recent change to this one, don't override it
        int finalTransaction = serverIsCurrentlyProcessingThesePredictions.getOrDefault(item, -1);

        // If the server is currently sending a packet to the player AND it is the final change to the slot
        // OR, the client was in control of setting this slot
        boolean serverFinalized = finalTransaction != -1 && player.lastTransactionReceived.get() >= finalTransaction;
        if (finalTransaction == -1 || serverFinalized) {
            // This is the last change for this slot, try to resync this slot if possible
            pendingFinalizedSlot.put(item, currentTick() + 5);
            serverIsCurrentlyProcessingThesePredictions.remove(item);
        }

        if (serverFinalized || (stack != null && !stack.isEmpty())) {
            clientClaimedEmptySlots.remove(item);
        }

        super.setItem(item, stack);
        lastWrite[item] = Math.max(lastWrite[item], player.lastTransactionReceived.get());

        if (item == player.inventory.inventory.getSelected() + Inventory.HOTBAR_OFFSET) {
            player.attackCooldown.updateHeldItem(false);
        }
    }

    /** If the client has every write this slot got */
    public boolean isSlotOnClient(int slot) {
        return player.lastTransactionReceived.get() > lastWrite[slot];
    }

    public boolean isServerChangeInFlight(int slot) {
        Integer transaction = serverIsCurrentlyProcessingThesePredictions.get(slot);
        // <= because received is bumped before that transaction's tasks write the slot, so wait one more answered ping
        return transaction != null && player.lastTransactionReceived.get() <= transaction;
    }

    /**
     * Checks that the specified slot is in sync with the server's and resyncs if needed.
     * @param slot the slot to check
     */
    private void checkThatBukkitIsSynced(int slot) {
        // The player isn't fully logged in yet, don't bother checking
        if (player.platformPlayer == null) return;
        // We aren't tracking the player's inventory, so don't bother
        if (!player.inventory.isPacketInventoryActive) return;

        // Bukkit uses different slot ID's to vanilla
        int bukkitSlot = getBukkitSlot(slot); // 8 -> 39, should be 36

        if (bukkitSlot != -1) {
            ItemStack existing = getItem(slot);
            ItemStack serverside = player.platformPlayer.getInventory().getStackForSync(bukkitSlot, slot, existing);

            if (existing.getType() != serverside.getType() || existing.getAmount() != serverside.getAmount()) {
                // setItem writes the slot before calling the held-item hook. Even if that hook
                // fails, the next scan will see a matching cache and cannot infer a refresh.
                refreshAttemptsLeft = MAX_REFRESH_ATTEMPTS;
                try {
                    setItem(slot, serverside);
                } finally {
                    lastWrite[slot] = player.lastTransactionSent.get();
                }
            }
        }
    }

    public static int getBukkitSlot(int storageSlot) {
        // 0..3 are crafting slots and 8 is unused in Grim storage, none exist in Bukkit
        if (storageSlot < 4 || storageSlot == 8) {
            return -1;
        }
        // 4..7 are armor slots (helmet..boots), mapped to Bukkit 39..36
        if (storageSlot <= 7) {
            return (7 - storageSlot) + 36;
        }
        // 9..35 match Bukkit main inventory slots
        if (storageSlot <= 35) {
            return storageSlot;
        }
        // 36..44 are hotbar slots, mapped to Bukkit 0..8
        if (storageSlot <= 44) {
            return storageSlot - 36;
        }
        // 45 is offhand, mapped to Bukkit 40 on 1.9+
        if (storageSlot == 45 && PacketEvents.getAPI().getServerManager().getVersion().isNewerThanOrEquals(ServerVersion.V_1_9)) {
            return 40;
        }
        return -1;
    }

    public void tickWithBukkit() {
        // Async scheduler ticks can overlap. Only one scan may consume a player's retry budget.
        if (player.platformPlayer == null || !scanning.compareAndSet(false, true)) return;
        try {
            scanInventory();
        } finally {
            scanning.set(false);
        }
    }

    private void scanInventory() {
        // Loop all slot changes the client has predicted and check that the server has accepted them
        int tickID = currentTick();
        RuntimeException scanFailure = null;
        try {
            for (Iterator<Map.Entry<Integer, Integer>> it = pendingFinalizedSlot.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<Integer, Integer> entry = it.next();
                // If x ticks have passed, check the slot is equal to the server slot and remove
                if (entry.getValue() <= tickID) {
                    // Not while a change the server sent for this slot hasn't reached the client, at high ping the
                    // resend would be just as stale. Keep the check until the client has that change, but at most
                    // 40 ticks (about 2 s) past its due tick, then check as before
                    if (isServerChangeInFlight(entry.getKey()) && tickID - entry.getValue() < 40) continue;
                    checkThatBukkitIsSynced(entry.getKey());
                    // Only this entry: a check setItem queued meanwhile, or the follow-up check a correction's own
                    // setItem queues 5 ticks later, is a check of its own
                    pendingFinalizedSlot.remove(entry.getKey(), entry.getValue());
                }
            }

            // Every five ticks, we pull a new item for the player
            // This means no desync will last longer than 10 seconds
            // (Required as mojang has screwed up some things with inventories that we can't easily fix)
            // Don't spam this as it could cause lag (I was getting 0.3 ms to query this, this is done async though)
            if (tickID % 5 == 0) {
                int slotToCheck = (tickID / 5) % getSize();
                // If both these things are true, there is nothing that should be broken.
                if (!pendingFinalizedSlot.containsKey(slotToCheck) && !serverIsCurrentlyProcessingThesePredictions.containsKey(slotToCheck)) {
                    checkThatBukkitIsSynced(slotToCheck);
                }
            }
        } catch (RuntimeException failure) {
            scanFailure = failure;
            throw failure;
        } finally {
            for (Map.Entry<Integer, Integer> entry : clientClaimedEmptySlots.entrySet()) {
                if (entry.getValue() <= tickID) clientClaimedEmptySlots.remove(entry.getKey(), entry.getValue());
            }
            if (refreshAttemptsLeft > 0) {
                try {
                    scheduleRefresh();
                } catch (RuntimeException failure) {
                    if (scanFailure == null) throw failure;
                    if (scanFailure != failure) scanFailure.addSuppressed(failure);
                }
            }
        }

        // If the player's inventory needs to be resent so that Grim can enable the player's packet inventory again
        // Then resend once the player has a supported inventory to activate that.
        if (player.inventory.needResend) {
            GrimAPI.INSTANCE.getScheduler().getEntityScheduler().execute(player.platformPlayer, GrimAPI.INSTANCE.getGrimPlugin(), () -> {
                // Potential race condition doing this multiple times
                if (!player.inventory.needResend) return;

                if (hasSupportedWindow()) {
                    player.inventory.needResend = false;
                    player.platformPlayer.updateInventory();
                }
            }, null, 0);
        }
    }

    private void scheduleRefresh() {
        if (player.inventory.isPacketInventoryActive) {
            --refreshAttemptsLeft;
            GrimAPI.INSTANCE.getScheduler().getEntityScheduler().execute(player.platformPlayer, GrimAPI.INSTANCE.getGrimPlugin(), () -> {
                // The open menu may have changed before its transaction has been acknowledged.
                if (player.inventory.isPacketInventoryActive && hasSupportedWindow()) player.platformPlayer.updateInventory();
            }, null, 0);
        }
        // A successful submission or a transition to the guarded needResend path ends retries.
        refreshAttemptsLeft = 0;
    }

    private boolean hasSupportedWindow() {
        String key = player.platformPlayer.getInventory().getOpenInventoryKey();
        return key != null && SUPPORTED_INVENTORIES.contains(key.toUpperCase(Locale.ROOT));
    }
}
