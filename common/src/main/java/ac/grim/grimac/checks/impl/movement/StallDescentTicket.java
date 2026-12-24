package ac.grim.grimac.checks.impl.movement;

import com.github.retrooper.packetevents.util.Vector3d;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicBoolean;

public final class StallDescentTicket {
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final int expectedWorldEpoch;
    private final Vector3d start;
    private final @Nullable Vector3d alternateServerStart;
    private final Vector3d destination;
    private final boolean hitGround;
    private final boolean safeFluidOrStuckLanding;
    private final float yaw;
    private final float pitch;
    private final double toleranceSquared;
    private final FallDistancePolicy policy;
    private final StallBlockSnapshot snapshot;
    private final @Nullable Runnable onFallDistanceReset;
    private final @Nullable Runnable onFloorAborted;

    StallDescentTicket(StallDescentEngine.ScheduleRequest request, StallBlockSnapshot snapshot,
                       float yaw, float pitch, double toleranceSquared) {
        this.expectedWorldEpoch = request.expectedWorldEpoch();
        this.start = request.startPos();
        this.alternateServerStart = request.alternateServerStart();
        this.destination = request.result().destination();
        this.hitGround = request.result().hitGround();
        this.safeFluidOrStuckLanding = request.result().safeFluidOrStuckLanding();
        this.yaw = yaw;
        this.pitch = pitch;
        this.toleranceSquared = toleranceSquared;
        this.policy = request.policy();
        this.snapshot = snapshot;
        this.onFallDistanceReset = request.onFallDistanceReset();
        this.onFloorAborted = request.onFloorAborted();
    }

    public void cancel() {
        cancelled.set(true);
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    public int expectedWorldEpoch() {
        return expectedWorldEpoch;
    }

    public Vector3d start() {
        return start;
    }

    public boolean matchesServerPosition(Vector3d serverPos) {
        if (start.distanceSquared(serverPos) <= toleranceSquared) return true;
        return alternateServerStart != null && alternateServerStart.distanceSquared(serverPos) <= toleranceSquared;
    }

    public Vector3d destination() {
        return destination;
    }

    public boolean hitGround() {
        return hitGround;
    }

    public boolean safeFluidOrStuckLanding() {
        return safeFluidOrStuckLanding;
    }

    public float yaw() {
        return yaw;
    }

    public float pitch() {
        return pitch;
    }

    public double toleranceSquared() {
        return toleranceSquared;
    }

    public FallDistancePolicy policy() {
        return policy;
    }

    public StallBlockSnapshot snapshot() {
        return snapshot;
    }

    public @Nullable Runnable onFallDistanceReset() {
        return onFallDistanceReset;
    }

    public @Nullable Runnable onFloorAborted() {
        return onFloorAborted;
    }
}
