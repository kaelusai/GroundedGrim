package ac.grim.grimac.utils.lists;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.inventory.Inventory;
import ac.grim.grimac.utils.inventory.InventoryStorage;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.ItemStack;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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

    // TODO: How the hell does creative mode work?
    private static final Set<String> SUPPORTED_INVENTORIES = new HashSet<>(
            Arrays.asList("CHEST", "DISPENSER", "DROPPER", "PLAYER", "ENDER_CHEST", "SHULKER_BOX", "BARREL", "CRAFTING", "CREATIVE")
    );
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
    // A failed enqueue leaves the cache corrected, so the next scan cannot infer a resend from it.
    private volatile boolean retryRefresh;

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
     * @return true if the slot differed from the server's inventory and requires a refresh
     */
    private boolean checkThatBukkitIsSynced(int slot) {
        // The player isn't fully logged in yet, don't bother checking
        if (player.platformPlayer == null) return false;
        // We aren't tracking the player's inventory, so don't bother
        if (!player.inventory.isPacketInventoryActive) return false;

        // Bukkit uses different slot ID's to vanilla
        int bukkitSlot = getBukkitSlot(slot); // 8 -> 39, should be 36

        if (bukkitSlot != -1) {
            ItemStack existing = getItem(slot);
            ItemStack serverside = player.platformPlayer.getInventory().getStackForSync(bukkitSlot, slot, existing);

            if (existing.getType() != serverside.getType() || existing.getAmount() != serverside.getAmount()) {
                try {
                    setItem(slot, serverside);
                } catch (RuntimeException failure) {
                    // The held-item hook runs after the slot write. Do not lose that correction.
                    retryRefresh = true;
                    throw failure;
                } finally {
                    // The server inventory can be ahead of what it has sent to the client.
                    lastWrite[slot] = player.lastTransactionSent.get();
                }
                return true;
            }
        }
        return false;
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
        if (player.platformPlayer == null) return;

        // Loop all slot changes the client has predicted and check that the server has accepted them
        int tickID = currentTick();
        boolean needsRefresh = false;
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
                    needsRefresh |= checkThatBukkitIsSynced(entry.getKey());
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
                    needsRefresh |= checkThatBukkitIsSynced(slotToCheck);
                }
            }
        } catch (RuntimeException failure) {
            scanFailure = failure;
            throw failure;
        } finally {
            if (needsRefresh || retryRefresh) {
                retryRefresh = false;
                try {
                    GrimAPI.INSTANCE.getScheduler().getEntityScheduler().execute(player.platformPlayer, GrimAPI.INSTANCE.getGrimPlugin(),
                            () -> player.platformPlayer.updateInventory(), null, 0);
                } catch (RuntimeException failure) {
                    retryRefresh = true;
                    if (scanFailure == null) throw failure;
                    if (failure != scanFailure) scanFailure.addSuppressed(failure);
                }
            }
        }

        for (Iterator<Map.Entry<Integer, Integer>> it = clientClaimedEmptySlots.entrySet().iterator(); it.hasNext(); ) {
            if (it.next().getValue() <= tickID) {
                it.remove();
            }
        }

        // If the player's inventory needs to be resent so that Grim can enable the player's packet inventory again
        // Then resend once the player has a supported inventory to activate that.
        if (player.inventory.needResend) {
            GrimAPI.INSTANCE.getScheduler().getEntityScheduler().execute(player.platformPlayer, GrimAPI.INSTANCE.getGrimPlugin(), () -> {
                // Potential race condition doing this multiple times
                if (!player.inventory.needResend) return;

                if (SUPPORTED_INVENTORIES.contains(player.platformPlayer.getInventory().getOpenInventoryKey().toUpperCase(Locale.ROOT))) {
                    player.inventory.needResend = false;
                    player.platformPlayer.updateInventory();
                }
            }, null, 0);
        }
    }
}
