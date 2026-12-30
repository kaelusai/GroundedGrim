package ac.grim.grimac.utils.latency;

import ac.grim.grimac.player.GrimPlayer;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.floats.FloatList;

final class SprintingAttributeTracker {
    private final GrimPlayer player;
    private final CompensatedEntities entities;
    // Sprinting again right before an update without the bonus loses it, right after one keeps it, and we don't see which one it was
    private boolean isSprintingAttributeUnknown;
    private boolean wasSpeedUpdated;
    private boolean didUpdateHaveBonus;
    private int pendingMetaSprintTrue;
    private int pendingMetaSprintFalse;
    private boolean confirmedMetaSprintTrue;
    private boolean confirmedMetaSprintFalse;
    private boolean pendingSprintAction;
    // Client can tick between a transaction and the attribute update behind it
    private final FloatList speedsBeforeUpdate = new FloatArrayList();
    private final FloatList possibleSpeeds = new FloatArrayList();

    SprintingAttributeTracker(GrimPlayer player, CompensatedEntities entities) {
        this.player = player;
        this.entities = entities;
    }

    void markSprintActionReceived() {
        pendingSprintAction = true;
    }

    void startServerMetadata(boolean isSprinting) {
        flushPendingSilentSprintTick();
        wasSpeedUpdated = false;
        if (isSprinting) {
            pendingMetaSprintTrue++;
        } else {
            pendingMetaSprintFalse++;
        }
    }

    void confirmServerMetadata(boolean isSprinting) {
        flushPendingSilentSprintTick();
        if (isSprinting) {
            if (pendingMetaSprintTrue > 0) pendingMetaSprintTrue--;
            confirmedMetaSprintTrue = true;
        } else {
            if (pendingMetaSprintFalse > 0) pendingMetaSprintFalse--;
            confirmedMetaSprintFalse = true;
        }
    }

    void flushPendingSilentSprintTick() {
        if (pendingSprintAction && player.canSkipTicks() && !player.inVehicle()) {
            tick();
            player.lastSprinting = player.isSprinting;
            player.lastSprintingForSpeed = player.isSprinting;
        }
    }

    void setAttribute(boolean enabled) {
        final boolean isChange = isSprintingAttributeUnknown || entities.hasSprintingAttributeEnabled != enabled;
        final boolean didServerChangeSprinting = player.lastSprinting != player.lastSprintingForSpeed;
        final boolean isUpdateDifferent = !speedsBeforeUpdate.isEmpty() && didUpdateHaveBonus != enabled;
        isSprintingAttributeUnknown = isChange && didServerChangeSprinting || isUpdateDifferent;
        entities.hasSprintingAttributeEnabled = enabled;
    }

    void removeAttribute() {
        isSprintingAttributeUnknown = false;
        entities.hasSprintingAttributeEnabled = false;
        confirmedMetaSprintTrue = false;
        confirmedMetaSprintFalse = false;
        wasSpeedUpdated = false;
        pendingSprintAction = false;
    }

    void tick() {
        final boolean couldBeTrue = player.lastSprintingForSpeed || pendingMetaSprintTrue > 0 || confirmedMetaSprintTrue;
        final boolean couldBeFalse = !player.lastSprintingForSpeed || pendingMetaSprintFalse > 0 || confirmedMetaSprintFalse;
        confirmedMetaSprintTrue = false;
        confirmedMetaSprintFalse = false;
        pendingSprintAction = false;

        final boolean canCallSet = player.isSprinting ? couldBeFalse : couldBeTrue;
        final boolean canSkipSet = player.isSprinting ? couldBeTrue : couldBeFalse;

        if (wasSpeedUpdated && didUpdateHaveBonus == player.isSprinting && entities.hasSprintingAttributeEnabled == player.isSprinting) {
            isSprintingAttributeUnknown = false;
        } else if (canCallSet) {
            final boolean isChange = isSprintingAttributeUnknown || entities.hasSprintingAttributeEnabled != player.isSprinting;
            final boolean isUpdateDifferent = !speedsBeforeUpdate.isEmpty() && didUpdateHaveBonus != player.isSprinting;
            isSprintingAttributeUnknown = isChange && canSkipSet || isUpdateDifferent;
            entities.hasSprintingAttributeEnabled = player.isSprinting;
        }
        wasSpeedUpdated = false;
    }

    void confirmSpeedUpdate() {
        flushPendingSilentSprintTick();
        speedsBeforeUpdate.clear();
    }

    void onMovementSpeedUpdate(boolean found) {
        final FloatList speeds = getPossiblePlayerSpeeds();
        speedsBeforeUpdate.clear();
        speedsBeforeUpdate.addAll(speeds);
        entities.hasSprintingAttributeEnabled = found;
        isSprintingAttributeUnknown = found != player.isSprinting;
        wasSpeedUpdated = true;
        didUpdateHaveBonus = found;
    }

    FloatList getPossiblePlayerSpeeds() {
        possibleSpeeds.clear();
        possibleSpeeds.addAll(speedsBeforeUpdate);
        addPossibleSpeed(entities.getPlayerSpeed(entities.hasSprintingAttributeEnabled));
        if (isSprintingAttributeUnknown) {
            addPossibleSpeed(entities.getPlayerSpeed(!entities.hasSprintingAttributeEnabled));
        }
        return possibleSpeeds;
    }

    private void addPossibleSpeed(float speed) {
        if (!possibleSpeeds.contains(speed)) possibleSpeeds.add(speed);
    }
}
