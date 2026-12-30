package ac.grim.grimac.events.packets;

import ac.grim.grimac.checks.GrimProcessor;
import ac.grim.grimac.checks.type.PrePredictionPacketReceiveListener;
import ac.grim.grimac.player.GrimPlayer;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;

/**
 * Advances item-use tick state and detects hotbar slot switches on PrePrediction priority,
 * after CheckManagerListener computes teleport and 1.17 duplicate flags and before prediction runs.
 */
public class ItemUseTickProcessor extends GrimProcessor implements PrePredictionPacketReceiveListener {

    public ItemUseTickProcessor(GrimPlayer player) {
        super(player);
    }

    @Override
    public void onPrePredictionPacketReceive(PacketReceiveEvent event) {
        boolean isTickEnd = event.getPacketType() == PacketType.Play.Client.CLIENT_TICK_END;
        if (!WrapperPlayClientPlayerFlying.isFlying(event.getPacketType()) && !isTickEnd) {
            return;
        }
        if (player.packetStateData.lastPacketWasTeleport || player.packetStateData.lastPacketWasOnePointSeventeenDuplicate) {
            return;
        }

        // Flying packets stand in for ticks on a client with no tick end, whose ticks we don't count on
        if (player.supportsEndTick() == isTickEnd) {
            player.packetStateData.usedMainHandThisTick = false;
            player.packetStateData.lastUseItem.onTick(player.inventory.getHeldItem().getType());
        }

        if (!player.packetStateData.isSlowedByUsingItem()) return;
        if (isTickEnd && !player.supportsEndTick()) return;

        boolean slotChanged = !player.packetStateData.isUsingItemInOffHand()
                && player.packetStateData.getSlowedByUsingItemSlot() != player.packetStateData.lastSlotSelected;
        if (slotChanged) {
            player.packetStateData.setSlowedByUsingItem(false);
            player.packetStateData.nextClientUseSeq();
            player.checkManager.getNoSlow().didSlotChangeLastTick = true;
        }

        if (player.getClientVersion().isOlderThanOrEquals(ClientVersion.V_1_8)
                && player.packetStateData.remainingItemUsageTicks > 0
                && --player.packetStateData.remainingItemUsageTicks == 0) {
            player.packetStateData.setSlowedByUsingItem(false);
        }
    }
}
