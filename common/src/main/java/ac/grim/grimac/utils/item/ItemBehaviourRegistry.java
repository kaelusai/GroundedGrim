package ac.grim.grimac.utils.item;

import ac.grim.grimac.player.GrimPlayer;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import org.jetbrains.annotations.NotNull;

import java.util.Map;

public class ItemBehaviourRegistry {

    private static final Map<ItemType, ItemBehaviour> ITEM_MAPPING = Map.of(
            ItemTypes.GOAT_HORN, GoatHornItem.INSTANCE,
            ItemTypes.SPYGLASS, AlwaysUseItem.INSTANCE,
            ItemTypes.CROSSBOW, UnsupportedItem.INSTANCE,
            ItemTypes.BOW, UnsupportedItem.INSTANCE,
            ItemTypes.TRIDENT, TridentItem.INSTANCE
    );

    public static @NotNull ItemBehaviour getItemBehaviour(GrimPlayer player, ItemType type) {
        ServerVersion serverVersion = PacketEvents.getAPI().getServerManager().getVersion();
        ClientVersion clientVersion = player.getClientVersion();
        if (serverVersion.isOlderThan(ServerVersion.V_1_21_4) || clientVersion.isOlderThan(ClientVersion.V_1_21_4)) {
            return LegacyItem.INSTANCE;
        }

        if (type == ItemTypes.SHIELD) {
            // BLOCKS_ATTACKS was added in 1.21.5, so 1.21.4 shields fall back to AlwaysUseItem.
            if (serverVersion.isNewerThanOrEquals(ServerVersion.V_1_21_5)
                    && clientVersion.isNewerThanOrEquals(ClientVersion.V_1_21_5)) {
                return ItemBehaviour.INSTANCE;
            }
            return AlwaysUseItem.INSTANCE;
        }

        return ITEM_MAPPING.getOrDefault(type, ItemBehaviour.INSTANCE);
    }

}
