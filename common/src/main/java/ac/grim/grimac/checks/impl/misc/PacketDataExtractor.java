package ac.grim.grimac.checks.impl.misc;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.ProtocolPacketEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.*;
import com.github.retrooper.packetevents.wrapper.play.server.*;

import java.util.Locale;
import java.util.function.Function;

public final class PacketDataExtractor {

    private PacketDataExtractor() {}

    public static String extractC2S(PacketReceiveEvent event) {
        PacketTypeCommon type = event.getPacketType();
        try {
            if (WrapperPlayClientPlayerFlying.isFlying(type)) {
                return extractFlying(event, type);
            }
            if (type == PacketType.Play.Client.TELEPORT_CONFIRM) {
                return withWrapper(event, WrapperPlayClientTeleportConfirm.class,
                        WrapperPlayClientTeleportConfirm::new, p -> "tpId=" + p.getTeleportId());
            }
            if (type == PacketType.Play.Client.PONG) {
                return withWrapper(event, WrapperPlayClientPong.class,
                        WrapperPlayClientPong::new, p -> "id=" + p.getId());
            }
            if (type == PacketType.Play.Client.WINDOW_CONFIRMATION) {
                return withWrapper(event, WrapperPlayClientWindowConfirmation.class,
                        WrapperPlayClientWindowConfirmation::new,
                        p -> "win=" + p.getWindowId() + " id=" + p.getActionId() + " accepted=" + p.isAccepted());
            }
            if (type == PacketType.Play.Client.INTERACT_ENTITY) {
                return withWrapper(event, WrapperPlayClientInteractEntity.class,
                        WrapperPlayClientInteractEntity::new,
                        p -> "entityId=" + p.getEntityId() + " action=" + p.getAction());
            }
            if (type == PacketType.Play.Client.ATTACK) {
                return withWrapper(event, WrapperPlayClientAttack.class,
                        WrapperPlayClientAttack::new, p -> "entityId=" + p.getEntityId());
            }
            if (type == PacketType.Play.Client.ANIMATION) {
                return withWrapper(event, WrapperPlayClientAnimation.class,
                        WrapperPlayClientAnimation::new, p -> "hand=" + p.getHand());
            }
            if (type == PacketType.Play.Client.PLAYER_ABILITIES) {
                return withWrapper(event, WrapperPlayClientPlayerAbilities.class,
                        WrapperPlayClientPlayerAbilities::new, p -> "isFlying=" + p.isFlying());
            }
            if (type == PacketType.Play.Client.ENTITY_ACTION) {
                return withWrapper(event, WrapperPlayClientEntityAction.class,
                        WrapperPlayClientEntityAction::new, p -> "action=" + p.getAction());
            }
            if (type == PacketType.Play.Client.PLAYER_INPUT) {
                return withWrapper(event, WrapperPlayClientPlayerInput.class,
                        WrapperPlayClientPlayerInput::new,
                        p -> "fwd=" + p.isForward() + " back=" + p.isBackward()
                                + " left=" + p.isLeft() + " right=" + p.isRight()
                                + " jump=" + p.isJump() + " shift=" + p.isShift() + " sprint=" + p.isSprint());
            }
            if (type == PacketType.Play.Client.CLICK_WINDOW) {
                return withWrapper(event, WrapperPlayClientClickWindow.class,
                        WrapperPlayClientClickWindow::new,
                        p -> "windowId=" + p.getWindowId() + " slot=" + p.getSlot()
                                + " button=" + p.getButton() + " mode=" + p.getWindowClickType());
            }
            if (type == PacketType.Play.Client.CLOSE_WINDOW) {
                return withWrapper(event, WrapperPlayClientCloseWindow.class,
                        WrapperPlayClientCloseWindow::new, p -> "windowId=" + p.getWindowId());
            }
            if (type == PacketType.Play.Client.HELD_ITEM_CHANGE) {
                return withWrapper(event, WrapperPlayClientHeldItemChange.class,
                        WrapperPlayClientHeldItemChange::new, p -> "slot=" + p.getSlot());
            }
            if (type == PacketType.Play.Client.STEER_VEHICLE) {
                return withWrapper(event, WrapperPlayClientSteerVehicle.class,
                        WrapperPlayClientSteerVehicle::new,
                        p -> "sideways=" + p.getSideways() + " forward=" + p.getForward()
                                + " jump=" + p.isJump() + " unmount=" + p.isUnmount());
            }
            if (type == PacketType.Play.Client.PLAYER_DIGGING) {
                return withWrapper(event, WrapperPlayClientPlayerDigging.class,
                        WrapperPlayClientPlayerDigging::new,
                        p -> "action=" + p.getAction() + " pos=" + p.getBlockPosition() + " face=" + p.getBlockFace());
            }
            if (type == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT) {
                return withWrapper(event, WrapperPlayClientPlayerBlockPlacement.class,
                        WrapperPlayClientPlayerBlockPlacement::new,
                        p -> "hand=" + p.getHand() + " pos=" + p.getBlockPosition() + " face=" + p.getFace());
            }
            if (type == PacketType.Play.Client.USE_ITEM) {
                return withWrapper(event, WrapperPlayClientUseItem.class,
                        WrapperPlayClientUseItem::new, p -> "hand=" + p.getHand());
            }
        } catch (Exception e) {
            return "error=" + e.getClass().getSimpleName();
        }
        return "";
    }

