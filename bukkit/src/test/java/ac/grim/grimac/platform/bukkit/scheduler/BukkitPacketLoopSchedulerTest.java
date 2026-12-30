package ac.grim.grimac.platform.bukkit.scheduler.bukkit;

import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class BukkitPacketLoopSchedulerTest {

    interface DummyPacketListener {}

    interface DummyPacket {
        void handle(DummyPacketListener listener);

        default boolean isSkippable() {
            return false;
        }
    }

    static final class DummyPacketProcessor {
        public boolean executeSinglePacket() {
            return true;
        }

        public boolean isSameThread() {
            return false;
        }

        public boolean a() {
            return false;
        }

        public void customSchedule(DummyPacketListener listener, DummyPacket packet) {
        }
    }

    // Keep the two platform signatures on separate processors. Class.getMethods() has no defined order.
    static final class DummyFoliaProcessor {
        public boolean foliaSchedule(DummyPacketListener listener, DummyPacket packet) {
            return true;
        }
    }

    static class DummyServer {
        public DummyPacketProcessor bv() {
            return new DummyPacketProcessor();
        }
    }

    static class DummyBasePlayer {
        private DummyPacketListener hiddenConnection;
    }

    static final class DummyEntityPlayer extends DummyBasePlayer {
        public String unrelated;
    }

    @Test
    void findsObfuscatedPacketProcessorGetterByReturnType() {
        Method getter = BukkitPacketLoopScheduler.findPacketProcessorGetter(DummyServer.class, DummyPacketProcessor.class);
        assertNotNull(getter);
        assertEquals("bv", getter.getName());
    }

    @Test
    void findsInheritedConnectionFieldByPacketListenerType() throws NoSuchFieldException {
        Field connection = BukkitPacketLoopScheduler.findConnectionField(
                DummyEntityPlayer.class, DummyPacketListener.class, true);
        assertNotNull(connection);
        assertEquals("hiddenConnection", connection.getName());
    }

    @Test
    void findsScheduleIfPossibleByParameterTypes() throws NoSuchMethodException {
        Method schedule = BukkitPacketLoopScheduler.findScheduleIfPossibleMethod(
                DummyPacketProcessor.class, DummyPacketListener.class, DummyPacket.class, false);
        assertNotNull(schedule);
        assertEquals("customSchedule", schedule.getName());
    }

    @Test
    void cachedProxyConstructorCreatesWorkingPacketProxyWithDefaultMethods() throws Throwable {
        MethodHandle ctor = BukkitPacketLoopScheduler.resolveProxyConstructor(DummyPacket.class);
        assertNotNull(ctor);
        AtomicInteger handled = new AtomicInteger();
        InvocationHandler handler = (proxy, method, args) -> {
            if ("handle".equals(method.getName())) {
                handled.incrementAndGet();
                return null;
            }
            return InvocationHandler.invokeDefault(proxy, method, args);
        };
        Object raw = ctor.invokeExact(handler);
        DummyPacket packet = assertInstanceOf(DummyPacket.class, raw);
        assertFalse(packet.isSkippable());
        packet.handle(new DummyPacketListener() {});
        assertEquals(1, handled.get());
    }

    @Test
    void adaptedMethodHandleDropsBooleanReturnLikeFoliaScheduleIfPossible() throws Throwable {
        Method foliaMethod = BukkitPacketLoopScheduler.findScheduleIfPossibleMethod(
                DummyFoliaProcessor.class, DummyPacketListener.class, DummyPacket.class, false);
        assertEquals("foliaSchedule", foliaMethod.getName());
        MethodHandle handle = MethodHandles.lookup().unreflect(foliaMethod)
                .asType(MethodType.methodType(void.class, Object.class, Object.class, Object.class));
        Object processor = new DummyFoliaProcessor();
        Object listener = new DummyPacketListener() {};
        Object packet = new DummyPacket() {
            @Override
            public void handle(DummyPacketListener l) {}
        };
        assertDoesNotThrow(() -> {
            handle.invokeExact(processor, listener, packet);
        });
    }
}
