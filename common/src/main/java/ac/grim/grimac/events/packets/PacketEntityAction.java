package ac.grim.grimac.events.packets;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.checks.impl.elytra.ElytraAlreadyGliding;
import ac.grim.grimac.checks.impl.elytra.ElytraN;
import ac.grim.grimac.checks.impl.misc.PacketLogger;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.data.IntToObjectPair;
import ac.grim.grimac.utils.data.SprintingState;
import ac.grim.grimac.utils.data.packetentity.JumpableEntity;
import ac.grim.grimac.utils.data.packetentity.PacketEntity;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction;

public class PacketEntityAction extends PacketListenerAbstract {

    private static final boolean SERVER_SUPPORTS_GLIDING = PacketEvents.getAPI().getServerManager().getVersion().isNewerThanOrEquals(ServerVersion.V_1_9);

    public PacketEntityAction() {
        super(PacketListenerPriority.LOW);
    }

    @Override
    public boolean isPreVia() {
        return true;
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.getPacketType() == PacketType.Play.Client.ENTITY_ACTION) {
            WrapperPlayClientEntityAction action = new WrapperPlayClientEntityAction(event);
            GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(event.getUser());

            if (player == null) return;

            switch (action.getAction()) {
                case START_SPRINTING -> {
                    player.isSprinting = true;
                    player.compensatedEntities.markSprintActionReceived();
                    player.vehicleData.camelSprintingState = SprintingState.STARTED;
                }
                case STOP_SPRINTING -> {
                    player.isSprinting = false;
                    player.compensatedEntities.markSprintActionReceived();
                    player.vehicleData.camelSprintingState = SprintingState.STOPPED;
                }
                case START_SNEAKING -> player.isSneaking = true;
                case STOP_SNEAKING -> player.isSneaking = false;
                case START_FLYING_WITH_ELYTRA -> {
                    if (!SERVER_SUPPORTS_GLIDING) return;
                    boolean alreadyCancelled = event.isCancelled();
                    if (player.checkManager.get(ElytraN.class).onStartGliding(event)) {
                        if (!alreadyCancelled && event.isCancelled()) logCancelledPreVia(player, event);
                        return;
                    }

                    // Block elytra if player hasn't sent position data for 2+ ticks (1.21.2+ only)
                    // On 1.21.2+ threshold is 0.0002 so position is always sent during any movement
                    // On 1.9-1.21.1 (canSkipTicks=true) threshold is 0.03 which Slow Falling can undercut
                    // ViaVersion old clients are covered by ElytraN time-based check instead
                    boolean noRecentPosition = !player.packetStateData.didLastMovementIncludePosition
                            && !player.packetStateData.didLastLastMovementIncludePosition
                            && !player.canSkipTicks()
                            && !player.getSetbackTeleportUtil().shouldBlockMovement();

                    if (player.onGround || player.lastOnGround || noRecentPosition) {
                        event.setCancelled(true);
                        player.onPacketCancel();
                        if (!alreadyCancelled) logCancelledPreVia(player, event);
                        player.getSetbackTeleportUtil().executeNonSimulatingForceResync();
                        player.resyncGlidingState();
                        return;
                    }

                    player.checkManager.get(ElytraAlreadyGliding.class).onStartGliding(event);
                    if (!alreadyCancelled && event.isCancelled()) {
                        logCancelledPreVia(player, event);
                        return;
                    }

                    // Starting fall flying is server sided on 1.14 and below
                    if (player.getClientVersion().isOlderThan(ClientVersion.V_1_15)) return;

                    // This shouldn't be needed with latency compensated inventories
                    // TODO: Remove this?
                    if (player.canGlide()) {
                        player.isGliding = true;
                        player.pointThreeEstimator.updatePlayerGliding();
                    } else {
                        // A client is flying with a ghost elytra, resync
                        event.setCancelled(true);
                        player.onPacketCancel();
                        if (!alreadyCancelled) logCancelledPreVia(player, event);
                        player.getSetbackTeleportUtil().executeNonSimulatingForceResync();
                        player.resyncGlidingState();
                    }
                }
                case START_JUMPING_WITH_HORSE -> {
                    PacketEntity riding = player.compensatedEntities.self.getRiding();
                    if (riding instanceof JumpableEntity jumpable) {
                        if (player.vehicleData.pendingJumps.size() >= 20) return; // discard
                        player.vehicleData.pendingJumps.add(new IntToObjectPair<>(action.getJumpBoost(), jumpable));
                    }
                }
            }
        }
    }

    private static void logCancelledPreVia(GrimPlayer player, PacketReceiveEvent event) {
        if (player.checkManager == null) return;
        PacketLogger logger = player.checkManager.getPacketLogger();
        if (logger != null && logger.isActive()) {
            logger.onCancelledPacketReceive(event);
        }
    }
}
