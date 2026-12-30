package ac.grim.grimac.manager;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.api.event.events.GrimPlayerSetbackEvent;
import ac.grim.grimac.api.event.events.GrimTeleportEvent;
import ac.grim.grimac.checks.GrimProcessor;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsN;
import ac.grim.grimac.checks.impl.misc.PacketLogger;
import ac.grim.grimac.checks.impl.movement.NoSlow;
import ac.grim.grimac.checks.impl.prediction.Phase;
import ac.grim.grimac.checks.type.PostPredictionListener;
import ac.grim.grimac.platform.api.entity.GrimEntity;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.predictions.PredictionEngine;
import ac.grim.grimac.predictionengine.predictions.PredictionEngineNormal;
import ac.grim.grimac.predictionengine.predictions.PredictionEngineWater;
import ac.grim.grimac.utils.anticheat.update.PredictionComplete;
import ac.grim.grimac.utils.chunks.Column;
import ac.grim.grimac.utils.collisions.CollisionData;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.*;
import ac.grim.grimac.utils.enums.Pose;
import ac.grim.grimac.utils.math.GrimMath;
import ac.grim.grimac.utils.math.Location;
import ac.grim.grimac.utils.math.Vector3dm;
import ac.grim.grimac.utils.math.VectorUtils;
import ac.grim.grimac.utils.nmsutil.BlockProperties;
import ac.grim.grimac.utils.nmsutil.CollisionQueryAbortedException;
import ac.grim.grimac.utils.nmsutil.Collisions;
import ac.grim.grimac.utils.nmsutil.GetBoundingBox;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientClientTickEnd;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerPosition;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAttachEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;

public class SetbackTeleportUtil extends GrimProcessor implements PostPredictionListener {
    private static final int MAX_SPAWN_POSITION_ATTEMPTS = 5;

    // Sync to netty
    public final ConcurrentLinkedQueue<TeleportData> pendingTeleports = new ConcurrentLinkedQueue<>();
    private final Random random = new Random();
    private static final GrimTeleportEvent.Channel TELEPORT_CHANNEL = GrimAPI.INSTANCE.getEventBus().get(GrimTeleportEvent.class);
    private static final GrimPlayerSetbackEvent.Channel PLAYER_SETBACK_CHANNEL = GrimAPI.INSTANCE.getEventBus().get(GrimPlayerSetbackEvent.class);
    // Sync to netty, a player MUST accept a teleport to spawn into the world
    private double safePositionThreshold = 0.001;

    // A teleport is used to end the loading screen.  Some cheats pretend to never end the loading screen
    // in an attempt to disable the anticheat.  Be careful.
    // We fix this by blocking serverbound movements until the player is out of the loading screen.
    public volatile boolean hasAcceptedSpawnTeleport = false;
    // Was there a ghost block that forces us to block offsets until the player accepts their teleport?
    public boolean blockOffsets = false;
    public SetbackPosWithVector lastKnownGoodPosition;
    // Are we currently sending setback stuff?
    public boolean isSendingSetback = false;
    public int cheatVehicleInterpolationDelay = 0;
    // This required setback data is the head of the teleport.
    // It is set by both bukkit and netty due to going on the bukkit thread to setback players
    @Getter
    private SetBackData requiredSetBack = null;
    @Getter
    private boolean firstPositionSent;
    private volatile WrapperPlayServerPlayerPositionAndLook deferredSpawn;
    private long lastWorldResync = 0;
    private final SetbackGravityStepper gravityStepper = new SetbackGravityStepper();
    private PreSetbackSnapshot lastSafeSnapshot;

    public SetbackTeleportUtil(GrimPlayer player) {
        super(player);
    }

