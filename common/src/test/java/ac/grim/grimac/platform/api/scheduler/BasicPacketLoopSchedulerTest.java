package ac.grim.grimac.platform.api.scheduler;

import ac.grim.grimac.api.plugin.GrimPlugin;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class BasicPacketLoopSchedulerTest {

    private static final class QueueScheduler extends BasicPacketLoopScheduler {
        final List<PacketLoopTaskHandle> queued = new ArrayList<>();

        @Override
        protected void injectIntoPacketLoop(@NotNull PlatformPlayer player, @NotNull PacketLoopTaskHandle handle) {
            synchronized (queued) {
                queued.add(handle);
            }
        }

        void drain() {
            List<PacketLoopTaskHandle> snapshot;
            synchronized (queued) {
                snapshot = new ArrayList<>(queued);
                queued.clear();
            }
            snapshot.forEach(PacketLoopTaskHandle::run);
        }
    }

    @Test
    void pluginCancelCancelsQueuedHandlesWithoutAffectingNewRunsOrOtherInstances() {
        QueueScheduler first = new QueueScheduler();
        QueueScheduler second = new QueueScheduler();
        GrimPlugin pluginA = mock(GrimPlugin.class);
        GrimPlugin pluginB = mock(GrimPlugin.class);
        PlatformPlayer player = mock(PlatformPlayer.class);

        AtomicInteger executed = new AtomicInteger();
        TaskHandle a1 = first.run(pluginA, player, executed::incrementAndGet);
        TaskHandle a2 = second.run(pluginA, player, executed::incrementAndGet);
        TaskHandle b1 = first.run(pluginB, player, executed::incrementAndGet);

        first.cancel(pluginA);
        assertTrue(a1.isCancelled());
        assertFalse(a2.isCancelled());
        assertFalse(b1.isCancelled());

        TaskHandle aAfterCancel = first.run(pluginA, player, executed::incrementAndGet);
        assertFalse(aAfterCancel.isCancelled());

        first.drain();
        second.drain();
        assertEquals(3, executed.get());
    }

    @Test
    void individualCancelAndCancelAllSkipExecution() {
        QueueScheduler scheduler = new QueueScheduler();
        GrimPlugin pluginA = mock(GrimPlugin.class);
        GrimPlugin pluginB = mock(GrimPlugin.class);
        PlatformPlayer player = mock(PlatformPlayer.class);

        AtomicInteger executed = new AtomicInteger();
        TaskHandle single = scheduler.run(pluginA, player, executed::incrementAndGet);
        single.cancel();
        assertTrue(single.isCancelled());

        TaskHandle a = scheduler.run(pluginA, player, executed::incrementAndGet);
        TaskHandle b = scheduler.run(pluginB, player, executed::incrementAndGet);
        scheduler.cancelAll();
        assertTrue(a.isCancelled());
        assertTrue(b.isCancelled());

        scheduler.drain();
        assertEquals(0, executed.get());
    }

    @Test
    void concurrentRunAndCancelNeverLeaveStaleUncancelledHandle() throws Exception {
        QueueScheduler scheduler = new QueueScheduler();
        GrimPlugin plugin = mock(GrimPlugin.class);
        PlatformPlayer player = mock(PlatformPlayer.class);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 2; t++) {
                futures.add(pool.submit(() -> {
                    await(start);
                    for (int i = 0; i < 2000; i++) {
                        scheduler.run(plugin, player, () -> {});
                    }
                }));
                futures.add(pool.submit(() -> {
                    await(start);
                    for (int i = 0; i < 2000; i++) {
                        scheduler.cancel(plugin);
                    }
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
            scheduler.cancel(plugin);
            for (BasicPacketLoopScheduler.PacketLoopTaskHandle handle : scheduler.queued) {
                assertTrue(handle.isCancelled());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
