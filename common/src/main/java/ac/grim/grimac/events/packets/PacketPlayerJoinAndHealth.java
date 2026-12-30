package ac.grim.grimac.events.packets;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsH;
import ac.grim.grimac.checks.impl.badpackets.BadPacketsM;
import ac.grim.grimac.checks.impl.elytra.ElytraN;
import ac.grim.grimac.checks.impl.movement.AirStuck;
import ac.grim.grimac.player.GrimPlayer;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerJoinGame;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateHealth;

public class PacketPlayerJoinAndHealth extends PacketListenerAbstract {
    private static final boolean IGNORE_SAME_VALUE_HEALTH_UPDATE = PacketEvents.getAPI().getServerManager().getVersion().isOlderThan(ServerVersion.V_1_9);

    public PacketPlayerJoinAndHealth() {
        super(PacketListenerPriority.HIGH);
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.getPacketType() == PacketType.Play.Server.UPDATE_HEALTH) {
            WrapperPlayServerUpdateHealth health = new WrapperPlayServerUpdateHealth(event);

            GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(event.getUser());
            if (player == null) return;

            if (health.getFood() > 20) {
                health.setFood(20);
                event.markForReEncode(true);
            } else if (health.getFood() < 0) {
                health.setFood(0);
                event.markForReEncode(true);
            }

            byte newFood = (byte) health.getFood();
            boolean isDead = health.getHealth() <= 0;

            if (player.packetStateData.lastFood == newFood
                    && !isDead // BadPacketsM needs all packets where the player dies for accuracy
                    && !player.packetStateData.lastHealthUpdateWasDead
                    && IGNORE_SAME_VALUE_HEALTH_UPDATE)
                return;

            player.packetStateData.lastFood = newFood;
            player.packetStateData.lastHealthUpdateWasDead = isDead;

            player.sendTransaction();

            if (newFood == 20) { // Split so transaction before packet
                player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> player.food = 20);
            } else { // Split so transaction after packet
                player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get() + 1, () -> player.food = newFood);
            }

            if (isDead) {
                player.packetStateData.nextMetaUseSeq();
                player.packetStateData.nextClientUseSeq();
                player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> {
                    player.compensatedEntities.self.isDead = true;
                    player.hasRotatedSinceSpawn = false;
                    player.packetStateData.resetItemUseState();
                    player.checkManager.get(BadPacketsM.class).onDeath();
                    AirStuck airStuck = player.checkManager.get(AirStuck.class);
                    if (airStuck != null) airStuck.onDeath();
                    ElytraN elytraN = player.checkManager.get(ElytraN.class);
                    if (elytraN != null) elytraN.onDeath();
                });
            } else {
                player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get() + 1, () -> player.compensatedEntities.self.isDead = false);
            }

            event.getTasksAfterSend().add(player::sendTransaction);
        }

        if (event.getPacketType() == PacketType.Play.Server.JOIN_GAME) {
            GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(event.getUser());
            if (player == null) return;

            WrapperPlayServerJoinGame joinGame = new WrapperPlayServerJoinGame(event);
            player.gamemode = joinGame.getGameMode();
            player.entityID = joinGame.getEntityId();
            player.dimensionType = joinGame.getDimensionType();
            player.worldName = joinGame.getWorldName();
            player.packetStateData.serverDimensionType = joinGame.getDimensionType();
            player.packetStateData.serverWorldName = joinGame.getWorldName();

            if (player.fireworks != null) {
                player.fireworks.clearServerState();
                if (player.lastTransactionSent.get() > 0 && player.latencyUtils != null) {
                    player.addRealTimeTaskNext(player.fireworks::clear);
                    event.getTasksAfterSend().add(player::sendTransaction);
                }
            }
            // The client creates a new level on every login packet, which restarts its sequence
            player.checkManager.get(BadPacketsH.class).onWorldChange();

            if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_15)
                    && event.getServerVersion().isNewerThanOrEquals(ServerVersion.V_1_15)) {
                player.packetStateData.showsDeathScreen = joinGame.isRespawnScreenEnabled();
            }

            if (PacketEvents.getAPI().getServerManager().getVersion().isOlderThan(ServerVersion.V_1_17))
                return;
            player.compensatedWorld.setDimension(joinGame.getDimensionType(), event.getUser());
        }
    }
}