    @Override
    public void onPredictionComplete(final PredictionComplete predictionComplete) {
        // Old-world movement must not create a safe position between respawn and the next teleport.
        if (!hasAcceptedSpawnTeleport && lastKnownGoodPosition == null) return;

        // Grab friction now when we know player on ground and other variables
        Vector3dm afterTickFriction = player.clientVelocity.clone();

        if ((player.isGliding || player.wasGliding) && afterTickFriction.length() > 4.0) {
            double scale = 4.0 / afterTickFriction.length();
            afterTickFriction.multiply(scale);
        }

        // We must first check if the player has accepted their setback
        // If the setback isn't complete, then this position is illegitimate
        NoSlow noSlow = player.checkManager != null ? player.checkManager.getNoSlow() : null;
        if (predictionComplete.getData() != null && (predictionComplete.getData().isTeleport() || predictionComplete.getData().getSetback() != null)) {
            if (noSlow != null) {
                noSlow.clampBufferOnReset();
            }
        }

        if (predictionComplete.getData().getSetback() != null) {
            // The player needs to now wait for their vehicle to go into the right place before getting back in
            if (cheatVehicleInterpolationDelay > 0) cheatVehicleInterpolationDelay = 10;
            // Teleport, let velocity be reset
            lastKnownGoodPosition = new SetbackPosWithVector(new Vector3d(player.x, player.y, player.z), afterTickFriction);
            lastSafeSnapshot = PreSetbackSnapshot.capture(player);
        } else if (requiredSetBack == null || requiredSetBack.isComplete()) {
            cheatVehicleInterpolationDelay--;

            if (!blockOffsets) {
                double offset = predictionComplete.getOffset();
                boolean noSlowDirty = noSlow != null && noSlow.wasDirtyLastTick();
                Phase phase = player.checkManager != null ? player.checkManager.get(Phase.class) : null;
                boolean phaseDirty = phase != null && phase.wasDirtyLastTick();

                if (offset < safePositionThreshold && !noSlowDirty && !phaseDirty) {
                    lastKnownGoodPosition = new SetbackPosWithVector(
                        new Vector3d(player.x, player.y, player.z), afterTickFriction);
                    lastSafeSnapshot = PreSetbackSnapshot.capture(player);
                    gravityStepper.onValidMove(player);
                } else if (lastKnownGoodPosition != null) {
                    lastKnownGoodPosition = gravityStepper.stepSingleTick(player, lastKnownGoodPosition);
                }
            }
        }

        if (requiredSetBack != null) requiredSetBack.tick();
    }

    @Override
    public void onReload(ac.grim.grimac.api.config.ConfigManager config) {
        safePositionThreshold = config.getDoubleElse("Simulation.threshold", 0.001);
    }

    public void revertSafePositionTo(double x, double y, double z) {
        this.lastKnownGoodPosition = new SetbackPosWithVector(new Vector3d(x, y, z), new Vector3dm());
        this.lastSafeSnapshot = null;
    }

    public void revertSafePositionIfInsideBlock(Vector3i blockPos, WrappedBlockState state,
                                                double fallbackX, double fallbackY, double fallbackZ) {
        if (lastKnownGoodPosition == null) return;
        Vector3d pos = lastKnownGoodPosition.getPos();
        Pose safePose = lastSafeSnapshot != null && lastSafeSnapshot.pose() != null
                ? lastSafeSnapshot.pose() : player.pose;
        float width = Math.max(safePose.width, player.pose.width);
        float height = Math.max(safePose.height, player.pose.height);
        SimpleCollisionBox safeBB = GetBoundingBox.getBoundingBoxFromPosAndSize(player, pos.getX(), pos.getY(), pos.getZ(), width, height);
        final double lastY = player.lastY;
        player.lastY = pos.getY();
        boolean collides;
        try {
            collides = CollisionData.getData(state.getType())
                    .getMovementCollisionBox(player, player.getClientVersion(), state, blockPos.getX(), blockPos.getY(), blockPos.getZ())
                    .isIntersected(safeBB);
        } finally {
            player.lastY = lastY;
        }
        if (collides) {
            revertSafePositionTo(fallbackX, fallbackY, fallbackZ);
        }
    }

    public boolean executeBlockRevertResync(double x, double y, double z) {
        if (player.gamemode == GameMode.SPECTATOR || player.disableGrim || player.inVehicle()) {
            return false;
        }
        if (requiredSetBack == null) return false;
        if (player.platformPlayer != null && player.noSetbackPermission) return false;
        if (isPendingSetback() && requiredSetBack.isPlugin()) return false;

        revertSafePositionTo(x, y, z);
        // Override pending non-plugin Grim setbacks so a player cannot trigger a Simulation setback past a reverted wall.
        blockMovementsUntilResync(false, true, true);
        return true;
    }

    public void executeForceResync() {
        if (player.gamemode == GameMode.SPECTATOR || player.disableGrim)
            return; // We don't care about spectators, they don't flag
        if (lastKnownGoodPosition == null) return; // Player hasn't spawned yet
        blockMovementsUntilResync(true, true);
    }

    public void executeNonSimulatingForceResync() {
        if (player.gamemode == GameMode.SPECTATOR || player.disableGrim)
            return; // We don't care about spectators, they don't flag
        if (lastKnownGoodPosition == null) return; // Player hasn't spawned yet
        blockMovementsUntilResync(false, true);
    }

