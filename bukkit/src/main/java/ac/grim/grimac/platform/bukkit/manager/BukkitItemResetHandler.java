package ac.grim.grimac.platform.bukkit.manager;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.platform.api.manager.ItemResetHandler;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.bukkit.utils.reflection.PaperUtils;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.inventory.Inventory;
import ac.grim.grimac.utils.reflection.ReflectionUtils;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Bukkit;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

public class BukkitItemResetHandler implements ItemResetHandler {
    private static final Consumer<Player> resetItemUsage;
    private static final Predicate<Player> isUsingItem;
    private static final Function<Player, InteractionHand> getItemUsageHand;
    private static final Function<Player, ItemType> getItemUsageType;

    @Override
    public void resetItemUsage(@Nullable PlatformPlayer player) {
        if (player != null) {
            resetItemUsage.accept((Player) player.getNative());
        }
    }

    @Override
    public @Nullable InteractionHand getItemUsageHand(@Nullable PlatformPlayer player) {
        return player == null ? null : getItemUsageHand.apply((Player) player.getNative());
    }

    @Override
    public @Nullable ItemType getItemUsageType(@Nullable PlatformPlayer player) {
        return player == null ? null : getItemUsageType.apply((Player) player.getNative());
    }

    @Override
    public boolean isUsingItem(@Nullable PlatformPlayer player) {
        return player != null && isUsingItem.test((Player) player.getNative());
    }

    @SuppressWarnings("deprecation")
    private static void resyncLegacyHeldSlot(Player bukkitPlayer) {
        GrimPlayer grimPlayer = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(bukkitPlayer.getUniqueId());
        if (grimPlayer == null || grimPlayer.getClientVersion().isNewerThan(ClientVersion.V_1_8)) {
            return;
        }
        int heldSlot = bukkitPlayer.getInventory().getHeldItemSlot();
        ItemStack heldItem = SpigotConversionUtil.fromBukkitItemStack(bukkitPlayer.getInventory().getItemInHand());
        grimPlayer.user.sendPacket(new WrapperPlayServerSetSlot(0, 0, Inventory.HOTBAR_OFFSET + heldSlot, heldItem));
    }

