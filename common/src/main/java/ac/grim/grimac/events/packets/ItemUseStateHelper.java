package ac.grim.grimac.events.packets;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.platform.api.manager.ItemResetHandler;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.api.scheduler.EntityScheduler;
import ac.grim.grimac.platform.api.scheduler.PacketLoopScheduler;
import ac.grim.grimac.platform.api.scheduler.PlatformScheduler;
import ac.grim.grimac.player.GrimPlayer;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.ScheduledFuture;

final class ItemUseStateHelper {
    static final int DEFAULT_META_USE_TIMEOUT_MS = 1000;
    static final int DEFAULT_ANTI_STICK_TIMEOUT_MS = 1000;
    static final int ADAPTIVE_META_TIMEOUT_MIN_MS = 100;
    static final int ADAPTIVE_META_TIMEOUT_MAX_MS = 250;

    private static volatile int metaUseTimeoutMs = DEFAULT_META_USE_TIMEOUT_MS;
    private static volatile int antiStickTimeoutMs = DEFAULT_ANTI_STICK_TIMEOUT_MS;

    private ItemUseStateHelper() {
    }

    static int getMetaUseTimeoutMs() {
        return metaUseTimeoutMs;
    }

    static void setMetaUseTimeoutMs(int timeoutMs) {
        metaUseTimeoutMs = timeoutMs;
    }

    static int getAntiStickTimeoutMs() {
        return antiStickTimeoutMs;
    }

    static void setAntiStickTimeoutMs(int timeoutMs) {
        antiStickTimeoutMs = timeoutMs;
    }

    static boolean isHandEmptyForMetaGate(@NotNull GrimPlayer player, @NotNull InteractionHand hand) {
        if (!player.inventory.isPacketInventoryActive) return false;
        if (player.inventory.isClientClaimedEmpty(hand)) return false;
        if (player.inventory.isServerChangeInFlight(hand)) return false;
        ItemStack item = player.inventory.getItemInHand(hand);
        return item == null || item.isEmpty();
    }

    static int resolveMetaUseTimeoutMs(@NotNull GrimPlayer player, @NotNull InteractionHand hand, int slotAtMeta) {
        int configured = metaUseTimeoutMs;
        if (configured <= 0) return 0;
        if (!player.packetStateData.hasUnreleasedClientUse(hand, slotAtMeta)) {
            return configured;
        }
        int pingMs = Math.max(0, player.getTransactionPing());
        int adaptive = Math.max(ADAPTIVE_META_TIMEOUT_MIN_MS, Math.min(ADAPTIVE_META_TIMEOUT_MAX_MS, pingMs / 2 + 50));
        return Math.min(configured, adaptive);
    }

    static void scheduleMetaUseTimeout(
            @NotNull GrimPlayer player,
            @NotNull InteractionHand hand,
            int markedTransaction,
            int postTransaction,
            int seq,
            int slotAtMeta
    ) {
        int timeoutMs = resolveMetaUseTimeoutMs(player, hand, slotAtMeta);
        if (timeoutMs <= 0) return;

        ScheduledFuture<?> future = player.scheduleNettyTaskInMs(() -> {
            if (!isActivePlayerSession(player)) return;
            if (player.lastTransactionReceived.get() >= postTransaction) return;
            if (player.packetStateData.metaUseSeq.get() != seq) return;
            if (player.packetStateData.slowedByUsingItemTransaction >= markedTransaction) return;
            if (player.compensatedEntities.self.isDead || player.compensatedEntities.self.inVehicle()) return;
            if (hand != InteractionHand.OFF_HAND && player.packetStateData.lastSlotSelected != slotAtMeta) return;
            if (isHandEmptyForMetaGate(player, hand)) return;

            player.packetStateData.setSlowedByUsingItem(true);
            player.packetStateData.setItemInUseHand(hand);
        }, timeoutMs);

        if (future != null) {
            player.packetStateData.setPendingMetaTimeoutFuture(future);
        }
    }

