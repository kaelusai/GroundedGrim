package ac.grim.grimac.checks.impl.movement;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;

public final class StallDebtTracker {
    private static final double MIN_REAL_DISTANCE_SQ = 0.01 * 0.01;
    private static final long INBOUND_STEP_MS = 250L;
    private static final int REQUIRED_INBOUND_TICKS = 3;

    private long lastTickMs;
    private long lastSimMs;
    private boolean hasSimmed;
    private long lastRealMoveMs;
    private long stallDebtMs;
    private int stallStartTx;
    private boolean stallTxArmed;
    private int inboundTicksDuringStall;
    private long lastInboundTickMs;
    private boolean hadActiveStall;
    private boolean hasAnchor;
    private double anchorX;
    private double anchorY;
    private double anchorZ;

    public void ensureInitialized(long now) {
        if (lastTickMs == 0L) {
            lastTickMs = now;
            lastRealMoveMs = now;
        }
    }

    public boolean tryBeginSimTick(long now) {
        if (hasSimmed && now - lastSimMs < 50L) return false;
        hasSimmed = true;
        lastSimMs = now;
        return true;
    }

    public boolean onPosition(double x, double y, double z, long now, AirStuckConfig cfg) {
        return onPosition(x, y, z, now, cfg.maxMs(), cfg.moveCreditMs());
    }

    public boolean onPosition(double x, double y, double z, long now, int maxMs, int moveCreditMs) {
        if (!hasAnchor) {
            setAnchor(x, y, z);
            return false;
        }
        double dx = x - anchorX;
        double dy = y - anchorY;
        double dz = z - anchorZ;
        if (dx * dx + dy * dy + dz * dz <= MIN_REAL_DISTANCE_SQ) return false;

        long dt = Math.max(0L, now - lastTickMs);
        stallDebtMs = Math.min((long) maxMs * 2L, stallDebtMs + dt);
        stallDebtMs = Math.max(0L, stallDebtMs - moveCreditMs);
        lastTickMs = now;
        if (stallDebtMs == 0L) {
            lastRealMoveMs = now;
            inboundTicksDuringStall = 0;
            lastInboundTickMs = 0L;
            stallTxArmed = false;
            hadActiveStall = false;
        } else if (Math.abs(dy) >= 0.05) {
            lastRealMoveMs = now;
        }
        setAnchor(x, y, z);
        return stallDebtMs == 0L || dy < -0.5;
    }

    public boolean recordInbound(PacketTypeCommon type, long now, int lastTxReceived) {
        if (now - lastRealMoveMs < INBOUND_STEP_MS) return false;
        if (inboundTicksDuringStall > 0 && now - lastInboundTickMs < INBOUND_STEP_MS) return false;
        if (stallTxArmed
                && (type == PacketType.Play.Client.PONG || type == PacketType.Play.Client.WINDOW_CONFIRMATION)
                && lastTxReceived < stallStartTx) {
            return false;
        }
        inboundTicksDuringStall++;
        lastInboundTickMs = now;
        return inboundTicksDuringStall == REQUIRED_INBOUND_TICKS;
    }

    public void pauseAt(long now) {
        lastTickMs = now;
    }

    public long accrue(long now, int maxMs, int lastTxSent) {
        long dt = Math.max(0L, now - lastTickMs);
        lastTickMs = now;
        if (!stallTxArmed && dt > 0L) {
            stallStartTx = lastTxSent;
            stallTxArmed = true;
        }
        stallDebtMs = Math.min((long) maxMs * 2L, stallDebtMs + dt);
        return stallDebtMs;
    }

    public boolean hasInboundProof() {
        return inboundTicksDuringStall >= REQUIRED_INBOUND_TICKS;
    }

    public long stallDebtMs() {
        return stallDebtMs;
    }

    public boolean hadActiveStall() {
        return hadActiveStall;
    }

    public void markActiveStall() {
        hadActiveStall = true;
    }

    public boolean hasAnchor() {
        return hasAnchor;
    }

    public double anchorY() {
        return anchorY;
    }

    public double anchorDistanceSquared(double x, double y, double z) {
        double dx = x - anchorX;
        double dy = y - anchorY;
        double dz = z - anchorZ;
        return dx * dx + dy * dy + dz * dz;
    }

    public void syncAnchor(double x, double y, double z) {
        setAnchor(x, y, z);
    }

    public void reset(long now) {
        stallDebtMs = 0L;
        lastTickMs = now;
        lastRealMoveMs = now;
        inboundTicksDuringStall = 0;
        lastInboundTickMs = 0L;
        stallTxArmed = false;
        hadActiveStall = false;
        hasAnchor = false;
    }

    private void setAnchor(double x, double y, double z) {
        anchorX = x;
        anchorY = y;
        anchorZ = z;
        hasAnchor = true;
    }
}
