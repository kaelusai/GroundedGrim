package ac.grim.grimac.platform.fabric.mc1216.player;

import ac.grim.grimac.platform.api.sender.Sender;
import ac.grim.grimac.platform.fabric.GrimACFabricIntermediaryLoaderPlugin;
import ac.grim.grimac.platform.fabric.mc1205.player.Fabric1202PlatformPlayer;
import ac.grim.grimac.platform.fabric.utils.thread.FabricFutureUtil;
import ac.grim.grimac.utils.math.Location;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import java.util.EnumSet;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Relative;

public class Fabric1212PlatformPlayer extends Fabric1202PlatformPlayer {
    // Entity.fallDistance changed from float to double in 1.21.5, while mc12111 targets >= 1.21.2 < 26.
    private static final boolean DOUBLE_FALL_DISTANCE = PacketEvents.getAPI().getServerManager()
            .getVersion().isNewerThanOrEquals(ServerVersion.V_1_21_5);

    public Fabric1212PlatformPlayer(ServerPlayer player) {
        super(player);
    }

    @Override
    public float getFallDistance() {
        if (DOUBLE_FALL_DISTANCE) {
            return FallDistance1215.get(serverPlayer());
        }
        return super.getFallDistance();
    }

    @Override
    public void setFallDistance(float fallDistance) {
        if (DOUBLE_FALL_DISTANCE) {
            FallDistance1215.set(serverPlayer(), fallDistance);
        } else {
            super.setFallDistance(fallDistance);
        }
    }

    @Override
    public Sender getSender() {
        return GrimACFabricIntermediaryLoaderPlugin.LOADER.getFabricSenderFactory().wrap(serverPlayer().createCommandSourceStack());
    }

    @Override
    public CompletableFuture<Boolean> teleportAsync(Location location) {
        return FabricFutureUtil.supplySync(() -> {
            serverPlayer().teleportTo(
                    (ServerLevel) location.getWorld(),
                    location.getX(),
                    location.getY(),
                    location.getZ(),
                    EnumSet.noneOf(Relative.class), // todo change to match paper? Do they do this?
                    location.getYaw(),
                    location.getPitch(),
                    true
            );
            return true;
        });
    }

    // Isolated holder so the double-typed field descriptor is only linked on 1.21.5+.
    private static final class FallDistance1215 {
        private static float get(ServerPlayer player) {
            return (float) player.fallDistance;
        }

        private static void set(ServerPlayer player, float fallDistance) {
            player.fallDistance = fallDistance;
        }
    }
}
