package ac.grim.grimac.events.packets;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.checks.impl.prediction.Phase;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.IntToObjectPair;
import ac.grim.grimac.utils.math.Location;
import ac.grim.grimac.utils.math.VectorUtils;
import ac.grim.grimac.utils.nmsutil.GetBoundingBox;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerVehicleMove;

public class PacketServerTeleport extends PacketListenerAbstract {

    private static final boolean STUPID_TELEPORT_SYSTEM = PacketEvents.getAPI().getServerManager().getVersion().isNewerThanOrEquals(ServerVersion.V_1_21_2);

    public PacketServerTeleport() {
        super(PacketListenerPriority.LOW);
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.getPacketType() == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK) {
            GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(event.getUser());
            if (player == null || event.isCancelled()) return;

            WrapperPlayServerPlayerPositionAndLook teleport = new WrapperPlayServerPlayerPositionAndLook(event);

            double posX = teleport.getX();
            double posY = teleport.getY();
            double posZ = teleport.getZ();

            // This is the first packet sent to the client which we need to track
            var setbacks = player.getSetbackTeleportUtil();
            final boolean isFirstTeleport = !setbacks.isFirstPositionSent();
            if (setbacks.lastKnownGoodPosition == null && (teleport.isRelativeFlag(RelativeFlag.X)
                    || teleport.isRelativeFlag(RelativeFlag.Y) || teleport.isRelativeFlag(RelativeFlag.Z))) {
                event.setCancelled(true);
                var deferred = new WrapperPlayServerPlayerPositionAndLook(teleport.getTeleportId(), teleport.getPosition(),
                        teleport.getDeltaMovement(), teleport.getYaw(), teleport.getPitch(), teleport.getRelativeFlags());
                deferred.setDismountVehicle(teleport.isDismountVehicle());
                if (isFirstTeleport && player.platformPlayer == null) player.pollData();
                setbacks.deferRelativeSpawn(deferred);
                return;
            }
            if (isFirstTeleport) {
                double initialY = event.getServerVersion().isOlderThan(ServerVersion.V_1_8) ? posY - 1.62 : posY;
                initializeFirstPosition(player, posX, initialY, posZ, teleport.getYaw(), teleport.getPitch());
            }

            // Convert relative teleports to normal teleports
            // We have to do this because 1.8 players on 1.9+ get teleports changed by ViaVersion
            // Additionally, velocity is kept after relative teleports making predictions difficult
            // The added complexity isn't worth a feature that I have never seen used
            //
            // If you do actually need this make an issue on GitHub with an explanation for why
            if (player.getClientVersion().isOlderThanOrEquals(ClientVersion.V_1_8) || player.inVehicle()) {
                boolean relativeX = teleport.isRelativeFlag(RelativeFlag.X),
                        relativeY = teleport.isRelativeFlag(RelativeFlag.Y),
                        relativeZ = teleport.isRelativeFlag(RelativeFlag.Z);

                if (relativeX) {
                    posX += player.x;
                    teleport.setRelative(RelativeFlag.X, false);
                }

                if (relativeY) {
                    posY += player.y;
                    teleport.setRelative(RelativeFlag.Y, false);
                }

                if (relativeZ) {
                    posZ += player.z;
                    teleport.setRelative(RelativeFlag.Z, false);
                }

                if (relativeX || relativeY || relativeZ) {
                    teleport.setX(posX);
                    teleport.setY(posY);
                    teleport.setZ(posZ);

                    event.markForReEncode(true);
                }
            }

            if (STUPID_TELEPORT_SYSTEM && player.inVehicle()) {
                boolean relativeDeltaX = teleport.isRelativeFlag(RelativeFlag.DELTA_X),
                        relativeDeltaY = teleport.isRelativeFlag(RelativeFlag.DELTA_Y),
                        relativeDeltaZ = teleport.isRelativeFlag(RelativeFlag.DELTA_Z);

                if (relativeDeltaX) {
                    teleport.setRelative(RelativeFlag.DELTA_X, false);
                }

                if (relativeDeltaY) {
                    teleport.setRelative(RelativeFlag.DELTA_Y, false);
                }

                if (relativeDeltaZ) {
                    teleport.setRelative(RelativeFlag.DELTA_Z, false);
                }

                if (relativeDeltaX || relativeDeltaY || relativeDeltaZ) {
                    teleport.setDeltaMovement(Vector3d.zero());
                    event.markForReEncode(true);
                }
            }

            // 1.21.2+ client ignore teleports if player is inside vehicle, ABSOLUTE CINEMA MOJANG
            if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2) && player.compensatedEntities.serverPlayerVehicle != null) {
                // Respawn clears the safe position before the transaction that clears the old vehicle ID.
                // When there is no position to preserve, keep the destination supplied by the server.
                var previous = player.getSetbackTeleportUtil().lastKnownGoodPosition;
                if (previous != null) {
                    Vector3d pos = previous.getPos();
                    posX = pos.getX();
                    posY = pos.getY();
                    posZ = pos.getZ();
                }
            }

            player.sendTransaction();
            final int lastTransactionSent = player.lastTransactionSent.get();
            event.getTasksAfterSend().add(player::sendTransaction);

            if (teleport.isDismountVehicle()) {
                // Remove player from vehicle
                event.getTasksAfterSend().add(() -> player.compensatedEntities.self.eject());
            }

            // For some reason, teleports on 1.7 are offset by 1.62?
            if (event.getServerVersion().isOlderThan(ServerVersion.V_1_8))
                posY -= 1.62;

            Location target = new Location(null, posX, posY, posZ, teleport.getYaw(), teleport.getPitch());
            player.getSetbackTeleportUtil().addSentTeleport(target, teleport.getDeltaMovement(), lastTransactionSent, teleport.getRelativeFlags(), true, teleport.getTeleportId());

            if (!isFirstTeleport
                    && !player.getSetbackTeleportUtil().hasAcceptedSpawnTeleport
                    && player.latencyUtils != null
                    && !teleport.isRelativeFlag(RelativeFlag.X)
                    && !teleport.isRelativeFlag(RelativeFlag.Y)
                    && !teleport.isRelativeFlag(RelativeFlag.Z)
                    && Double.isFinite(posX) && Double.isFinite(posY) && Double.isFinite(posZ)) {
                Vector3d clamped = VectorUtils.clampVector(posX, posY, posZ);
                var expected = setbacks.getRequiredSetBack();
                player.latencyUtils.addRealTimeTask(lastTransactionSent, () -> {
                    if (!setbacks.hasAcceptedSpawnTeleport && setbacks.getRequiredSetBack() == expected) {
                        SimpleCollisionBox seeded = GetBoundingBox.getCollisionBoxForPlayer(
                                player, clamped.getX(), clamped.getY(), clamped.getZ());
                        player.boundingBox = seeded;
                        Phase phase = player.checkManager != null ? player.checkManager.get(Phase.class) : null;
                        if (phase != null) {
                            phase.seedOldBB(seeded);
                        }
                    }
                });
            }
        } else if (event.getPacketType() == PacketType.Play.Server.VEHICLE_MOVE) {
            GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(event.getUser());
            if (player == null) return;

            player.sendTransaction();
            event.getTasksAfterSend().add(player::sendTransaction);
            player.vehicleData.vehicleTeleports.add(new IntToObjectPair<>(
                    player.lastTransactionSent.get(),
                    new WrapperPlayServerVehicleMove(event).getPosition()
            ));
        }
    }

    static void initializeFirstPosition(GrimPlayer player, double x, double y, double z, float yaw, float pitch) {
        if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)) {
            Vector3d clamped = VectorUtils.clampVector(x, y, z);
            player.x = player.lastX = clamped.getX();
            player.y = player.lastY = clamped.getY();
            player.z = player.lastZ = clamped.getZ();
            player.yaw = player.lastYaw = player.lastTickYaw = yaw;
            player.pitch = player.lastPitch = player.lastTickPitch = pitch;

            SimpleCollisionBox initialBox = GetBoundingBox.getCollisionBoxForPlayer(
                    player, clamped.getX(), clamped.getY(), clamped.getZ());
            player.boundingBox = initialBox;
            Phase phase = player.checkManager != null ? player.checkManager.get(Phase.class) : null;
            if (phase != null) {
                phase.seedOldBB(initialBox);
            }
        }
        player.pollData();
    }
}
