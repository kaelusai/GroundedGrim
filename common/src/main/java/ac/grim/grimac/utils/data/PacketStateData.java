package ac.grim.grimac.utils.data;

import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.world.dimension.DimensionType;
import com.github.retrooper.packetevents.util.Vector3d;
import lombok.Getter;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicInteger;

// This is to keep all the packet data out of the main player class
// Helps clean up the player class and makes devs aware they are sync'd to the netty thread
public class PacketStateData {
    public boolean packetPlayerOnGround = false;
    public boolean lastPacketWasTeleport = false;
    public boolean cancelDuplicatePacket, lastPacketWasOnePointSeventeenDuplicate = false;
    public boolean lastTransactionPacketWasValid = false;
    public volatile int lastSlotSelected;
    public int lastClientSlotChangeTransaction = Integer.MIN_VALUE;
    public InteractionHand itemInUseHand = InteractionHand.MAIN_HAND;
    public long lastRiptide = 0;
    public boolean tryingToRiptide = false;
    public int slowedByUsingItemTransaction = Integer.MIN_VALUE;
    public final AtomicInteger metaUseSeq = new AtomicInteger();
    public final AtomicInteger clientUseSeq = new AtomicInteger();
    public volatile boolean receivedMetaTrueSinceUse = false;
    public ItemType lastSentMainHandType;
    public int lastSentMainHandSlot = -1;
    public ItemType lastSentOffHandType;
    private volatile @Nullable ScheduledFuture<?> pendingMetaTimeoutFuture;
    private volatile @Nullable ScheduledFuture<?> pendingUseAntiStickFuture;
    public boolean receivedSteerVehicle = false;
    // This works on 1.8 only
    public boolean didLastLastMovementIncludePosition = false;
    public boolean didLastMovementIncludePosition = false;
    // This works on 1.21.2+ only
    public boolean didSendMovementBeforeTickEnd = false;
    public KnownInput knownInput = KnownInput.DEFAULT;
    public Vector3d lastClaimedPosition = Vector3d.zero();
    public float lastHealth, lastSaturation;
    public int lastFood;
    public boolean lastServerTransWasValid = false;
    @Getter
    private volatile int slowedByUsingItemSlot = Integer.MIN_VALUE;
    public boolean sendingBundlePacket;
    public boolean showsDeathScreen = true;
    // Send-side world state updated synchronously on JOIN_GAME/RESPAWN to avoid double-RESPAWN lag races
    public @Nullable String serverWorldName;
    public @Nullable DimensionType serverDimensionType;

    // If true, the player's rotation was forced to the horse's rotation only on 1.13-
    public boolean horseInteractCausedForcedRotation = false;

    public void setSlowedByUsingItem(boolean slowedByUsingItem) {
        slowedByUsingItemSlot = slowedByUsingItem ? lastSlotSelected : Integer.MIN_VALUE;
    }

    public boolean isSlowedByUsingItem() {
        return slowedByUsingItemSlot != Integer.MIN_VALUE;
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

    public void resetItemUseState() {
        setSlowedByUsingItem(false);
        nextMetaUseSeq();
        nextClientUseSeq();
    }
}
