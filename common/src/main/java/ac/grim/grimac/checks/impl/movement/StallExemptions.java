package ac.grim.grimac.checks.impl.movement;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.manager.SetbackTeleportUtil;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.grim.grimac.utils.data.SetBackData;
import ac.grim.grimac.utils.data.packetentity.JumpableEntity;
import ac.grim.grimac.utils.data.packetentity.PacketEntity;
import ac.grim.grimac.utils.math.GrimMath;
import ac.grim.grimac.utils.nmsutil.Collisions;
import ac.grim.grimac.utils.nmsutil.GetBoundingBox;
import ac.grim.grimac.utils.nmsutil.Materials;
import ac.grim.grimac.utils.nmsutil.StuckSpeed;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.defaulttags.BlockTags;
import com.github.retrooper.packetevents.protocol.world.states.type.StateType;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;

public final class StallExemptions {
    private static final long JOIN_GRACE_MS = 5000L;
    private static final long MAX_PING_ALLOWANCE_MS = 2000L;

    private StallExemptions() {
    }

    public static boolean isValidCancelledTransaction(GrimPlayer player, PacketReceiveEvent event) {
        PacketTypeCommon type = event.getPacketType();
        return (type == PacketType.Play.Client.PONG || type == PacketType.Play.Client.WINDOW_CONFIRMATION)
                && player.packetStateData.lastTransactionPacketWasValid;
    }

    public static long effectiveMaxMs(long baseMaxMs, int maxPing, int txPing) {
        if (maxPing > 0 && txPing > maxPing) {
            return baseMaxMs + Math.min(txPing, MAX_PING_ALLOWANCE_MS);
        }
        return baseMaxMs;
    }