    static void scheduleUseAntiStick(@NotNull GrimPlayer player, int useSeq) {
        int timeoutMs = antiStickTimeoutMs;
        if (timeoutMs <= 0) return;

        ScheduledFuture<?> future = player.scheduleNettyTaskInMs(() -> {
            if (player.packetStateData.clientUseSeq.get() != useSeq) return;
            if (player.packetStateData.receivedMetaTrueSinceUse) return;
            if (!player.packetStateData.isSlowedByUsingItem()) return;
            if (!isActivePlayerSession(player)) return;

            PlatformPlayer platformPlayer = player.platformPlayer;
            EntityScheduler entityScheduler = getEntityScheduler();
            if (platformPlayer == null || entityScheduler == null) return;

            entityScheduler.execute(platformPlayer, GrimAPI.INSTANCE.getGrimPlugin(), () -> {
                if (GrimAPI.INSTANCE.getItemResetHandler().getItemUsageHand(platformPlayer) != null) return;
                player.runSafely(() -> {
                    if (player.packetStateData.clientUseSeq.get() == useSeq
                            && !player.packetStateData.receivedMetaTrueSinceUse
                            && player.packetStateData.isSlowedByUsingItem()) {
                        player.packetStateData.setSlowedByUsingItem(false);
                    }
                });
            }, null, 0);
        }, timeoutMs);

        if (future != null) {
            player.packetStateData.setPendingUseAntiStickFuture(future);
        }
    }

    static void scheduleResetItemUsage(@NotNull GrimPlayer player, @Nullable InteractionHand requiredHand) {
        PlatformPlayer platformPlayer = player.platformPlayer;
        if (platformPlayer == null) return;

        Runnable action = () -> {
            if (requiredHand != null
                    && GrimAPI.INSTANCE.getItemResetHandler().getItemUsageHand(platformPlayer) != requiredHand) {
                return;
            }
            GrimAPI.INSTANCE.getItemResetHandler().resetItemUsage(platformPlayer);
        };

        dispatchToPacketLoop(platformPlayer, action);
    }

    static void scheduleResetItemUsageIfItemChanged(
            @NotNull GrimPlayer player,
            @NotNull InteractionHand requiredHand,
            @NotNull ItemType incomingType
    ) {
        PlatformPlayer platformPlayer = player.platformPlayer;
        if (platformPlayer == null) return;

        Runnable action = () -> {
            ItemResetHandler resetHandler = GrimAPI.INSTANCE.getItemResetHandler();
            if (resetHandler.getItemUsageHand(platformPlayer) != requiredHand) {
                return;
            }
            ItemType activeType = resetHandler.getItemUsageType(platformPlayer);
            if (activeType != null && activeType == incomingType) {
                return;
            }
            resetHandler.resetItemUsage(platformPlayer);
        };

        dispatchToPacketLoop(platformPlayer, action);
    }

    static void scheduleResetItemUsageIfUsing(@NotNull GrimPlayer player) {
        PlatformPlayer platformPlayer = player.platformPlayer;
        if (platformPlayer == null) return;

        Runnable action = () -> {
            if (GrimAPI.INSTANCE.getItemResetHandler().isUsingItem(platformPlayer)) {
                GrimAPI.INSTANCE.getItemResetHandler().resetItemUsage(platformPlayer);
            }
        };

        dispatchToPacketLoop(platformPlayer, action);
    }

    private static void dispatchToPacketLoop(@NotNull PlatformPlayer platformPlayer, @NotNull Runnable action) {
        PacketLoopScheduler packetLoopScheduler = getPacketLoopScheduler();
        if (packetLoopScheduler != null) {
            packetLoopScheduler.run(GrimAPI.INSTANCE.getGrimPlugin(), platformPlayer, action);
            return;
        }
        EntityScheduler entityScheduler = getEntityScheduler();
        if (entityScheduler != null) {
            entityScheduler.execute(platformPlayer, GrimAPI.INSTANCE.getGrimPlugin(), action, null, 0);
        } else if (GrimAPI.INSTANCE.getLoader() != null) {
            action.run();
        }
    }

    private static boolean isActivePlayerSession(@NotNull GrimPlayer player) {
        if (player.user == null) return false;
        Object channel = player.user.getChannel();
        if (channel != null && !ChannelHelper.isOpen(channel)) return false;
        return GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(player.user) == player;
    }

    private static @Nullable EntityScheduler getEntityScheduler() {
        if (GrimAPI.INSTANCE.getLoader() == null) return null;
        PlatformScheduler scheduler = GrimAPI.INSTANCE.getScheduler();
        return scheduler != null ? scheduler.getEntityScheduler() : null;
    }

    private static @Nullable PacketLoopScheduler getPacketLoopScheduler() {
        if (GrimAPI.INSTANCE.getLoader() == null) return null;
        PlatformScheduler scheduler = GrimAPI.INSTANCE.getScheduler();
        return scheduler != null ? scheduler.getPacketLoopScheduler() : null;
    }
}
