package ac.grim.grimac.events.packets;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.item.ItemBehaviour;
import ac.grim.grimac.utils.item.ItemBehaviourRegistry;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.enchantment.type.EnchantmentTypes;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

public class PacketPlayerDigging extends PacketListenerAbstract {

    public PacketPlayerDigging() {
        super(PacketListenerPriority.LOW);
    }

    // TridentItem#releaseUsing does nothing before the trident has been in use for this many ticks
    private static final int TRIDENT_USE_TICKS = 10;
    public static void handleUseItem(@NotNull GrimPlayer player, @NotNull InteractionHand hand) {
        if (hand == InteractionHand.OFF_HAND && player.getClientVersion().isOlderThan(ClientVersion.V_1_9)) {
            return;
        }

        ItemStack item = player.inventory.getItemInHand(hand);
        player.packetStateData.lastUseItem.onUseItem(hand == InteractionHand.MAIN_HAND, item == null ? ItemTypes.AIR : item.getType());

        if (item == null) {
            boolean valid = !player.packetStateData.isSlowedByUsingItem() || player.packetStateData.getItemInUseHand() == hand;
            if (valid) player.packetStateData.setSlowedByUsingItem(false);
            return;
        }

        if (player.checkManager.getCompensatedCooldown().hasItem(item)) {
            boolean valid = !player.packetStateData.isSlowedByUsingItem() || player.packetStateData.getItemInUseHand() == hand;
            if (valid) player.packetStateData.setSlowedByUsingItem(false); // resync, not required
            return; // The player has a cooldown, and therefore cannot use this item!
        }

        if (!player.packetStateData.isSlowedByUsingItem() || player.packetStateData.getItemInUseHand() == hand) {
            player.packetStateData.markClientUseAttempt(hand);
        }

        final ItemType material = item.getType();
        final ItemBehaviour itemBehaviour = ItemBehaviourRegistry.getItemBehaviour(player, material);

        if (itemBehaviour.canUse(item, player.compensatedWorld, player, hand)) {
            // Vanilla LivingEntity#startUsingItem ignores a second USE_ITEM while already using the other hand.
            // Keep slowedByUsingItemTransaction untouched so the server's ENTITY_METADATA can still correct a desync.
            if (player.packetStateData.isSlowedByUsingItem() && player.packetStateData.getItemInUseHand() != hand) {
                return;
            }
            player.packetStateData.slowedByUsingItemTransaction = player.lastTransactionReceived.get();
            player.packetStateData.setSlowedByUsingItem(true);
            player.packetStateData.setItemInUseHand(hand);
            int useSeq = player.packetStateData.nextClientUseSeq();
            if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_9)) {
                ItemUseStateHelper.scheduleUseAntiStick(player, useSeq);
            } else {
                player.packetStateData.remainingItemUsageTicks = getLegacyItemUseTicks(item);
            }
        }
    }

    @Contract(pure = true)
    private static int getLegacyItemUseTicks(ItemStack itemStack) {
        ItemType material = itemStack.getType();
        if (material == ItemTypes.BOW || material.hasAttribute(ItemTypes.ItemAttribute.SWORD)) return 72000;
        if (material.hasAttribute(ItemTypes.ItemAttribute.EDIBLE)
                || material == ItemTypes.POTION
                || material == ItemTypes.MILK_BUCKET) {
            return 32;
        }
        return 0;
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.getPacketType() == PacketType.Play.Client.PLAYER_DIGGING) {
            WrapperPlayClientPlayerDigging dig = new WrapperPlayClientPlayerDigging(event);
            if (dig.getAction() == DiggingAction.CANCEL_USE_ITEM) {
                final GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(event.getUser());
                if (player == null) return;

                player.packetStateData.setSlowedByUsingItem(false);
                player.packetStateData.remainingItemUsageTicks = 0;
                player.packetStateData.clearClientUseAttempt();
                player.packetStateData.slowedByUsingItemTransaction = player.lastTransactionReceived.get();
                player.packetStateData.nextMetaUseSeq();
                player.packetStateData.nextClientUseSeq();
                return;
            }

            if (dig.getAction() != DiggingAction.RELEASE_USE_ITEM) return;

            final GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(event.getUser());
            if (player == null) return;

            boolean wasUsingItem = player.packetStateData.isSlowedByUsingItem();
            player.packetStateData.setSlowedByUsingItem(false);
            player.packetStateData.clearClientUseAttempt();
            player.packetStateData.slowedByUsingItemTransaction = player.lastTransactionReceived.get();
            player.packetStateData.nextMetaUseSeq();
            player.packetStateData.nextClientUseSeq();

            if (wasUsingItem && PacketEvents.getAPI().getServerManager().getVersion().isNewerThanOrEquals(ServerVersion.V_1_13)) {
                ItemStack hand = player.inventory.getItemInHand(player.packetStateData.getItemInUseHand());

                // With no tick ends the slot the client told us of after the server's word may still be unheard
                if (!player.supportsEndTick() && !player.packetStateData.isUsingItemInOffHand()) {
                    player.packetStateData.lastUseItem.onRelease(hand.getType());
                }

                // The client only launches from a trident it has been using for 10 ticks. We count those in tick
                // ends, so a client that doesn't send them is only held to having started the use with a trident
                if (hand.getType() == ItemTypes.TRIDENT && hand.getEnchantmentLevel(EnchantmentTypes.RIPTIDE) > 0) {
                    boolean mainHand = !player.packetStateData.isUsingItemInOffHand();
                    int ticks = player.supportsEndTick() ? TRIDENT_USE_TICKS : 0;
                    if (player.packetStateData.lastUseItem.clientStarted(mainHand, ItemTypes.TRIDENT, ticks)) {
                        player.packetStateData.tryingToRiptide = true;
                        player.packetStateData.riptideUseUnproven = false;
                    } else if (player.packetStateData.lastUseItem.serverMayHaveStarted(mainHand, ItemTypes.TRIDENT, ticks)) {
                        // Only a client that went ticks without hearing the server stop the use gets here, and it looks
                        // like one that holds its answers back. Claimed, so the movement check resyncs it without a flag
                        player.packetStateData.tryingToRiptide = true;
                        player.packetStateData.riptideUseUnproven = true;
                    }
                }
            }
        }
    }
}
