package ac.grim.grimac.events.packets;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.player.GrimPlayer;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.world.BlockFace;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem;
import org.jetbrains.annotations.NotNull;

/**
 * Handles USE_ITEM / PLAYER_BLOCK_PLACEMENT(OTHER) and HELD_ITEM_CHANGE on MONITOR priority so packet
 * cancellation from LOW checks (CrashG, BadPacketsA/H/Y, MultiActionsG, PacketOrderE, InventoryE) is already applied.
 */
public class PacketPlayerUseItemMonitor extends PacketListenerAbstract {

    public PacketPlayerUseItemMonitor() {
        super(PacketListenerPriority.MONITOR);
    }

    private static boolean serverHasOffhand() {
        return PacketEvents.getAPI().getServerManager().getVersion().isNewerThanOrEquals(ServerVersion.V_1_9);
    }

    private static boolean serverHasSpectator() {
        return PacketEvents.getAPI().getServerManager().getVersion().isNewerThanOrEquals(ServerVersion.V_1_8);
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.isCancelled()) return;

        if (event.getPacketType() == PacketType.Play.Client.HELD_ITEM_CHANGE) {
            final int slot = new WrapperPlayClientHeldItemChange(event).getSlot();
            if (slot > 8 || slot < 0) return;

            final GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(event.getUser());
            if (player == null) return;

            handleHeldItemChange(player, slot);
            return;
        }

        boolean isUseItem = event.getPacketType() == PacketType.Play.Client.USE_ITEM;
        if (!isUseItem && !(event.getPacketType() == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT
                && new WrapperPlayClientPlayerBlockPlacement(event).getFace() == BlockFace.OTHER)) {
            return;
        }

        final GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(event.getUser());
        if (player == null) return;
        if (serverHasSpectator() && player.gamemode == GameMode.SPECTATOR) return;

        final InteractionHand hand = serverHasOffhand() && isUseItem
                ? new WrapperPlayClientUseItem(event).getHand()
                : InteractionHand.MAIN_HAND;

        if (hand == InteractionHand.OFF_HAND && player.getClientVersion().isOlderThan(ClientVersion.V_1_9)) {
            return;
        }

        boolean sameTickOffhandFallthrough = hand == InteractionHand.OFF_HAND
                && player.packetStateData.usedMainHandThisTick
                && player.packetStateData.lastMainHandUseTransaction == player.lastTransactionReceived.get();
        if (player.isResetItemUsageOnItemUse()) {
            ItemUseStateHelper.scheduleResetItemUsage(player, sameTickOffhandFallthrough ? InteractionHand.OFF_HAND : null);
        }
        if (hand == InteractionHand.MAIN_HAND) {
            player.packetStateData.usedMainHandThisTick = true;
            player.packetStateData.lastMainHandUseTransaction = player.lastTransactionReceived.get();
        } else if (sameTickOffhandFallthrough) {
            player.packetStateData.usedMainHandThisTick = false;
        }

        PacketPlayerDigging.handleUseItem(player, hand);
    }

    static void handleHeldItemChange(@NotNull GrimPlayer player, int slot) {
        // Flush queued places while the player still holds the previous slot
        CheckManagerListener.handleQueuedPlaces(player, false, 0, 0, System.currentTimeMillis());
        player.packetStateData.usedMainHandThisTick = false;

        if (player.packetStateData.lastSlotSelected != slot) {
            if (player.isResetItemUsageOnSlotChange()) {
                ItemUseStateHelper.scheduleResetItemUsage(player, InteractionHand.MAIN_HAND);
            }
            player.packetStateData.clearMainHandClientUseAttempt();

            boolean usingInMainHand = player.packetStateData.isSlowedByUsingItem() && !player.packetStateData.isUsingItemInOffHand();
            if (usingInMainHand && player.canSkipTicks() && !player.isTickingReliablyFor(3)) {
                player.packetStateData.setSlowedByUsingItem(false);
                player.packetStateData.nextClientUseSeq();
                if (player.checkManager != null && player.checkManager.getNoSlow() != null) {
                    player.checkManager.getNoSlow().didSlotChangeLastTick = true;
                }
            }
        }
        player.packetStateData.lastSlotSelected = (byte) slot;
        player.packetStateData.lastClientSlotChangeTransaction = player.lastTransactionReceived.get();
        if (player.inventory != null) {
            player.inventory.applyHeldItemChange(slot);
        }
        if (player.attackCooldown != null) {
            player.attackCooldown.onHeldItemChange();
        }
    }
}
