package ac.grim.grimac.checks.impl.movement;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.api.world.PlatformWorld;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.math.Location;
import ac.grim.grimac.utils.nmsutil.GetBoundingBox;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.util.Vector3d;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

final class StallDescentScheduler {
    private static final double MIN_TOLERANCE = 0.01;

    private StallDescentScheduler() {
    }

    static @Nullable StallDescentTicket schedule(GrimPlayer player, StallDescentEngine.ScheduleRequest request,
                                                 IntSupplier currentWorldEpoch, BooleanSupplier atomicGate) {
        PlatformPlayer platformPlayer = player.platformPlayer;
        if (platformPlayer == null || request.result() == null || request.result().destination() == null) {
            return null;
        }

        SimpleCollisionBox startBox = GetBoundingBox.getPlayerBoundingBox(
                player, request.startPos().x, request.startPos().y, request.startPos().z);
        StallBlockSnapshot snapshot = StallBlockSnapshot.capture(
                player, startBox, request.result().destination(),
                request.result().hitGround(), request.result().safeFluidOrStuckLanding());
        double toleranceSquared = Math.pow(
                Math.max(player.getMovementThreshold(), MIN_TOLERANCE) + SimpleCollisionBox.COLLISION_EPSILON, 2);

        StallDescentTicket ticket = new StallDescentTicket(request, snapshot, player.yaw, player.pitch, toleranceSquared);
        GrimAPI.INSTANCE.getScheduler().getEntityScheduler().execute(
                platformPlayer,
                GrimAPI.INSTANCE.getGrimPlugin(),
                () -> executeOnEntityThread(platformPlayer, ticket, currentWorldEpoch, atomicGate),
                null,
                0);
        return ticket;
    }

    private static void executeOnEntityThread(PlatformPlayer platformPlayer, StallDescentTicket ticket,
                                              IntSupplier currentWorldEpoch, BooleanSupplier atomicGate) {
        if (ticket.isCancelled() || currentWorldEpoch.getAsInt() != ticket.expectedWorldEpoch()) return;
        if (!atomicGate.getAsBoolean()) return;
        if (!platformPlayer.isOnline() || platformPlayer.isDead() || platformPlayer.isFlying()
                || platformPlayer.getVehicle() != null || platformPlayer.getGameMode() == GameMode.SPECTATOR) {
            return;
        }

        PlatformWorld world = platformPlayer.getWorld();
        if (world == null) return;

        Vector3d serverPos = platformPlayer.getPosition();
        if (serverPos == null || !ticket.matchesServerPosition(serverPos)) return;

        StallBlockSnapshot.MatchResult match = ticket.snapshot().verify(world, platformPlayer);
        if (match != StallBlockSnapshot.MatchResult.MATCH) {
            if (match == StallBlockSnapshot.MatchResult.FLOOR_CHANGED && ticket.onFloorAborted() != null) {
                ticket.onFloorAborted().run();
            }
            return;
        }

        float priorFall = platformPlayer.getFallDistance();
        Location destination = new Location(world, ticket.destination().x, ticket.destination().y,
                ticket.destination().z, ticket.yaw(), ticket.pitch());
        CompletableFuture<Boolean> future = platformPlayer.teleportAsync(destination);
        if (future == null) return;

        double drop = Math.max(0.0, ticket.start().y - ticket.destination().y);
        if (future.isDone()) {
            Boolean ok;
            try {
                ok = future.getNow(Boolean.FALSE);
            } catch (RuntimeException ignored) {
                return;
            }
            if (Boolean.TRUE.equals(ok)) {
                applyFallPolicy(platformPlayer, ticket, priorFall, drop);
            }
            return;
        }

        future.thenAccept(ok -> {
            if (!Boolean.TRUE.equals(ok)) return;
            GrimAPI.INSTANCE.getScheduler().getEntityScheduler().execute(
                    platformPlayer,
                    GrimAPI.INSTANCE.getGrimPlugin(),
                    () -> applyFallPolicy(platformPlayer, ticket, priorFall, drop),
                    null,
                    0);
        });
    }

    private static void applyFallPolicy(PlatformPlayer platformPlayer, StallDescentTicket ticket,
                                        float priorFall, double drop) {
        if (!platformPlayer.isOnline() || platformPlayer.isDead()) return;
        if (ticket.policy() == FallDistancePolicy.ACCRUE_FALL) {
            if (!ticket.safeFluidOrStuckLanding()) {
                platformPlayer.setFallDistance(Math.max(platformPlayer.getFallDistance(), priorFall) + (float) drop);
            }
            return;
        }

        // ELYTRA_ANTI_MACE: accrue fall on ground impact or any fall exceeding 3.0 blocks to prevent free NoFall.
        if (ticket.hitGround() || priorFall + drop > 3.0) {
            if (!ticket.safeFluidOrStuckLanding()) {
                platformPlayer.setFallDistance(Math.max(platformPlayer.getFallDistance(), priorFall) + (float) drop);
                return;
            }
            platformPlayer.resetFallDistance();
            if (ticket.onFallDistanceReset() != null) {
                ticket.onFallDistanceReset().run();
            }
            return;
        }

        platformPlayer.resetFallDistance();
        if (ticket.onFallDistanceReset() != null) {
            ticket.onFallDistanceReset().run();
        }
    }
}
