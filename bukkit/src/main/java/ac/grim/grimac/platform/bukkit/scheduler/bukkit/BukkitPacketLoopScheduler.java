package ac.grim.grimac.platform.bukkit.scheduler.bukkit;

import ac.grim.grimac.platform.api.player.PlatformPlayer;
import ac.grim.grimac.platform.api.scheduler.BasicPacketLoopScheduler;
import ac.grim.grimac.utils.reflection.ReflectionUtils;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.*;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

public class BukkitPacketLoopScheduler extends BasicPacketLoopScheduler {

    private final BiConsumer<Player, Runnable> schedule;

    public BukkitPacketLoopScheduler() {
        try {
            this.schedule = createScheduler();
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    protected void injectIntoPacketLoop(@NotNull PlatformPlayer player, @NotNull PacketLoopTaskHandle handle) {
        schedule.accept((Player) player.getNative(), handle);
    }

    protected static @NonNull Object createPacket(Runnable task) {
        class Holder {
            private static final @NotNull Class<?> Packet = Objects.requireNonNull(
                    ReflectionUtils.getClass("net.minecraft.network.protocol.Packet"), "Packet");
            private static final Class<?>[] PACKET_INTERFACES = new Class<?>[] { Packet };
            private static final @Nullable Object DUMMY_PACKET_TYPE = resolveDummyPacketType();
            private static final @Nullable MethodHandle PROXY_CONSTRUCTOR = resolveProxyConstructor(Packet);
        }

        InvocationHandler handler = (Object proxy, Method method, Object[] args) -> {
            // type() and handle(PacketListener), Spigot calls both of them "a"
            if (Modifier.isAbstract(method.getModifiers()) && method.getDeclaringClass().equals(Holder.Packet)) {
                if (method.getParameterCount() == 1) {
                    task.run();
                    return null;
                }
                if (method.getParameterCount() == 0) {
                    return Holder.DUMMY_PACKET_TYPE;
                }
                return null;
            }

            return invokeDefaults(proxy, method, args);
        };

        if (Holder.PROXY_CONSTRUCTOR != null) {
            try {
                return Holder.PROXY_CONSTRUCTOR.invokeExact(handler);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        return Proxy.newProxyInstance(Holder.Packet.getClassLoader(), Holder.PACKET_INTERFACES, handler);
    }

    static @Nullable MethodHandle resolveProxyConstructor(@NotNull Class<?> interfaceClass) {
        try {
            Object sample = Proxy.newProxyInstance(
                    interfaceClass.getClassLoader(), new Class<?>[] { interfaceClass }, (proxy, method, args) -> null);
            Constructor<?> ctor = sample.getClass().getConstructor(InvocationHandler.class);
            return MethodHandles.lookup().unreflectConstructor(ctor)
                    .asType(MethodType.methodType(Object.class, InvocationHandler.class));
        } catch (Throwable ignored) {
            // Named or isolated module proxies in jdk.proxyN may block unreflectConstructor, so fall back to Proxy.newProxyInstance.
            return null;
        }
    }

    private static @Nullable Object resolveDummyPacketType() {
        try {
            Class<?> packetTypeClass = ReflectionUtils.getClass("net.minecraft.network.protocol.PacketType");
            if (packetTypeClass == null) return null;

            for (Constructor<?> ctor : packetTypeClass.getConstructors()) {
                Class<?>[] params = ctor.getParameterTypes();
                if (params.length != 2 || !params[0].isEnum()) continue;

                Object flow = resolveServerboundFlow(params[0]);
                Object id = createNamespacedId(params[1], "grim", "packet_loop_task");
                if (flow != null && id != null) {
                    return ctor.newInstance(flow, id);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static @Nullable Object resolveServerboundFlow(Class<?> flowClass) {
        Object[] constants = flowClass.getEnumConstants();
        if (constants == null || constants.length == 0) return null;
        for (Object constant : constants) {
            if ("SERVERBOUND".equals(((Enum<?>) constant).name())) {
                return constant;
            }
        }
        return constants[0];
    }

    private static @Nullable Object createNamespacedId(Class<?> idClass, String namespace, String path) throws Throwable {
        for (String name : new String[] { "fromNamespaceAndPath", "tryBuild" }) {
            try {
                Method factory = idClass.getMethod(name, String.class, String.class);
                if (Modifier.isStatic(factory.getModifiers()) && idClass.isAssignableFrom(factory.getReturnType())) {
                    Object created = factory.invoke(null, namespace, path);
                    if (created != null) return created;
                }
            } catch (NoSuchMethodException ignored) {
            }
        }
        for (Method method : idClass.getMethods()) {
            if (!Modifier.isStatic(method.getModifiers())) continue;
            if (!idClass.isAssignableFrom(method.getReturnType())) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length == 2 && params[0] == String.class && params[1] == String.class) {
                Object created = method.invoke(null, namespace, path);
                if (created != null) return created;
            }
        }
        return null;
    }

    private static @Nullable Object invokeDefaults(@NonNull Object proxy, @NonNull Method method, Object @Nullable [] args) throws Throwable {
        if (method.isDefault()) {
            return InvocationHandler.invokeDefault(proxy, method, args);
        } else if (method.getDeclaringClass() == Object.class) {
            if (method.getParameterCount() == 0) {
                switch (method.getName()) {
                    case "hashCode" -> {
                        return System.identityHashCode(proxy);
                    }
                    case "toString" -> {
                        return proxy.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(proxy));
                    }
                    case "clone" -> throw new CloneNotSupportedException(proxy.getClass().getName());
                    case "finalize" -> {
                        return null;
                    }
                }
            } else if (method.getParameterCount() == 1 && "equals".equals(method.getName())) {
                return args != null && proxy == args[0];
            }
        }

        throw new UnsupportedOperationException(method.toString());
    }

    protected static @NotNull Field findConnectionField(
            @NotNull Class<?> entityPlayerClass,
            @NotNull Class<?> packetListenerClass,
            boolean obfuscated
    ) throws NoSuchFieldException {
        String preferredName = obfuscated ? "g" : "connection";
        try {
            Field preferred = entityPlayerClass.getDeclaredField(preferredName);
            if (packetListenerClass.isAssignableFrom(preferred.getType())) {
                preferred.setAccessible(true);
                return preferred;
            }
        } catch (NoSuchFieldException ignored) {
        }

        for (Class<?> cursor = entityPlayerClass; cursor != null && cursor != Object.class; cursor = cursor.getSuperclass()) {
            for (Field field : cursor.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && packetListenerClass.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    return field;
                }
            }
        }
        throw new NoSuchFieldException("Unable to locate PacketListener connection field on " + entityPlayerClass.getName());
    }

    protected static @NotNull Method findScheduleIfPossibleMethod(
            @NotNull Class<?> packetProcessorClass,
            @NotNull Class<?> packetListenerClass,
            @NotNull Class<?> packetClass,
            boolean obfuscated
    ) throws NoSuchMethodException {
        try {
            return packetProcessorClass.getMethod(obfuscated ? "a" : "scheduleIfPossible", packetListenerClass, packetClass);
        } catch (NoSuchMethodException ignored) {
        }

        for (Method method : packetProcessorClass.getMethods()) {
            if (Modifier.isStatic(method.getModifiers())) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length == 2 && params[0] == packetListenerClass && params[1] == packetClass) {
                return method;
            }
        }
        throw new NoSuchMethodException("Unable to locate scheduleIfPossible(PacketListener, Packet) on " + packetProcessorClass.getName());
    }

    protected static @Nullable Method findPacketProcessorGetter(@NotNull Class<?> serverClass, @NotNull Class<?> packetProcessorClass) {
        try {
            Method named = serverClass.getMethod("packetProcessor");
            if (named.getReturnType() == packetProcessorClass) {
                return named;
            }
        } catch (NoSuchMethodException ignored) {
        }

        for (Method method : serverClass.getMethods()) {
            if (!Modifier.isStatic(method.getModifiers())
                    && method.getParameterCount() == 0
                    && method.getReturnType() == packetProcessorClass) {
                return method;
            }
        }
        for (Class<?> cursor = serverClass; cursor != null && cursor != Object.class; cursor = cursor.getSuperclass()) {
            for (Method method : cursor.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers())
                        && method.getParameterCount() == 0
                        && method.getReturnType() == packetProcessorClass) {
                    method.setAccessible(true);
                    return method;
                }
            }
        }
        return null;
    }

    private static @NotNull BooleanSupplier resolveServerStoppingCheck(Server bukkitServer, Object nmsServer, MethodHandles.Lookup lookup) {
        if (ReflectionUtils.hasMethod(Server.class, "isStopping")) {
            return bukkitServer::isStopping;
        }

        try {
            Method isStopped = nmsServer.getClass().getMethod("isStopped");
            if (isStopped.getReturnType() == boolean.class) {
                isStopped.setAccessible(true);
                MethodHandle isStoppedHandle = lookup.unreflect(isStopped)
                        .bindTo(nmsServer)
                        .asType(MethodType.methodType(boolean.class));
                return () -> {
                    try {
                        return (boolean) isStoppedHandle.invokeExact();
                    } catch (Throwable ignored) {
                        return false;
                    }
                };
            }
        } catch (Throwable ignored) {
        }
        return () -> false;
    }

    protected BiConsumer<Player, Runnable> createScheduler() throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        Server bukkitServer = Bukkit.getServer();
        Method getServer = bukkitServer.getClass().getMethod("getServer");
        Object server = getServer.invoke(bukkitServer);
        BooleanSupplier isStopping = resolveServerStoppingCheck(bukkitServer, server, lookup);

        Class<?> packetProcessorClass = ReflectionUtils.getClass("net.minecraft.network.PacketProcessor");
        Method getPacketProcessor = packetProcessorClass != null
                ? findPacketProcessorGetter(server.getClass(), packetProcessorClass)
                : null;

        if (getPacketProcessor == null) {
            if (server instanceof Executor executor) {
                return (player, runnable) -> {
                    if (isStopping.getAsBoolean()) return;
                    try {
                        executor.execute(runnable);
                    } catch (RejectedExecutionException ignored) {
                    }
                };
            } else {
                Method postToMainThread = server.getClass().getMethod("postToMainThread", Runnable.class);
                postToMainThread.setAccessible(true);
                MethodHandle postHandle = lookup.unreflect(postToMainThread)
                        .bindTo(server)
                        .asType(MethodType.methodType(void.class, Runnable.class));
                return (player, runnable) -> {
                    if (isStopping.getAsBoolean()) return;
                    try {
                        postHandle.invokeExact(runnable);
                    } catch (RejectedExecutionException ignored) {
                    } catch (RuntimeException | Error e) {
                        throw e;
                    } catch (Throwable t) {
                        throw new RuntimeException(t);
                    }
                };
            }
        }

        Class<?> CraftPlayer = ReflectionUtils.getClass("org.bukkit.craftbukkit.entity.CraftPlayer");
        final String nmsPackage;

        if (CraftPlayer != null) {
            nmsPackage = null;
        } else {
            nmsPackage = Bukkit.getServer().getClass().getPackageName().split("\\.")[3];
            CraftPlayer = Class.forName("org.bukkit.craftbukkit." + nmsPackage + ".entity.CraftPlayer");
        }

        final Method getHandle = CraftPlayer.getMethod("getHandle");
        getHandle.setAccessible(true);
        final boolean obfuscated = nmsPackage != null;
        final Class<?> EntityPlayer = getHandle.getReturnType();

        Object packetProcessor = getPacketProcessor.invoke(server);
        final Class<?> PacketListener = Class.forName("net.minecraft.network.PacketListener");
        final Class<?> Packet = Class.forName("net.minecraft.network.protocol.Packet");
        // Keep explicit "isSameThread" when unobfuscated because Paper 1.21.11 also defines () -> boolean executeSinglePacket().
        Method isSameThread = packetProcessorClass.getMethod(obfuscated ? "a" : "isSameThread");
        isSameThread.setAccessible(true);
        Method scheduleIfPossible = findScheduleIfPossibleMethod(packetProcessorClass, PacketListener, Packet, obfuscated);
        scheduleIfPossible.setAccessible(true);
        Field connection = findConnectionField(EntityPlayer, PacketListener, obfuscated);

        MethodHandle isSameThreadHandle = lookup.unreflect(isSameThread)
                .bindTo(packetProcessor)
                .asType(MethodType.methodType(boolean.class));
        MethodHandle getHandleMh = lookup.unreflect(getHandle)
                .asType(MethodType.methodType(Object.class, Player.class));
        MethodHandle connectionGetter = lookup.unreflectGetter(connection)
                .asType(MethodType.methodType(Object.class, Object.class));
        MethodHandle scheduleHandle = lookup.unreflect(scheduleIfPossible)
                .bindTo(packetProcessor)
                .asType(MethodType.methodType(void.class, Object.class, Object.class));

        return (player, runnable) -> {
            if (isStopping.getAsBoolean()) return;
            final boolean sameThread;
            try {
                sameThread = (boolean) isSameThreadHandle.invokeExact();
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
            if (sameThread) {
                runnable.run();
                return;
            }
            try {
                Object handle = getHandleMh.invokeExact(player);
                if (handle == null) return;
                Object listener = connectionGetter.invokeExact(handle);
                if (listener == null) return;
                scheduleHandle.invokeExact(listener, createPacket(runnable));
            } catch (RejectedExecutionException ignored) {
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        };
    }
}
