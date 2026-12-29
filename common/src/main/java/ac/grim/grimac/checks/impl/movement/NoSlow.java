package ac.grim.grimac.checks.impl.movement;

import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.checks.Check;
import ac.grim.grimac.checks.CheckData;
import ac.grim.grimac.checks.impl.verbose.VerboseCodecs;
import ac.grim.grimac.checks.type.PostPredictionListener;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.anticheat.update.PositionUpdate;
import ac.grim.grimac.utils.anticheat.update.PredictionComplete;
import ac.grim.grimac.utils.math.GrimMath;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@CheckData(name = "NoSlow", stableKey = "grim.movement.noslow", description = "Was not slowed while using an item", setback = 1)
public class NoSlow extends Check implements PostPredictionListener {
    private static final Verbose V = Verbose.of(
            "eff={offset} gain={stdnum} r={stdnum} buf={stdnum} item={item} hand={hand}");

    private static final double DEFAULT_THRESHOLD = 0.001;
    private static final double GAIN_FLOOR = 0.008;
    private static final double MAX_TICK_GAIN = 0.85;
    private static final double BUFFER_MAX = 2.5;
    private static final double BUFFER_THRESHOLD = 1.6;
    private static final double CLEAN_DECAY = 0.05;
    private static final double UNSLOWED_DECAY = 0.10;
    private static final double RESET_BUFFER_CLAMP = 0.8;
    private static final int FLAG_COOLDOWN_TICKS = 3;
    private static final double LEGACY_DEFAULT_GAIN = 0.0784;

    // Read by PacketPlayerDigging.
    public boolean didSlotChangeLastTick;
    // Config fields must NOT have subclass initializers because Check.<init> runs onReload() first.
    private double offsetToFlag;
    // Retained for reflection access in PacketSelfMetadataListenerTest.
    @SuppressWarnings("unused")
    private double bestOffset;
    private double buffer;
    private double pendingEff;
    private double pendingGain;
    private boolean hasSample;
    private int flagCooldownTicks;
    private boolean dirtyLastTick;

    public NoSlow(GrimPlayer player) {
        super(player);
    }

    @Override
    public void onPredictionComplete(final PredictionComplete predictionComplete) {
        final double eff = hasSample ? pendingEff : 0.0;
        final double gain = hasSample ? pendingGain : 0.0;
        resetPerTickState();

        if (!predictionComplete.isChecked()) {
            return;
        }
        if (player.inVehicle() || player.isGliding || player.wasGliding) {
            return;
        }

        PositionUpdate data = predictionComplete.getData();
        if (data != null) {
            if (data.isTeleport()) {
                clampBufferOnReset();
                return;
            }
            if (!isCurrentChunkLoaded()) {
                return;
            }
        }

        if (player.getSetbackTeleportUtil() != null && player.getSetbackTeleportUtil().shouldBlockMovement()) {
            return;
        }

        if (flagCooldownTicks > 0) {
            flagCooldownTicks--;
        }

        if (!player.packetStateData.isSlowedByUsingItem()) {
            buffer = Math.max(0.0, buffer - UNSLOWED_DECAY);
            return;
        }

        double ratio = computeRatio(eff, gain, offsetToFlag);
        if (ratio > 0.0) {
            dirtyLastTick = true;
            buffer = Math.min(buffer + Math.min(ratio, MAX_TICK_GAIN), BUFFER_MAX);
            if (buffer > BUFFER_THRESHOLD) {
                handleThresholdExceeded(eff, gain, ratio);
            }
        } else {
            buffer = Math.max(0.0, buffer - CLEAN_DECAY);
            reward();
        }
    }

    public void handlePredictionAnalysis(double eff, double gain) {
        double clampedEff = Math.max(0.0, eff);
        double clampedGain = Math.max(0.0, gain);
        if (!hasSample || clampedEff < pendingEff) {
            pendingEff = clampedEff;
            pendingGain = clampedGain;
            hasSample = true;
        }
    }

    public void handlePredictionAnalysis(double offset) {
        handlePredictionAnalysis(offset, LEGACY_DEFAULT_GAIN);
    }

    public void clampBufferOnReset() {
        buffer = Math.min(buffer, RESET_BUFFER_CLAMP);
        dirtyLastTick = false;
    }

    public boolean wasDirtyLastTick() {
        return dirtyLastTick;
    }

    public double getBuffer() {
        return buffer;
    }

    @Override
    public void onReload(@NotNull ConfigManager config) {
        offsetToFlag = config.getDoubleElse(getConfigName() + ".threshold", DEFAULT_THRESHOLD);
    }

    static double computeRatio(double eff, double gain, double threshold) {
        double excess = eff - threshold;
        if (excess <= 0.0) {
            return 0.0;
        }
        double denom = Math.max(gain, GAIN_FLOOR);
        return Math.min(1.0, excess / denom);
    }

    private void handleThresholdExceeded(double eff, double gain, double ratio) {
        if (flagCooldownTicks == 0) {
            if (reportViolation(eff, gain, ratio)) {
                flagCooldownTicks = FLAG_COOLDOWN_TICKS;
                if (shouldSetback()) {
                    buffer = Math.min(buffer, RESET_BUFFER_CLAMP);
                }
            }
        } else if (setbackIfAboveSetbackVL()) {
            buffer = Math.min(buffer, RESET_BUFFER_CLAMP);
        }
    }

    private boolean reportViolation(double eff, double gain, double ratio) {
        if (verbose() == null) {
            return flagAndAlertWithSetback();
        }
        InteractionHand hand = player.packetStateData.getItemInUseHand();
        int itemId = resolveItemId(hand);
        return flagWithSetback(V.write(verbose())
                .f64(eff)
                .f64(gain)
                .f64(ratio)
                .f64(buffer)
                .sint(itemId)
                .uint(VerboseCodecs.enumId(hand)));
    }

    private int resolveItemId(@Nullable InteractionHand hand) {
        if (player.inventory == null || hand == null) {
            return -1;
        }
        ItemStack stack = player.inventory.getItemInHand(hand);
        if (stack == null || stack.getType() == null) {
            return -1;
        }
        return VerboseCodecs.item(stack.getType(), player.getClientVersion());
    }

    private boolean isCurrentChunkLoaded() {
        if (player.compensatedWorld == null) {
            return true;
        }
        int chunkX = GrimMath.floor(player.x) >> 4;
        int chunkZ = GrimMath.floor(player.z) >> 4;
        return player.compensatedWorld.isChunkLoaded(chunkX, chunkZ);
    }

    private void resetPerTickState() {
        pendingEff = 0.0;
        pendingGain = 0.0;
        hasSample = false;
        didSlotChangeLastTick = false;
        dirtyLastTick = false;
    }
}
