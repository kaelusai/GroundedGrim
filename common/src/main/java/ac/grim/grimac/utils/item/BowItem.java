package ac.grim.grimac.utils.item;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.latency.CompensatedWorld;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.enchantment.type.EnchantmentTypes;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;

public class BowItem extends ItemBehaviour {

    public static final BowItem INSTANCE = new BowItem();

    @Override
    public boolean canUse(ItemStack item, CompensatedWorld world, GrimPlayer player, InteractionHand hand) {
        if (player.gamemode == GameMode.CREATIVE) {
            return true;
        }
        int arrowCount = player.inventory.countArrows();
        if (item.getEnchantmentLevel(EnchantmentTypes.INFINITY_ARROWS) > 0) {
            return arrowCount >= 1;
        }
        return arrowCount >= 2;
    }
}
