package ac.grim.grimac.predictionengine.predictions.input.impl;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.predictionengine.predictions.input.DoubleInput;
import ac.grim.grimac.utils.data.KnownInput;
import ac.grim.grimac.utils.math.GrimMath;
import ac.grim.grimac.utils.math.Vec2;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemUseEffects;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;

public class ModernInputTransformer extends DoubleInputTransformer { // 1.21.5+
    @Override
    public DoubleInput transformInputsToVector(GrimPlayer player, int sideways, int forward, boolean slowedByUsingItem, boolean slowMovement) {
        Vec2 moveVector = new Vec2(sideways, forward).normalized();
        Vec2 input = modifyInput(player, moveVector, slowedByUsingItem, slowMovement);
        return new DoubleInput(input.x(), 0, input.y());
    }

    public Vec2 modifyInput(GrimPlayer player, Vec2 moveVector) {
        return modifyInput(player, moveVector, player.packetStateData.isSlowedByUsingItem(), player.isSlowMovement);
    }

    public Vec2 modifyInput(GrimPlayer player, Vec2 moveVector, boolean slowedByUsingItem, boolean slowMovement) {
        if (moveVector.lengthSquared() == 0.0F) {
            return moveVector;
        } else {
            Vec2 input = moveVector.scale(0.98F);
            if (slowedByUsingItem && !player.inVehicle()) {
                input = input.scale(getItemUseSpeedMultiplier(player));
            }

            if (slowMovement) {
                input = input.scale(player.sneakingSpeedMultiplier);
            }

            return modifyInputSpeedForSquareMovement(input);
        }
    }

    public Vec2 modifyVehicleInput(Vec2 moveVector) {
        if (moveVector.lengthSquared() == 0.0F) {
            return moveVector;
        }
        return modifyInputSpeedForSquareMovement(moveVector.scale(0.98F));
    }

    public void updateVehicleInput(GrimPlayer player) {
        if (!player.supportsEndTickPreVia()) {
            player.vehicleData.vehicleForward = (float) Math.min(0.98, Math.max(-0.98, player.vehicleData.nextVehicleForward));
            player.vehicleData.vehicleHorizontal = (float) Math.min(0.98, Math.max(-0.98, player.vehicleData.nextVehicleHorizontal));
            return;
        }

        KnownInput knownInput = player.packetStateData.knownInput;
        int forward = (knownInput.forward() ? 1 : 0) - (knownInput.backward() ? 1 : 0);
        int sideways = (knownInput.left() ? 1 : 0) - (knownInput.right() ? 1 : 0);

        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5)) {
            Vec2 transformed = modifyVehicleInput(new Vec2(sideways, forward).normalized());
            player.vehicleData.vehicleHorizontal = transformed.x();
            player.vehicleData.vehicleForward = transformed.y();
        } else {
            player.vehicleData.vehicleForward = forward * 0.98F;
            player.vehicleData.vehicleHorizontal = sideways * 0.98F;
        }
    }

    private Vec2 modifyInputSpeedForSquareMovement(Vec2 input) {
        float length = input.length();
        if (length <= 0.0F) {
            return input;
        } else {
            Vec2 multiplied = input.scale(1.0F / length);
            float distance = distanceToUnitSquare(multiplied);
            float min = Math.min(length * distance, 1.0F);
            return multiplied.scale(min);
        }
    }

    private float distanceToUnitSquare(Vec2 input) {
        float x = Math.abs(input.x());
        float z = Math.abs(input.y());
        float additional = z > x ? x / z : z / x;
        return GrimMath.sqrt(1.0F + GrimMath.square(additional));
    }

    public float getItemUseSpeedMultiplier(GrimPlayer player) {
        return getItemUseSpeedMultiplier(player, player.packetStateData.getItemInUseHand());
    }

    public float getItemUseSpeedMultiplier(GrimPlayer player, InteractionHand hand) {
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_21_11)
                || PacketEvents.getAPI().getServerManager().getVersion().isOlderThan(ServerVersion.V_1_21_11))
            return 0.2F;
        if (player.inventory == null || hand == null)
            return 0.2F;

        ItemStack itemInHand = player.inventory.getItemInHand(hand);
        if (itemInHand == null)
            return 0.2F;
        ItemUseEffects useEffects = itemInHand.getComponentOr(ComponentTypes.USE_EFFECTS, null);
        return useEffects == null ? 0.2F : useEffects.getSpeedMultiplier();
    }

}
