package ac.grim.grimac.utils.data;

import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.world.dimension.DimensionType;
import com.github.retrooper.packetevents.util.Vector3d;
import lombok.Getter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Range;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicInteger;

// This is to keep all the packet data out of the main player class
// Helps clean up the player class and makes devs aware they are sync'd to the netty thread
public class PacketStateData {
    public boolean packetPlayerOnGround = false;
    public boolean lastPacketWasTeleport = false;
    public boolean lastTeleportWasGrimSetback = false;
    public boolean lastTeleportWasPlugin = false;
    public boolean cancelDuplicatePacket, lastPacketWasOnePointSeventeenDuplicate = false;
    public boolean lastTransactionPacketWasValid = false;
    public volatile @Range(from = 0, to = 8) byte lastSlotSelected;
    public int lastClientSlotChangeTransaction = Integer.MIN_VALUE;
    @Getter private boolean isUsingItemInOffHand;
    public long lastRiptide = 0;
    public boolean tryingToRiptide = false;
    public final LastUseItem<ItemType> lastUseItem = new LastUseItem<>();
    // The riptide claimed is from a use only the server's word can have started (see LastUseItem)
    public boolean riptideUseUnproven;
    // The tick ends since PlayerBaseTick last ran, 2 for any more: 1 while the client's last tick was our last base tick.
    // Never 1 for a client that sends no tick end
    public byte tickEndsSinceBaseTick = 2;
    public int slowedByUsingItemTransaction = Integer.MIN_VALUE;
    public final AtomicInteger metaUseSeq = new AtomicInteger();
    public final AtomicInteger clientUseSeq = new AtomicInteger();
    public volatile boolean receivedMetaTrueSinceUse = false;
    public ItemType lastSentMainHandType;
    public int lastSentMainHandSlot = -1;
    public ItemType lastSentOffHandType;
    private volatile @Nullable ScheduledFuture<?> pendingMetaTimeoutFuture;
    private volatile @Nullable ScheduledFuture<?> pendingUseAntiStickFuture;
    // -1 = none, 0..8 = MAIN_HAND at slot, 9 = OFF_HAND
    private volatile int unreleasedUseState = -1;
    public boolean usedMainHandThisTick = false;
    public int lastMainHandUseTransaction = Integer.MIN_VALUE;
    // The ping the server's last gliding change was applied on. It went out in front of that packet
    public int glidingChangeTransaction = Integer.MIN_VALUE;
    public boolean receivedSteerVehicle = false;
    // This works on 1.8 only
    public boolean didLastLastMovementIncludePosition = false;
    public boolean didLastMovementIncludePosition = false;
    // This works on 1.21.2+ only
    public boolean didSendMovementBeforeTickEnd = false;
    public KnownInput knownInput = KnownInput.DEFAULT;
    public Vector3d lastClaimedPosition = Vector3d.zero();
    public boolean lastHealthUpdateWasDead;
    public byte lastFood;
    public boolean lastServerTransWasValid = false;
    @Getter
    private volatile @Range(from = -1, to = 8) byte slowedByUsingItemSlot = -1;
    public int remainingItemUsageTicks; // 1.8 only
    public boolean sendingBundlePacket;
    public boolean showsDeathScreen = true;
    // Send-side world state updated synchronously on JOIN_GAME/RESPAWN to avoid double-RESPAWN lag races
    public @Nullable String serverWorldName;
    public @Nullable DimensionType serverDimensionType;

    // If true, the player's rotation was forced to the horse's rotation only on 1.13-
    public boolean horseInteractCausedForcedRotation = false;

    public void setSlowedByUsingItem(boolean slowedByUsingItem) {
        slowedByUsingItemSlot = slowedByUsingItem ? lastSlotSelected : -1;
    }

    public boolean isSlowedByUsingItem() {
        return slowedByUsingItemSlot != -1;
    }

    public void setItemInUseHand(@NotNull InteractionHand hand) {
        this.isUsingItemInOffHand = hand == InteractionHand.OFF_HAND;
    }

    public @NotNull InteractionHand getItemInUseHand() {
        return isUsingItemInOffHand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
    }

    public int nextMetaUseSeq() {
        cancelPendingMetaTimeout();
        return metaUseSeq.incrementAndGet();
    }

    public void setPendingMetaTimeoutFuture(@Nullable ScheduledFuture<?> future) {
        ScheduledFuture<?> previous = this.pendingMetaTimeoutFuture;
        this.pendingMetaTimeoutFuture = future;
        if (previous != null && previous != future) {
            previous.cancel(false);
        }
    }

    public void cancelPendingMetaTimeout() {
        ScheduledFuture<?> previous = this.pendingMetaTimeoutFuture;
        this.pendingMetaTimeoutFuture = null;
        if (previous != null) {
            previous.cancel(false);
        }
    }

    public int nextClientUseSeq() {
        cancelPendingUseAntiStick();
        receivedMetaTrueSinceUse = false;
        return clientUseSeq.incrementAndGet();
    }

    public void setPendingUseAntiStickFuture(@Nullable ScheduledFuture<?> future) {
        ScheduledFuture<?> previous = this.pendingUseAntiStickFuture;
        this.pendingUseAntiStickFuture = future;
        if (previous != null && previous != future) {
            previous.cancel(false);
        }
    }

    public void cancelPendingUseAntiStick() {
        ScheduledFuture<?> previous = this.pendingUseAntiStickFuture;
        this.pendingUseAntiStickFuture = null;
        if (previous != null) {
            previous.cancel(false);
        }
    }

    public void markClientUseAttempt(@NotNull InteractionHand hand) {
        unreleasedUseState = hand == InteractionHand.OFF_HAND ? 9 : lastSlotSelected;
    }

    public void clearClientUseAttempt() {
        unreleasedUseState = -1;
    }

    public void clearMainHandClientUseAttempt() {
        int state = unreleasedUseState;
        if (state >= 0 && state <= 8) {
            unreleasedUseState = -1;
        }
    }

    public boolean hasUnreleasedClientUse(@NotNull InteractionHand hand, int slotAtMeta) {
        int state = unreleasedUseState;
        return hand == InteractionHand.OFF_HAND ? state == 9 : state == slotAtMeta;
    }

    public void resetItemUseState() {
        setSlowedByUsingItem(false);
        remainingItemUsageTicks = 0;
        usedMainHandThisTick = false;
        clearClientUseAttempt();
        nextMetaUseSeq();
        nextClientUseSeq();
    }
}
