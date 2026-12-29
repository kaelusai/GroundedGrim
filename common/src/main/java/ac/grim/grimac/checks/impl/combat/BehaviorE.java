package ac.grim.grimac.checks.impl.combat;

import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.checks.Check;
import ac.grim.grimac.checks.CheckData;
import ac.grim.grimac.checks.type.PacketReceiveListener;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.anticheat.LogUtil;
import ac.grim.grimac.utils.data.packetentity.PacketEntity;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAttack;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;

@CheckData(name = "BehaviorE", configName = "Behavior", description = "Checks for impossible critical hit fall distance")
public class BehaviorE extends Check implements PacketReceiveListener {

    private double buffer = 0;
    private double minFallDistance = 0.07;
    private boolean playersOnly = true;
    private boolean debug = false;
    private int specialArcGraceTicks = 0;

    public BehaviorE(GrimPlayer player) {
        super(player);
    }

    @Override
    public void onReload(ConfigManager config) {
        playersOnly = config.getBooleanElse("Behavior.e.players-only", true);
        debug = config.getBooleanElse("Behavior.e.debug", false);
        minFallDistance = config.getDoubleElse("Behavior.e.min-fall-distance", 0.07);
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (isTickPacket(event.getPacketType())) {
            if (player.isClimbing
                    || player.uncertaintyHandler.influencedByBouncyBlock()
                    || player.uncertaintyHandler.isSteppingOnHoney
                    || player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.JUMP_BOOST).isPresent()
                    || player.compensatedEntities.getSlowFallingAmplifier().isPresent()) {
                specialArcGraceTicks = 15;
            } else if (specialArcGraceTicks > 0) {
                specialArcGraceTicks--;
            }
            return;
        }

        int entityId;
        if (event.getPacketType() == PacketType.Play.Client.INTERACT_ENTITY) {
            WrapperPlayClientInteractEntity action = new WrapperPlayClientInteractEntity(event);
            if (action.getAction() != WrapperPlayClientInteractEntity.InteractAction.ATTACK) return;
            entityId = action.getEntityId();
        } else if (event.getPacketType() == PacketType.Play.Client.ATTACK) {
            entityId = new WrapperPlayClientAttack(event).getEntityId();
        } else {
            return;
        }

        if (playersOnly) {
            PacketEntity entity = player.compensatedEntities.entityMap.get(entityId);
            if (entity == null || entity.getType() != EntityTypes.PLAYER) return;
        }

        if (player.onGround || player.packetStateData.packetPlayerOnGround) return;
        if (player.fallDistance <= 0) return;

        if (player.wasTouchingWater || player.wasTouchingLava
                || player.isSwimming || player.isClimbing || player.isGliding || player.isFlying
                || player.gamemode == GameMode.CREATIVE || player.gamemode == GameMode.SPECTATOR
                || player.inVehicle() || player.compensatedEntities.self.isDead
                || player.packetStateData.lastPacketWasTeleport
                || player.packetStateData.tryingToRiptide
                || player.compensatedEntities.getSlowFallingAmplifier().isPresent()
                || player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.LEVITATION).isPresent()
                || player.compensatedEntities.getPotionLevelForPlayer(PotionTypes.JUMP_BOOST).isPresent()
                || player.stuckSpeedMultiplier.getX() < 0.99
                || player.uncertaintyHandler.lastFlyingStatusChange.hasOccurredSince(5)
                || player.gravity < 0.072
                || System.currentTimeMillis() - player.joinTime < 5000) {
            buffer = 0;
            return;
        }

        // Transient arcs (normal KB/water/cobweb/honey apexes or exempted ground collisions) can yield valid
        // first falling ticks < 0.07: skip without wiping accumulated spoof buffer.
        if (player.verticalCollision
                || player.exemptOnGround()
                || player.firstBreadKB != null || player.likelyKB != null
                || player.firstBreadExplosion != null || player.likelyExplosions != null
                || player.uncertaintyHandler.lastExplosionOrKb.hasOccurredSince(15)
                || player.uncertaintyHandler.lastTouchingWater.hasOccurredSince(10)
                || player.uncertaintyHandler.lastStuckSpeedMultiplier.hasOccurredSince(10)
                || player.uncertaintyHandler.influencedByBouncyBlock()
                || player.uncertaintyHandler.isSteppingOnHoney
                || specialArcGraceTicks > 0) {
            return;
        }

        if (player.fallDistance < minFallDistance) {
            if (++buffer > 2) {
                if (debug) {
                    LogUtil.info("[BehaviorE] " + player.getName()
                            + String.format(" fd=%.6f buf=%.0f", player.fallDistance, buffer));
                }
                flagAndAlert(String.format("fd=%.4f", player.fallDistance));
                buffer = 1;
            }
        } else {
            buffer = Math.max(0, buffer - 0.25);
            reward();
        }
    }
}