    public void executeNonSimulatingSetback() {
        if (player.gamemode == GameMode.SPECTATOR || player.disableGrim)
            return; // We don't care about spectators, they don't flag
        if (lastKnownGoodPosition == null) return; // Player hasn't spawned yet
        blockMovementsUntilResync(false, false);
    }

    public boolean executeViolationSetback() {
        if (isExempt()) return false;
        blockMovementsUntilResync(true, false);
        return true;
    }

    public boolean executeSetbackToPosition(Vector3d targetPos) {
        if (isExempt()) return false;
        if (requiredSetBack == null) return false;
        if (player.platformPlayer != null && player.noSetbackPermission) return false;
        if (isPendingSetback()) return false;

        requiredSetBack.setPlugin(false);
        blockOffsets = true;

        SetBackData data = new SetBackData(
            new TeleportData(targetPos, 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH),
                             player.lastTransactionSent.get(), 0),
            player.yaw, player.pitch, null, player.inVehicle(), false);
        sendSetback(data);
        return true;
    }

    private boolean isExempt() {
        // Not exempting spectators here because timer check for spectators is actually valid.
        // Player hasn't spawned yet
        if (lastKnownGoodPosition == null) return true;
        // Setbacks aren't allowed
        if (player.disableGrim) return true;
        // Player has permission to cheat, permission not given to OP by default.
        return player.platformPlayer != null && player.noSetbackPermission;
    }

    private void simulateFriction(Vector3dm vector) {
        // We must always do this before simulating positions, as this is the last actual (safe) movement
        // We must not do this for knockback or explosions, as they are at the start of the tick
        if (player.wasTouchingWater) {
            PredictionEngineWater.staticVectorEndOfTick(player, vector, 0.8F, player.gravity, true);
        } else if (player.wasTouchingLava) {
            vector.multiply(0.5D);
            if (player.hasGravity)
                vector.add(0.0D, -player.gravity / 4.0D, 0.0D);
        } else if (player.isGliding) {
            double gravity = player.compensatedEntities.self.getAttributeValue(com.github.retrooper.packetevents.protocol.attribute.Attributes.GRAVITY);
            vector.multiply(0.95F, 0.98F, 0.95F); // moderate horizontal drag
            vector.setY(vector.getY() - gravity); // real gravity
        } else { // Gliding doesn't have friction, we handle it differently
            PredictionEngineNormal.staticVectorEndOfTick(player, vector); // Lava and normal movement
        }

        // Prevent abusing setbacks to move out of blocks like webs
        vector.multiply(player.stuckSpeedMultiplier);

        // stop 1.8 players from stepping onto 1.25 high blocks, because why not?
        new PredictionEngine().applyMovementThreshold(player, new HashSet<>(Collections.singletonList(new VectorData(vector, VectorData.VectorType.BestVelPicked))));
    }

    private void blockMovementsUntilResync(boolean simulateNextTickPosition, boolean isResync) {
        blockMovementsUntilResync(simulateNextTickPosition, isResync, false);
    }

    private void blockMovementsUntilResync(boolean simulateNextTickPosition, boolean isResync, boolean overrideGrimSetback) {
        if (requiredSetBack == null) return; // Hasn't spawned
        if (player.platformPlayer != null && player.noSetbackPermission)
            return; // The player has permission to cheat
        if (isPendingSetback() && (!overrideGrimSetback || requiredSetBack.isPlugin())) return; // Don't spam setbacks or clobber an in-flight plugin teleport
        requiredSetBack.setPlugin(false); // The player has illegal movement, block from vanilla ac override


        // Only let us full resync once every five seconds to prevent unneeded bukkit load
        if (System.currentTimeMillis() - lastWorldResync > 5 * 1000) {
            player.resyncPositions(player.boundingBox.copy().expand(1));
            lastWorldResync = System.currentTimeMillis();
        }

        Vector3dm clientVel = lastKnownGoodPosition.vector.clone();

        Pair<VelocityData, Vector3dm> futureKb = player.checkManager.getKnockbackHandler().getFutureKnockback();
        VelocityData futureExplosion = player.checkManager.getExplosionHandler().getFutureExplosion();
        boolean hasExternalVelocity = false;

        // Velocity sets
        // Don't let player reuse setback velocity
        if (futureKb.first() != null && !futureKb.first().isSetback) {
            clientVel = futureKb.second();
            hasExternalVelocity = true;
        }

        // Explosion adds
        if (futureExplosion != null && (futureKb.first() == null
                || (futureKb.first().transaction < futureExplosion.transaction && !futureKb.first().isSetback))) {
            clientVel.add(futureExplosion.vector);
            hasExternalVelocity = true;
        }

        Vector3d position = lastKnownGoodPosition.pos;

        SimpleCollisionBox oldBB = player.boundingBox;
        player.boundingBox = GetBoundingBox.getPlayerBoundingBox(player, position.getX(), position.getY(), position.getZ());

        boolean simulationAborted = false;
        try {
            // Mini prediction engine - simulate collisions
            if (simulateNextTickPosition) {
                Vector3dm collide = Collisions.collide(player, clientVel.getX(), clientVel.getY(), clientVel.getZ());

                position = position.withX(position.getX() + collide.getX());
                position = position.withY(position.getY() + collide.getY());
                // TODO: Is this even needed? Can't reproduce any phasing on vanilla 1.8 when being setback.
                if (player.getClientVersion().isOlderThan(ClientVersion.V_1_9)) {
                    // 1.8 players need the collision epsilon to not phase into blocks when being setback
                    // Due to simulation, this will not allow a flight bypass by sending a billion invalid movements
                    position = position.withY(position.getY() + SimpleCollisionBox.COLLISION_EPSILON);
                }
                position = position.withZ(position.getZ() + collide.getZ());

                if (clientVel.getX() != collide.getX()) {
                    clientVel.setX(BlockProperties.getVelocityAfterHorizontalCollision(player, clientVel.getX()));
                }
                if (clientVel.getY() != collide.getY()) {
                    clientVel.setY(BlockProperties.getVelocityAfterVerticalCollision(player, clientVel.getY(), collide.getY()));
                }
                if (clientVel.getZ() != collide.getZ()) {
                    clientVel.setZ(BlockProperties.getVelocityAfterHorizontalCollision(player, clientVel.getZ()));
                }

                simulateFriction(clientVel);
            }
        } catch (CollisionQueryAbortedException abort) {
            if (abort.isDisconnected()) {
                throw abort;
            }
            simulationAborted = true;
            clientVel = new Vector3dm();
        } finally {
            player.boundingBox = oldBB; // reset back to the new bounding box
        }

        if (hasAcceptedSpawnTeleport && !player.isFlying && !simulationAborted) {
            try {
                SetbackGravityStepper.StepResult stepped = gravityStepper.enforceAirSetbackChain(
                        player, position, clientVel, System.currentTimeMillis(),
                        hasExternalVelocity, simulateNextTickPosition);
                position = stepped.pos();
                clientVel = stepped.vel();
            } catch (CollisionQueryAbortedException abort) {
                if (abort.isDisconnected()) {
                    throw abort;
                }
                clientVel = null;
            }
        }

        if (!hasAcceptedSpawnTeleport || player.isFlying)
            clientVel = null; // if the player is flying or hasn't spawned... don't force kb

        // Something weird has occurred in the player's movement, block offsets until we resync
        if (isResync) {
            blockOffsets = true;
        }

        SetBackData data = new SetBackData(new TeleportData(position, 0, 0, null, RelativeFlag.YAW.or(RelativeFlag.PITCH), player.lastTransactionSent.get(), 0), player.yaw, player.pitch, clientVel, player.inVehicle(), false);
        sendSetback(data);
    }

    private boolean isOnGround(Vector3d position) {
        SimpleCollisionBox feet = GetBoundingBox.getBoundingBoxFromPosAndSize(player, position.getX(), position.getY(), position.getZ(), player.pose.width, 0);
        // Probe deeper than 1.8's +1e-7 setback epsilon so grounded 1.8 setbacks still detect floor support.
        double probe = 1e-6;

        List<SimpleCollisionBox> boxes = new ArrayList<>();
        try {
            Collisions.getCollisionBoxes(player, feet.copy().expandMin(0, -probe, 0), boxes, false);
        } catch (CollisionQueryAbortedException abort) {
            return false;
        }

        for (SimpleCollisionBox box : boxes) {
            if (box.collideY(feet, -probe) != -probe) {
                return true;
            }
        }

        return false;
    }

    private void sendSetback(SetBackData data) {
        isSendingSetback = true;
        Vector3d position = data.getTeleportData().getLocation();

        try {
            // Player is in a vehicle
            if (player.inVehicle()) {
                int vehicleId = player.getRidingVehicleId();
                if (player.compensatedEntities.serverPlayerVehicle != null) {
                    // Dismount player from vehicle
                    if (PacketEvents.getAPI().getServerManager().getVersion().isNewerThanOrEquals(ServerVersion.V_1_9)) {
                        player.user.sendPacket(new WrapperPlayServerSetPassengers(vehicleId, new int[2]));
                    } else {
                        player.user.sendPacket(new WrapperPlayServerAttachEntity(vehicleId, -1, false));
                    }

                    // Stop the player from being able to teleport vehicles and simply re-enter them to continue,
                    // therefore, teleport the entity
                    player.user.sendPacket(new WrapperPlayServerEntityTeleport(vehicleId, new Vector3d(position.getX(), position.getY(), position.getZ()), player.yaw % 360, 0, false));
                    player.getSetbackTeleportUtil().cheatVehicleInterpolationDelay = Integer.MAX_VALUE; // Set to max until player accepts the new position

                    // Make sure bukkit also knows the player got teleported out of their vehicle, can't do this async
                    GrimAPI.INSTANCE.getScheduler().getEntityScheduler().execute(player.platformPlayer, GrimAPI.INSTANCE.getGrimPlugin(), () -> {
                        if (player.platformPlayer != null) {
                            GrimEntity vehicle = player.platformPlayer.getVehicle();
                            if (vehicle != null) {
                                vehicle.eject();
                            }
                        }
                    }, null, 0);
                }
            }

            double y = position.getY();
            if (PacketEvents.getAPI().getServerManager().getVersion().isOlderThanOrEquals(ServerVersion.V_1_7_10)) {
                y += 1.62; // 1.7 teleport offset if grim ever supports 1.7 again
            }

            // Send a transaction now to make sure there's always transactions around teleport
            player.sendTransaction();

            // Min value is 10000000000000000000000000000000 in binary, this makes sure the number is always < 0
            int teleportId = random.nextInt() | Integer.MIN_VALUE;
            data.setPlugin(false);
            data.setOnGround(isOnGround(position));
            if (data.getPreSetbackSnapshot() == null) {
                data.setPreSetbackSnapshot(lastSafeSnapshot != null ? lastSafeSnapshot : PreSetbackSnapshot.capture(player));
            }
            data.getTeleportData().setTeleportId(teleportId);
            data.getTeleportData().setTransaction(player.lastTransactionSent.get());

            // Use provided transaction ID to make sure it can never desync, although there's no reason to do this
            addSentTeleport(new Location(null, position.getX(), y, position.getZ()),
                    null, data.getTeleportData().getTransaction(), RelativeFlag.YAW.or(RelativeFlag.PITCH), false, teleportId);
            // This must be done after setting the sent teleport, otherwise we lose velocity data
            requiredSetBack = data;
            if (data.getVelocity() != null) {
                this.lastKnownGoodPosition = new SetbackPosWithVector(position, data.getVelocity().clone());
            }
            // Send after tracking to fix race condition
            // 26.3+ kicks for a second position before CLIENT_TICK_END, so give the injected one its own client tick
            final Object channel = player.user.getChannel();
            final boolean ownTick = PacketEvents.getAPI().getServerManager().getVersion().isNewerThanOrEquals(ServerVersion.V_26_3);
            if (ownTick) PacketEvents.getAPI().getProtocolManager().receivePacketSilently(channel, new WrapperPlayClientClientTickEnd());
            PacketEvents.getAPI().getProtocolManager().receivePacketSilently(channel, new WrapperPlayClientPlayerPosition(new Vector3d(position.getX(), y, position.getZ()), data.isOnGround()));
            if (ownTick) PacketEvents.getAPI().getProtocolManager().receivePacketSilently(channel, new WrapperPlayClientClientTickEnd());
            PacketEvents.getAPI().getProtocolManager().sendPacketSilently(player.user.getChannel(), new WrapperPlayServerPlayerPositionAndLook(position.getX(), position.getY(), position.getZ(), 0, 0, data.getTeleportData().getFlags().getMask(), teleportId, false));
            PacketLogger packetLogger = player.checkManager != null ? player.checkManager.getPacketLogger() : null;
            if (packetLogger != null && packetLogger.isActive()) {
                packetLogger.logSilentSetback(position.getX(), position.getY(), position.getZ(), data.getTeleportData().getFlags().getFullMask(), teleportId);
            }
            // Dual fire: packet-level signal for anticheat compat (GrimTeleportEvent),
            // semantic signal for admin/observability consumers (GrimPlayerSetbackEvent).
            long now = System.currentTimeMillis();
            TELEPORT_CHANNEL.fire(player, teleportId, now);
            PLAYER_SETBACK_CHANNEL.fire(player, teleportId, position.getX(), position.getY(), position.getZ(), now);
            player.sendTransaction();

            if (data.getVelocity() != null && data.getVelocity().lengthSquared() > 0) {
                player.user.sendPacket(new WrapperPlayServerEntityVelocity(player.entityID, new Vector3d(data.getVelocity().getX(), data.getVelocity().getY(), data.getVelocity().getZ())));
            } else if (player.isGliding) {
                player.user.sendPacket(new WrapperPlayServerEntityVelocity(player.entityID, new Vector3d(0, 0, 0)));
            }
        } finally {
            isSendingSetback = false;
        }
    }

    /** Whether a position lands on a queued teleport's destination. Peek-only, safe from the netty thread. */
    public boolean matchesPendingTeleport(double x, double y, double z) {
        for (TeleportData teleport : pendingTeleports) {
            double trueX = (teleport.isRelativeX() ? player.x : 0) + teleport.getLocation().getX();
            double trueY = (teleport.isRelativeY() ? player.y : 0) + teleport.getLocation().getY();
            double trueZ = (teleport.isRelativeZ() ? player.z : 0) + teleport.getLocation().getZ();
            Vector3d clamped = VectorUtils.clampVector(new Vector3d(trueX, trueY, trueZ));
            double threshold = teleport.isRelativePos() ? player.getMovementThreshold() : 0;
            if (Math.abs(clamped.getX() - x) <= threshold
                    && Math.abs(clamped.getY() - y) <= 1e-7 + threshold
                    && Math.abs(clamped.getZ() - z) <= threshold) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param x - Player X position
     * @param y - Player Y position
     * @param z - Player Z position
     * @return - Whether the player has completed a teleport by being at this position
     */
    public TeleportAcceptData checkTeleportQueue(double x, double y, double z, float yaw, float pitch) {
        // Support teleports without teleport confirmations
        // If the player is in a vehicle when teleported, they will exit their vehicle
        TeleportAcceptData teleportData = new TeleportAcceptData();

        TeleportData teleportPos;
        while ((teleportPos = pendingTeleports.peek()) != null) {
            double trueTeleportX = (teleportPos.isRelativeX() ? player.x : 0) + teleportPos.getLocation().getX();
            double trueTeleportY = (teleportPos.isRelativeY() ? player.y : 0) + teleportPos.getLocation().getY();
            double trueTeleportZ = (teleportPos.isRelativeZ() ? player.z : 0) + teleportPos.getLocation().getZ();

            // There seems to be a version difference in teleports past 30 million... just clamp the vector
            Vector3d clamped = VectorUtils.clampVector(trueTeleportX, trueTeleportY, trueTeleportZ);
            double threshold = teleportPos.isRelativePos() ? player.getMovementThreshold() : 0;
            double yRoundingTolerance = player.getClientVersion().isOlderThan(ClientVersion.V_1_8) ? 1e-7 : 0; // 1.7 rounding
            boolean closeEnoughY = Math.abs(clamped.getY() - y) <= yRoundingTolerance + threshold;
            boolean correctRotations = teleportPos.isValidRotation(player.getClientVersion(), yaw, pitch);

            if (player.lastTransactionReceived.get() == teleportPos.getTransaction() && Math.abs(clamped.getX() - x) <= threshold && closeEnoughY && Math.abs(clamped.getZ() - z) <= threshold && correctRotations) {
                pendingTeleports.poll();
                hasAcceptedSpawnTeleport = true;
                blockOffsets = false;

                // Player has accepted their setback!
                // We can compare transactions to check if equals because each teleport gets its own transaction
                if (requiredSetBack != null && requiredSetBack.getTeleportData().getTransaction() == teleportPos.getTransaction()) {
                    teleportData.setSetback(requiredSetBack);
                    requiredSetBack.setComplete(true);
                }

                teleportData.setTeleportData(teleportPos);
                teleportData.setTeleport(true);
                break;
            } else if (player.lastTransactionReceived.get() > teleportPos.getTransaction()) {
                // The player ignored the teleport (and this teleport matters), resynchronize
                player.checkManager.get(BadPacketsN.class).flag();
                pendingTeleports.poll();
                // A newer server teleport owns requiredSetBack until it too is ignored.
                if (pendingTeleports.isEmpty() && requiredSetBack != null) {
                    requiredSetBack.setPlugin(false);
                    requiredSetBack = gravityStepper.advanceIgnoredSetback(player, requiredSetBack, System.currentTimeMillis());
                    sendSetback(requiredSetBack);
                }
                continue;
            }
            // No farther setbacks before the player's transaction
            break;
        }

        return teleportData;
    }

    /**
     * @param x - Player X position
     * @param y - Player Y position
     * @param z - Player Z position
     * @return - Whether the player has completed a teleport by being at this position
     */
    public boolean checkVehicleTeleportQueue(double x, double y, double z) {
        int lastTransaction = player.lastTransactionReceived.get();

        while (true) {
            IntToObjectPair<Vector3d> teleportPos = player.vehicleData.vehicleTeleports.peek();
            if (teleportPos == null) break;
            if (lastTransaction < teleportPos.first()) {
                break;
            }

            Vector3d position = teleportPos.second();
            if (position.getX() == x && position.getY() == y && position.getZ() == z) {
                player.vehicleData.vehicleTeleports.poll();

                return true;
            } else if (lastTransaction > teleportPos.first() + 1) {
                player.vehicleData.vehicleTeleports.poll();

                // Vehicles have terrible netcode so just ignore it if the teleport wasn't from us setting the player back
                // Players don't have to respond to vehicle teleports if they aren't controlling the entity anyways
                continue;
            }

            break;
        }

        return false;
    }

    /**
     * @return If the player is in a desync state and is waiting on information from the server
     */
    public boolean shouldBlockMovement() {
        // This is required to ensure protection from servers teleporting from CREATIVE to SURVIVAL
        // I should likely refactor
        return insideUnloadedChunk() || blockOffsets || (requiredSetBack != null && !requiredSetBack.isComplete());
    }

    private boolean isPendingSetback() {
        // Relative setbacks shouldn't count
        if (requiredSetBack != null && (requiredSetBack.getTeleportData().isRelativeX() || requiredSetBack.getTeleportData().isRelativeY() || requiredSetBack.getTeleportData().isRelativeZ())) {
            return false;
        }
        // The setback is not complete
        return requiredSetBack != null && !requiredSetBack.isComplete();
    }

    // Keep firstPositionSent across respawn. Only the initial login seeds Phase synchronously.
    public void resetForRespawn() {
        deferredSpawn = null;
        pendingTeleports.clear();
        player.vehicleData.vehicleTeleports.clear();
        recentTeleports.clear();
        requiredSetBack = null;
        lastKnownGoodPosition = null;
        hasAcceptedSpawnTeleport = false;
        resetGravityChain();
    }

    public void deferRelativeSpawn(WrapperPlayServerPlayerPositionAndLook teleport) {
        // Do not retain an event or its buffer across threads.
        var copy = new WrapperPlayServerPlayerPositionAndLook(teleport.getTeleportId(), teleport.getPosition(),
                teleport.getDeltaMovement(), teleport.getYaw(), teleport.getPitch(), teleport.getRelativeFlags());
        copy.setDismountVehicle(teleport.isDismountVehicle());
        deferredSpawn = copy;
        scheduleDeferredSpawn();
    }

    public void scheduleDeferredSpawn() {
        var packet = deferredSpawn;
        var entity = player.platformPlayer;
        if (packet == null || entity == null) return;
        resolveSpawn(packet, entity, MAX_SPAWN_POSITION_ATTEMPTS);
    }

    private void resolveSpawn(WrapperPlayServerPlayerPositionAndLook packet, PlatformPlayer entity, int attempts) {
        GrimAPI.INSTANCE.getScheduler().getEntityScheduler().execute(entity, GrimAPI.INSTANCE.getGrimPlugin(), () -> {
            if (deferredSpawn != packet || player.platformPlayer != entity || !entity.isOnline()) return;
            // The owning thread sees the destination with the offset already applied.
            Vector3d server = entity.getPosition();
            player.runSafely(() -> {
                if (deferredSpawn != packet || player.platformPlayer != entity
                        || GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(player.user) != player) return;
                if (server == null || !Double.isFinite(server.getX()) || !Double.isFinite(server.getY())
                        || !Double.isFinite(server.getZ())) {
                    if (attempts > 1) resolveSpawn(packet, entity, attempts - 1);
                    else deferredSpawn = null; // Wait for a new server position. Never trust a client fallback.
                    return;
                }
                deferredSpawn = null;
                if (packet.isRelativeFlag(RelativeFlag.X)) packet.setX(server.getX());
                if (packet.isRelativeFlag(RelativeFlag.Y)) {
                    boolean legacy = PacketEvents.getAPI().getServerManager().getVersion().isOlderThan(ServerVersion.V_1_8);
                    packet.setY(legacy ? server.getY() + 1.62 : server.getY());
                }
                if (packet.isRelativeFlag(RelativeFlag.Z)) packet.setZ(server.getZ());
                packet.setRelative(RelativeFlag.X, false);
                packet.setRelative(RelativeFlag.Y, false);
                packet.setRelative(RelativeFlag.Z, false);
                // The normal send listener records the destination and still requires confirmation.
                player.user.sendPacket(packet);
            });
        }, null, 1);
    }

    public void resetGravityChain() {
        gravityStepper.reset();
        lastSafeSnapshot = null;
    }

    public boolean insideUnloadedChunk() {
        return isInsideUnloadedChunkAt(player.x, player.z);
    }

    public boolean isInsideUnloadedChunkAt(double x, double z) {
        if (!player.disableGrim && !hasAcceptedSpawnTeleport) return true;

        if (player.isFlying) return false;

        Column column = player.compensatedWorld.getChunk(GrimMath.floor(x) >> 4, GrimMath.floor(z) >> 4);

        // If true, the player is in an unloaded chunk
        return !player.disableGrim && (column == null || column.transaction() >= player.lastTransactionReceived.get() ||
                // The player hasn't loaded past the DOWNLOADING TERRAIN screen
                !player.getSetbackTeleportUtil().hasAcceptedSpawnTeleport);
    }

    public void addSentTeleport(Location position, @Nullable Vector3d velocity, int transaction, RelativeFlag flags, boolean plugin, int teleportId) {
        // Clients below 1.21.2 do not have this.
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_21_2)) {
            velocity = null;
        }

        TeleportData data = new TeleportData(
                new Vector3d(position.getX(), position.getY(), position.getZ()),
                position.getYaw(),
                position.getPitch(),
                velocity,
                flags,
                transaction,
                teleportId
        );
        var previous = lastKnownGoodPosition;
        if (data.isRelativePos() && previous == null) return;
        deferredSpawn = null;
        firstPositionSent = true;
        Vector3d safePosition = data.getLocation();

        // We must convert relative teleports to avoid them becoming client controlled in the case of setback
        if (flags.has(RelativeFlag.X)) {
            safePosition = safePosition.withX(safePosition.getX() + previous.pos.getX());
        }

        if (flags.has(RelativeFlag.Y)) {
            safePosition = safePosition.withY(safePosition.getY() + previous.pos.getY());
        }

        if (flags.has(RelativeFlag.Z)) {
            safePosition = safePosition.withZ(safePosition.getZ() + previous.pos.getZ());
        }

        TeleportData absolute = new TeleportData(safePosition, 0, 0, velocity, RelativeFlag.YAW.or(RelativeFlag.PITCH), transaction, teleportId);
        requiredSetBack = new SetBackData(absolute, player.yaw, player.pitch, null, false, plugin);

        if (plugin && (previous == null || safePosition.distanceSquared(previous.pos) > 0.25 * 0.25)) {
            gravityStepper.reset();
        }
        this.lastKnownGoodPosition = new SetbackPosWithVector(safePosition, new Vector3dm());
        if (plugin) {
            this.lastSafeSnapshot = PreSetbackSnapshot.capture(player);
        }

        // Kept even after the pending queue polls the teleport. A transaction desync can lose the formal
        // accept (checkTeleportQueue's exact-transaction match), leaving lastPacketWasTeleport false, but a
        // player landing on a destination the server itself chose is not crashing - checks read this to tell.
        recentTeleports.addLast(new double[]{safePosition.getX(), safePosition.getY(), safePosition.getZ(), System.currentTimeMillis()});
        while (recentTeleports.size() > 12) recentTeleports.pollFirst();
        pendingTeleports.add(data);
    }

    private final java.util.concurrent.ConcurrentLinkedDeque<double[]> recentTeleports = new java.util.concurrent.ConcurrentLinkedDeque<>();

    /** Whether a position lands on a server teleport destination sent within the last few seconds. Netty-safe. */
    public boolean wasRecentTeleportDestination(double x, double y, double z) {
        final long now = System.currentTimeMillis();
        final double threshold = player.getMovementThreshold();
        for (double[] t : recentTeleports) {
            // Wide enough to cover a world-change warp whose confirm is delayed by slow chunk loading.
            if (now - (long) t[3] > 5000L) continue;
            if (Math.abs(t[0] - x) <= threshold && Math.abs(t[1] - y) <= 1e-7 + threshold && Math.abs(t[2] - z) <= threshold) {
                return true;
            }
        }
        return false;
    }

    @AllArgsConstructor
    @Getter
    @Setter
    public static class SetbackPosWithVector {
        private final Vector3d pos;
        private Vector3dm vector;
    }
}
