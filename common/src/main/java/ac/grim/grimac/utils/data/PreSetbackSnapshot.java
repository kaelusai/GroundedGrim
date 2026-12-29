package ac.grim.grimac.utils.data;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.enums.FluidTag;
import ac.grim.grimac.utils.enums.Pose;
import org.jetbrains.annotations.Nullable;

/**
 * Vanilla-preserved player state captured at the last safe position before a Grim setback.
 * Restored on Grim setback accept so blocked spoofed ticks cannot leak cobweb, fluid, pose, or ground state.
 */
public record PreSetbackSnapshot(
        IndexedVector3d stuckSpeedMultiplier,
        IndexedVector3d lastStuckSpeedMultiplier,
        boolean wasAffectedByStuckSpeed,
        boolean wasTouchingWater,
        boolean wasWasTouchingWater,
        boolean wasTouchingLava,
        boolean wasEyeInWater,
        @Nullable FluidTag fluidOnEyes,
        double fallDistance,
        Pose pose,
        boolean onGround,
        boolean lastOnGround
) {
    public static PreSetbackSnapshot capture(GrimPlayer player) {
        return new PreSetbackSnapshot(
                player.stuckSpeedMultiplier,
                player.lastStuckSpeedMultiplier,
                player.uncertaintyHandler != null && player.uncertaintyHandler.wasAffectedByStuckSpeed(),
                player.wasTouchingWater,
                player.wasWasTouchingWater,
                player.wasTouchingLava,
                player.wasEyeInWater,
                player.fluidOnEyes,
                player.fallDistance,
                player.pose,
                player.onGround,
                player.lastOnGround
        );
    }

    public void restore(GrimPlayer player) {
        player.stuckSpeedMultiplier = stuckSpeedMultiplier;
        player.lastStuckSpeedMultiplier = lastStuckSpeedMultiplier;
        if (!wasAffectedByStuckSpeed && player.uncertaintyHandler != null) {
            player.uncertaintyHandler.lastStuckSpeedMultiplier.expire();
        }
        player.wasTouchingWater = wasTouchingWater;
        player.wasWasTouchingWater = wasWasTouchingWater;
        player.wasTouchingLava = wasTouchingLava;
        player.wasEyeInWater = wasEyeInWater;
        player.fluidOnEyes = fluidOnEyes;
        player.fallDistance = fallDistance;
        if (pose != null) {
            player.pose = pose;
        }
        player.onGround = onGround;
        player.lastOnGround = lastOnGround;
    }
}
