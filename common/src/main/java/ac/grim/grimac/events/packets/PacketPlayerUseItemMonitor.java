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
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem;

/**
 * Handles USE_ITEM / PLAYER_BLOCK_PLACEMENT(OTHER) on MONITOR priority so packet cancellation
 * from LOW checks (CrashG, BadPacketsH, MultiActionsG) is already applied.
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

        if (player.isResetItemUsageOnItemUse()) {
            ItemUseStateHelper.scheduleResetItemUsage(player, null);
        }

        PacketPlayerDigging.handleUseItem(player, hand);
    }
}
