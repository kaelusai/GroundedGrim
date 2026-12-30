package ac.grim.grimac.platform.bukkit.scheduler.folia;

import ac.grim.grimac.platform.bukkit.scheduler.bukkit.BukkitPacketLoopScheduler;
import ac.grim.grimac.utils.reflection.ReflectionUtils;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.*;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

public class FoliaPacketLoopScheduler extends BukkitPacketLoopScheduler {

    @Override
    protected BiConsumer<Player, Runnable> createScheduler() throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        Class<?> craftPlayer = ReflectionUtils.getClass("org.bukkit.craftbukkit.entity.CraftPlayer");
        final String nmsPackage;
        if (craftPlayer != null) {
            nmsPackage = null;
        } else {
            nmsPackage = Bukkit.getServer().getClass().getPackageName().split("\\.")[3];
            craftPlayer = Class.forName("org.bukkit.craftbukkit." + nmsPackage + ".entity.CraftPlayer");
        }

        Class<?> packetProcessorClass = ReflectionUtils.getClass("net.minecraft.network.PacketProcessor");
        Field packetProcessorField = packetProcessorClass != null ? findFieldOrNull(craftPlayer, "packetProcessor") : null;

        if (packetProcessorField == null) {
            Class<?> craftEntity = Class.forName(Bukkit.getServer().getClass().getPackageName() + ".entity.CraftEntity");
            Field taskSchedulerField = craftEntity.getField("taskScheduler");
            taskSchedulerField.setAccessible(true);
            Class<?> entityScheduler = Class.forName("io.papermc.paper.threadedregions.EntityScheduler");
            Method scheduleMethod = entityScheduler.getDeclaredMethod("schedule", Consumer.class, Consumer.class, long.class);
            scheduleMethod.setAccessible(true);

            MethodHandle taskSchedulerGetter = lookup.unreflectGetter(taskSchedulerField)
                    .asType(MethodType.methodType(Object.class, Player.class));
            // Folia's EntityScheduler#schedule returns boolean, so adapt the return type to void for invokeExact.
            MethodHandle scheduleHandle = lookup.unreflect(scheduleMethod)
                    .asType(MethodType.methodType(void.class, Object.class, Consumer.class, Consumer.class, long.class));

            return (player, runnable) -> {
                if (Bukkit.isOwnedByCurrentRegion(player)) {
                    runnable.run();
                    return;
                }
                try {
                    Object instance = taskSchedulerGetter.invokeExact(player);
                    if (instance == null) return;
                    Consumer<?> task = ignored -> runnable.run();
                    scheduleHandle.invokeExact(instance, task, (Consumer<?>) null, 1L);
                } catch (RejectedExecutionException ignored) {
                } catch (RuntimeException | Error e) {
                    throw e;
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
            };
        }

        final Method getHandle = craftPlayer.getMethod("getHandle");
        getHandle.setAccessible(true);
        final boolean obfuscated = nmsPackage != null;
        final Class<?> entityPlayer = getHandle.getReturnType();
        final Class<?> packetListener = Class.forName("net.minecraft.network.PacketListener");
        final Class<?> packet = Class.forName("net.minecraft.network.protocol.Packet");
        final Field connection = findConnectionField(entityPlayer, packetListener, obfuscated);

        MethodHandle getHandleMh = lookup.unreflect(getHandle)
                .asType(MethodType.methodType(Object.class, Player.class));
        MethodHandle connectionGetter = lookup.unreflectGetter(connection)
                .asType(MethodType.methodType(Object.class, Object.class));

        // Prefer CraftPlayer.schedulePacket so Folia marks regionData.setHasPackets() for tasks triggered outside normal packet reads.
        Method schedulePacket = findMethodOrNull(craftPlayer, "schedulePacket", packetListener, packet);
        if (schedulePacket != null) {
            schedulePacket.setAccessible(true);
            MethodHandle schedulePacketHandle = lookup.unreflect(schedulePacket)
                    .asType(MethodType.methodType(void.class, Player.class, Object.class, Object.class));
            return (player, runnable) -> {
                if (Bukkit.isOwnedByCurrentRegion(player)) {
                    runnable.run();
                    return;
                }
                try {
                    Object handle = getHandleMh.invokeExact(player);
                    if (handle == null) return;
                    Object listener = connectionGetter.invokeExact(handle);
                    if (listener == null) return;
                    schedulePacketHandle.invokeExact(player, listener, createPacket(runnable));
                } catch (RejectedExecutionException ignored) {
                } catch (RuntimeException | Error e) {
                    throw e;
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
            };
        }

        packetProcessorField.setAccessible(true);
        Method scheduleIfPossible = findScheduleIfPossibleMethod(packetProcessorClass, packetListener, packet, obfuscated);
        scheduleIfPossible.setAccessible(true);
        MethodHandle packetProcessorGetter = lookup.unreflectGetter(packetProcessorField)
                .asType(MethodType.methodType(Object.class, Player.class));
        // Folia's PacketProcessor#scheduleIfPossible returns boolean, so adapt the return type to void for invokeExact.
        MethodHandle scheduleIfPossibleHandle = lookup.unreflect(scheduleIfPossible)
                .asType(MethodType.methodType(void.class, Object.class, Object.class, Object.class));

        return (player, runnable) -> {
            if (Bukkit.isOwnedByCurrentRegion(player)) {
                runnable.run();
                return;
            }
            try {
                Object packetProcessor = packetProcessorGetter.invokeExact(player);
                if (packetProcessor == null) return;
                Object handle = getHandleMh.invokeExact(player);
                if (handle == null) return;
                Object listener = connectionGetter.invokeExact(handle);
                if (listener == null) return;
                scheduleIfPossibleHandle.invokeExact(packetProcessor, listener, createPacket(runnable));
            } catch (RejectedExecutionException ignored) {
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        };
    }

    private static Field findFieldOrNull(Class<?> owner, String name) {
        try {
            return owner.getField(name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Method findMethodOrNull(Class<?> owner, String name, Class<?>... params) {
        try {
            return owner.getMethod(name, params);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }
}