    public static boolean isSlowFalling(GrimPlayer player) {
        return player.compensatedEntities != null
                && player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.SLOW_FALLING).isPresent();
    }

    public static boolean isInStuckBlock(GrimPlayer player) {
        return StuckSpeed.checkStuckSpeed(player, 0) != StuckSpeed.NONE.getIndex();
    }

    public static boolean isBoxInWater(GrimPlayer player, SimpleCollisionBox box) {
        return Collisions.hasMaterial(player, box.copy().expand(0.01),
                (state, x, y, z) -> Materials.isWater(player.getClientVersion(), state));
    }

    public static boolean isBoxInLava(GrimPlayer player, SimpleCollisionBox box) {
        return Collisions.hasMaterial(player, box.copy().expand(0.01),
                (state, x, y, z) -> state.getType() == StateTypes.LAVA);
    }

    public static boolean isOnClimbableVerified(GrimPlayer player) {
        if (!player.isClimbing) return false;
        if (player.tagManager != null) {
            return Collisions.onClimbable(player, player.x, player.y, player.z);
        }
        WrappedBlockState state = player.compensatedWorld.getBlock(
                GrimMath.floor(player.x), GrimMath.floor(player.y), GrimMath.floor(player.z));
        if (state == null) return false;
        StateType type = state.getType();
        return BlockTags.CLIMBABLE.contains(type)
                || type == StateTypes.LADDER
                || type == StateTypes.VINE
                || type == StateTypes.SCAFFOLDING;
    }

    public static double effectiveGravity(GrimPlayer player) {
        if (player.gamemode == GameMode.SPECTATOR) return 0.0;
        double attrGravity = player.compensatedEntities != null && player.compensatedEntities.self != null
                ? player.compensatedEntities.self.getAttributeValue(Attributes.GRAVITY)
                : 0.0;
        if (attrGravity <= 0.0) return 0.0;
        double base = player.gravity > 0.0 ? player.gravity : attrGravity;
        return isSlowFalling(player) ? Math.min(base, 0.01) : base;
    }

    public static boolean isPlayerControlledFallingVehicle(GrimPlayer player) {
        if (!player.inVehicle() || player.compensatedEntities == null || player.compensatedEntities.self == null) {
            return false;
        }
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_9)
                || PacketEvents.getAPI().getServerManager().getVersion().isOlderThan(ServerVersion.V_1_9)) {
            return false;
        }
        PacketEntity riding = player.compensatedEntities.self.getRiding();
        if (riding == null || riding.isHappyGhast || riding.passengers == null
                || riding.passengers.isEmpty() || riding.passengers.get(0) != player.compensatedEntities.self) {
            return false;
        }
        boolean controlled = riding.isBoat || (riding instanceof JumpableEntity jumpable && jumpable.hasSaddle());
        if (!controlled) return false;

        SimpleCollisionBox vehicleBox = riding.getPossibleCollisionBoxes();
        if (vehicleBox == null || !StallDescentEngine.hasAcknowledgedChunks(player, vehicleBox)) {
            return false;
        }
        return !StallDescentEngine.hasBoxGroundSupport(player, vehicleBox)
                && !isBoxInWater(player, vehicleBox)
                && !isBoxInLava(player, vehicleBox);
    }

    public static boolean isCommonExempt(GrimPlayer player) {
        if (player.inVehicle() && !isPlayerControlledFallingVehicle(player)) return true;
        if (player.isFlying || player.isInBed || !player.hasGravity) return true;
        if (effectiveGravity(player) <= 0.0) return true;
        if (player.gamemode == GameMode.SPECTATOR) return true;
        if (player.cameraEntity != null && !player.cameraEntity.isSelf()) return true;
        if (player.compensatedEntities.self.isDead) return true;
        if (player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.LEVITATION).isPresent()) return true;
        if (isInStuckBlock(player) || isOnClimbableVerified(player)) return true;

        SimpleCollisionBox box = GetBoundingBox.getPlayerBoundingBox(player, player.x, player.y, player.z);
        if (player.wasTouchingWater && isBoxInWater(player, box)) return true;
        if (player.wasTouchingLava && isBoxInLava(player, box)) return true;

        SetbackTeleportUtil util = player.getSetbackTeleportUtil();
        if (util != null && (!util.hasAcceptedSpawnTeleport || util.insideUnloadedChunk())) return true;
        return System.currentTimeMillis() - player.joinTime < JOIN_GRACE_MS;
    }

    public static boolean hasPendingSetbackBlock(GrimPlayer player) {
        SetbackTeleportUtil util = player.getSetbackTeleportUtil();
        return util != null && util.shouldBlockMovement();
    }

    public static boolean isPendingInFlightSetback(GrimPlayer player) {
        SetbackTeleportUtil util = player.getSetbackTeleportUtil();
        if (util == null) return false;
        SetBackData sb = util.getRequiredSetBack();
        if (sb != null && !sb.isComplete()) {
            int sbTx = sb.getTeleportData() != null ? sb.getTeleportData().getTransaction() : Integer.MAX_VALUE;
            return player.lastTransactionReceived.get() <= sbTx;
        }
        if (util.blockOffsets) return false;
        return util.shouldBlockMovement();
    }

    public static Vector3d resolveDescentStart(GrimPlayer player) {
        SetbackTeleportUtil util = player.getSetbackTeleportUtil();
        if (util != null) {
            SetBackData sb = util.getRequiredSetBack();
            if (sb != null && !sb.isComplete() && sb.getTeleportData() != null && sb.getTeleportData().getLocation() != null) {
                int sbTx = sb.getTeleportData().getTransaction();
                if (player.lastTransactionReceived.get() > sbTx) {
                    return sb.getTeleportData().getLocation();
                }
            }
        }
        return new Vector3d(player.x, player.y, player.z);
    }

    public static double getServerTps() {
        var server = GrimAPI.INSTANCE.getPlatformServer();
        return server == null ? 20.0 : server.getTPS();
    }

    public static boolean isAttackPacket(PacketReceiveEvent event) {
        if (event.getPacketType() == PacketType.Play.Client.ATTACK) return true;
        return event.getPacketType() == PacketType.Play.Client.INTERACT_ENTITY
                && new WrapperPlayClientInteractEntity(event).getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK;
    }
}