    static {
        final ServerVersion version = PacketEvents.getAPI().getServerManager().getVersion();

        final boolean legacy = version.isOlderThanOrEquals(ServerVersion.V_1_8_8);

        try {
            final Method getHandle;
            final String nmsPackage;

            Class<?> CraftLivingEntity = ReflectionUtils.getClass("org.bukkit.craftbukkit.entity.CraftLivingEntity");
            if (CraftLivingEntity != null) {
                getHandle = CraftLivingEntity.getMethod("getHandle");
                nmsPackage = null;
            } else {
                nmsPackage = Bukkit.getServer().getClass().getPackageName().split("\\.")[3];
                final String className = legacy ? "CraftHumanEntity" : "CraftLivingEntity";
                getHandle = Class.forName("org.bukkit.craftbukkit." + nmsPackage + ".entity." + className).getMethod("getHandle");
            }

            final boolean obfuscated = nmsPackage != null;
            final Class<?> clazz = getHandle.getReturnType();

            if (version.isNewerThanOrEquals(ServerVersion.V_1_10)) {
                isUsingItem = Player::isHandRaised;
            } else {
                Method method = clazz.getMethod(switch (Objects.requireNonNull(nmsPackage, "nmsPackage")) {
                    case "v1_8_R3" -> "bS";
                    case "v1_9_R1" -> "cs";
                    case "v1_9_R2" -> "ct";
                    default -> throw new IllegalStateException("You are using an unsupported server version: " + nmsPackage + "/" + version.getReleaseName());
                });
                isUsingItem = player -> {
                    try {
                        return (boolean) method.invoke(getHandle.invoke(player));
                    } catch (IllegalAccessException | InvocationTargetException e) {
                        throw new RuntimeException(e);
                    }
                };
            }

            if (legacy) {
                getItemUsageHand = player -> isUsingItem.test(player) ? InteractionHand.MAIN_HAND : null;
            } else if (PaperUtils.PAPER && version.isNewerThanOrEquals(ServerVersion.V_1_16_5)) {
                getItemUsageHand = player -> player.isHandRaised()
                        ? player.getHandRaised() == EquipmentSlot.OFF_HAND
                          ? InteractionHand.OFF_HAND
                          : InteractionHand.MAIN_HAND
                        : null;
            } else {
                Method method = clazz.getMethod(nmsPackage != null ? switch (Objects.requireNonNull(nmsPackage, "nmsPackage")) {
                    case "v1_9_R1" -> "ct";
                    case "v1_9_R2" -> "cu";
                    case "v1_10_R1" -> "cy";
                    case "v1_11_R1" -> "cz";
                    case "v1_12_R1" -> "cH";
                    case "v1_13_R1", "v1_13_R2", "v1_14_R1" -> "cU";
                    case "v1_15_R1", "v1_16_R1", "v1_16_R2", "v1_16_R3", "v1_17_R1" -> "getRaisedHand";
                    case "v1_18_R1" -> "eM";
                    case "v1_18_R2" -> "eN";
                    case "v1_19_R1" -> "eU";
                    case "v1_19_R2" -> "fa";
                    case "v1_19_R3" -> "ff";
                    case "v1_20_R1" -> "fj";
                    case "v1_20_R2" -> "fn";
                    case "v1_20_R3" -> "fo";
                    case "v1_20_R4" -> "fw";
                    case "v1_21_R1" -> "fs";
                    case "v1_21_R2", "v1_21_R3", "v1_21_R4" -> "fA";
                    case "v1_21_R5" -> "fH";
                    case "v1_21_R6" -> "fP";
                    case "v1_21_R7" -> "ga";
                    default -> throw new IllegalStateException("You are using an unsupported server version: " + nmsPackage + "/" + version.getReleaseName());
                } : "getUsedItemHand");

                getItemUsageHand = player -> {
                    try {
                        return isUsingItem.test(player)
                                ? ((Enum<?>) method.invoke(getHandle.invoke(player))).ordinal() == 0
                                  ? InteractionHand.MAIN_HAND
                                  : InteractionHand.OFF_HAND
                                : null;
                    } catch (IllegalAccessException | InvocationTargetException e) {
                        throw new RuntimeException(e);
                    }
                };
            }

            if (version.isOlderThan(ServerVersion.V_1_13)) {
                getItemUsageType = player -> null;
            } else if (ReflectionUtils.hasMethod(LivingEntity.class, "getActiveItem")) {
                getItemUsageType = player -> BukkitItemTypeCache.resolve(player.getActiveItem(), version);
            } else {
                // Spigot defined getItemInUse() on HumanEntity in 1.17-1.20.3 before moving it to LivingEntity in 1.20.4.
                Method getItemInUseMethod = ReflectionUtils.getMethod(Player.class, "getItemInUse");
                if (getItemInUseMethod != null) {
                    getItemInUseMethod.setAccessible(true);
                    MethodHandle getItemInUseHandle = MethodHandles.lookup().unreflect(getItemInUseMethod)
                            .asType(MethodType.methodType(org.bukkit.inventory.ItemStack.class, Player.class));
                    getItemUsageType = player -> {
                        try {
                            return BukkitItemTypeCache.resolve(
                                    (org.bukkit.inventory.ItemStack) getItemInUseHandle.invokeExact(player), version);
                        } catch (RuntimeException | Error e) {
                            throw e;
                        } catch (Throwable t) {
                            throw new RuntimeException(t);
                        }
                    };
                } else {
                    getItemUsageType = player -> null;
                }
            }

            if (PaperUtils.PAPER && version.isNewerThan(ServerVersion.V_1_17)) {
                resetItemUsage = LivingEntity::clearActiveItem;
            } else {
                Method method = clazz.getMethod(obfuscated ? switch (nmsPackage) {
                    case "v1_8_R3" -> "bV";
                    case "v1_9_R1" -> "cz";
                    case "v1_9_R2" -> "cA";
                    case "v1_10_R1" -> "cE";
                    case "v1_11_R1" -> "cF";
                    case "v1_12_R1" -> "cN";
                    case "v1_13_R1", "v1_13_R2" -> "da";
                    case "v1_14_R1" -> "dp";
                    case "v1_15_R1" -> "dH";
                    case "v1_16_R1", "v1_16_R2", "v1_16_R3", "v1_17_R1" -> "clearActiveItem";
                    case "v1_18_R1" -> "eR";
                    case "v1_18_R2" -> "eS";
                    case "v1_19_R1" -> "eZ";
                    case "v1_19_R2" -> "ff";
                    case "v1_19_R3" -> "fk";
                    case "v1_20_R1" -> "fo";
                    case "v1_20_R2" -> "fs";
                    case "v1_20_R3" -> "ft";
                    case "v1_20_R4" -> "fB";
                    case "v1_21_R1" -> "fx";
                    case "v1_21_R2", "v1_21_R3", "v1_21_R4" -> "fF";
                    case "v1_21_R5" -> "fM";
                    case "v1_21_R6" -> "fU";
                    case "v1_21_R7" -> "gf";
                    default -> throw new IllegalStateException("You are using an unsupported server version: " + nmsPackage + "/" + version.getReleaseName());
                } : "stopUsingItem");

                if (legacy) { // 1.8.8
                    resetItemUsage = player -> {
                        Runnable task = () -> {
                            try {
                                boolean wasUsing = isUsingItem.test(player);
                                method.invoke(getHandle.invoke(player));

                                // In 1.8 we need to resync item usage manually for <= 1.8 clients,
                                // only do so if the player was using an item before stopping usage.
                                if (wasUsing) {
                                    resyncLegacyHeldSlot(player);
                                }
                            } catch (IllegalAccessException | InvocationTargetException e) {
                                throw new RuntimeException(e);
                            }
                        };
                        if (Bukkit.isPrimaryThread()) {
                            task.run();
                        } else {
                            GrimPlayer grimPlayer = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(player.getUniqueId());
                            if (grimPlayer != null && grimPlayer.platformPlayer != null) {
                                GrimAPI.INSTANCE.getScheduler().getEntityScheduler().execute(
                                        grimPlayer.platformPlayer, GrimAPI.INSTANCE.getGrimPlugin(), task, null, 0);
                            }
                        }
                    };
                } else { // 1.9+
                    resetItemUsage = player -> {
                        try {
                            method.invoke(getHandle.invoke(player));
                        } catch (IllegalAccessException | InvocationTargetException e) {
                            throw new RuntimeException(e);
                        }
                    };
                }
            }
        } catch (Throwable t) {
            throw t instanceof RuntimeException e ? e : new RuntimeException(t);
        }
    }
}