    public static String extractS2C(PacketSendEvent event) {
        PacketTypeCommon type = event.getPacketType();
        try {
            if (type == PacketType.Play.Server.PING) {
                return withWrapper(event, WrapperPlayServerPing.class,
                        WrapperPlayServerPing::new, p -> "id=" + p.getId());
            }
            if (type == PacketType.Play.Server.WINDOW_CONFIRMATION) {
                return withWrapper(event, WrapperPlayServerWindowConfirmation.class,
                        WrapperPlayServerWindowConfirmation::new,
                        p -> "win=" + p.getWindowId() + " id=" + p.getActionId() + " accepted=" + p.isAccepted());
            }
            if (type == PacketType.Play.Server.PLAYER_ABILITIES) {
                return withWrapper(event, WrapperPlayServerPlayerAbilities.class,
                        WrapperPlayServerPlayerAbilities::new,
                        p -> "flySpeed=" + p.getFlySpeed() + " isFlying=" + p.isFlying() + " canFly=" + p.isFlightAllowed());
            }
            if (type == PacketType.Play.Server.ENTITY_VELOCITY) {
                return withWrapper(event, WrapperPlayServerEntityVelocity.class,
                        WrapperPlayServerEntityVelocity::new,
                        p -> "eid=" + p.getEntityId() + " vx=" + fmt(p.getVelocity().getX())
                                + " vy=" + fmt(p.getVelocity().getY()) + " vz=" + fmt(p.getVelocity().getZ()));
            }
            if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE) {
                return withWrapper(event, WrapperPlayServerEntityRelativeMove.class,
                        WrapperPlayServerEntityRelativeMove::new,
                        p -> "eid=" + p.getEntityId() + " dx=" + fmt(p.getDeltaX())
                                + " dy=" + fmt(p.getDeltaY()) + " dz=" + fmt(p.getDeltaZ()) + " ground=" + p.isOnGround());
            }
            if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
                return withWrapper(event, WrapperPlayServerEntityRelativeMoveAndRotation.class,
                        WrapperPlayServerEntityRelativeMoveAndRotation::new,
                        p -> "eid=" + p.getEntityId() + " dx=" + fmt(p.getDeltaX())
                                + " dy=" + fmt(p.getDeltaY()) + " dz=" + fmt(p.getDeltaZ())
                                + " yaw=" + fmt1(p.getYaw()) + " pitch=" + fmt1(p.getPitch()));
            }
            if (type == PacketType.Play.Server.ENTITY_ROTATION) {
                return withWrapper(event, WrapperPlayServerEntityRotation.class,
                        WrapperPlayServerEntityRotation::new,
                        p -> "eid=" + p.getEntityId() + " yaw=" + fmt1(p.getYaw()) + " pitch=" + fmt1(p.getPitch()));
            }
            if (type == PacketType.Play.Server.ENTITY_HEAD_LOOK) {
                return withWrapper(event, WrapperPlayServerEntityHeadLook.class,
                        WrapperPlayServerEntityHeadLook::new,
                        p -> "eid=" + p.getEntityId() + " headYaw=" + fmt1(p.getHeadYaw()));
            }
            if (type == PacketType.Play.Server.ENTITY_POSITION_SYNC) {
                return withWrapper(event, WrapperPlayServerEntityPositionSync.class,
                        WrapperPlayServerEntityPositionSync::new, p -> {
                            var pos = p.getValues().getPosition();
                            return "eid=" + p.getId() + " x=" + fmt(pos.getX())
                                    + " y=" + fmt(pos.getY()) + " z=" + fmt(pos.getZ()) + " ground=" + p.isOnGround();
                        });
            }
            if (type == PacketType.Play.Server.SPAWN_ENTITY) {
                return withWrapper(event, WrapperPlayServerSpawnEntity.class,
                        WrapperPlayServerSpawnEntity::new,
                        p -> "eid=" + p.getEntityId() + " type=" + (p.getEntityType() != null ? p.getEntityType().getName() : "unknown"));
            }
            if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
                return withWrapper(event, WrapperPlayServerDestroyEntities.class,
                        WrapperPlayServerDestroyEntities::new, p -> "count=" + p.getEntityIds().length);
            }
            if (type == PacketType.Play.Server.UPDATE_HEALTH) {
                return withWrapper(event, WrapperPlayServerUpdateHealth.class,
                        WrapperPlayServerUpdateHealth::new,
                        p -> "health=" + fmt(p.getHealth()) + " food=" + p.getFood() + " sat=" + fmt(p.getFoodSaturation()));
            }
            if (type == PacketType.Play.Server.ENTITY_METADATA) {
                return withWrapper(event, WrapperPlayServerEntityMetadata.class,
                        WrapperPlayServerEntityMetadata::new,
                        p -> "eid=" + p.getEntityId() + " entries=" + p.getEntityMetadata().size());
            }
            if (type == PacketType.Play.Server.UPDATE_ATTRIBUTES) {
                return withWrapper(event, WrapperPlayServerUpdateAttributes.class,
                        WrapperPlayServerUpdateAttributes::new,
                        p -> "eid=" + p.getEntityId() + " attrs=" + p.getProperties().size());
            }
            if (type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK) {
                return withWrapper(event, WrapperPlayServerPlayerPositionAndLook.class,
                        WrapperPlayServerPlayerPositionAndLook::new,
                        p -> "x=" + fmt(p.getX()) + " y=" + fmt(p.getY()) + " z=" + fmt(p.getZ())
                                + " yaw=" + fmt1(p.getYaw()) + " pitch=" + fmt1(p.getPitch())
                                + " tpId=" + p.getTeleportId() + " flags=" + p.getRelativeFlags().getFullMask());
            }
            if (type == PacketType.Play.Server.EXPLOSION) {
                return withWrapper(event, WrapperPlayServerExplosion.class,
                        WrapperPlayServerExplosion::new,
                        p -> "x=" + fmt(p.getPosition().getX()) + " y=" + fmt(p.getPosition().getY())
                                + " z=" + fmt(p.getPosition().getZ()) + " strength=" + p.getStrength());
            }
            if (type == PacketType.Play.Server.ENTITY_EQUIPMENT) {
                return withWrapper(event, WrapperPlayServerEntityEquipment.class,
                        WrapperPlayServerEntityEquipment::new,
                        p -> "eid=" + p.getEntityId() + " slots=" + p.getEquipment().size());
            }
            if (type == PacketType.Play.Server.ENTITY_STATUS) {
                return withWrapper(event, WrapperPlayServerEntityStatus.class,
                        WrapperPlayServerEntityStatus::new,
                        p -> "eid=" + p.getEntityId() + " status=" + p.getStatus());
            }
        } catch (Exception e) {
            return "error=" + e.getClass().getSimpleName();
        }
        return "";
    }

    public static String formatSilentSetback(double x, double y, double z, int flagsMask, int teleportId) {
        return "x=" + fmt(x) + " y=" + fmt(y) + " z=" + fmt(z)
                + " yaw=0.0 pitch=0.0 tpId=" + teleportId + " flags=" + flagsMask + " silent=true";
    }

    // Use the base WrapperPlayClientPlayerFlying so it reuses CheckManagerListener's cached wrapper
    // without touching readerIndex or overwriting lastUsedWrapper before markForReEncode().
    private static String extractFlying(PacketReceiveEvent event, PacketTypeCommon type) {
        return withWrapper(event, WrapperPlayClientPlayerFlying.class, WrapperPlayClientPlayerFlying::new, p -> {
            if (type == PacketType.Play.Client.PLAYER_FLYING) {
                return "onGround=" + p.isOnGround();
            }
            return formatFlying(p);
        });
    }

    private static <W extends PacketWrapper<?>, E extends ProtocolPacketEvent> String withWrapper(
            E event, Class<W> type, Function<E, W> factory, Function<W, String> formatter) {
        PacketWrapper<?> cached = event.getLastUsedWrapper();
        if (type.isInstance(cached)) {
            return formatter.apply(type.cast(cached));
        }
        Object buf = event.getByteBuf();
        if (buf == null) return "";
        if (cached != null && ByteBufHelper.readableBytes(buf) == 0) {
            return "error=BufferConsumed";
        }
        int savedIndex = ByteBufHelper.readerIndex(buf);
        try {
            return formatter.apply(factory.apply(event));
        } finally {
            ByteBufHelper.readerIndex(buf, savedIndex);
            event.setLastUsedWrapper(cached);
        }
    }

    private static String formatFlying(WrapperPlayClientPlayerFlying p) {
        var loc = p.getLocation();
        StringBuilder sb = new StringBuilder();
        if (p.hasPositionChanged()) {
            sb.append("x=").append(fmt(loc.getX())).append(' ');
            sb.append("y=").append(fmt(loc.getY())).append(' ');
            sb.append("z=").append(fmt(loc.getZ())).append(' ');
        }
        if (p.hasRotationChanged()) {
            sb.append("yaw=").append(fmt2(loc.getYaw())).append(' ');
            sb.append("pitch=").append(fmt2(loc.getPitch())).append(' ');
        }
        sb.append("ground=").append(p.isOnGround());
        return sb.toString();
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private static String fmt1(float v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static String fmt2(float v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }
}
