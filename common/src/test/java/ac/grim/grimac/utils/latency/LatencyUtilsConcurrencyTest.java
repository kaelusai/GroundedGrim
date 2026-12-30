package ac.grim.grimac.utils.latency;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import com.github.retrooper.packetevents.protocol.player.User;
import io.netty.channel.Channel;
import io.netty.channel.DefaultEventLoop;
import io.netty.channel.EventLoop;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LatencyUtilsConcurrencyTest {
    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
    }

    @Test
    void offThreadEnqueueDuringAckDoesNotOvertakeQueuedWork() throws Exception {
        DefaultEventLoop loop = new DefaultEventLoop();
        CountDownLatch enqueued = new CountDownLatch(1);
        try {
            Channel channel = mock(Channel.class);
            when(channel.isRegistered()).thenReturn(true);
            when(channel.eventLoop()).thenReturn(loop);
            User user = mock(User.class);
            when(user.getChannel()).thenReturn(channel);
            GrimPlayer player = GrimPlayerFixture.player();
            GrimPlayerFixture.set(player, "user", user);
            player.lastTransactionReceived.set(9);
            LatencyUtils latency = new LatencyUtils(player);
            List<String> order = new ArrayList<>();
            latency.addRealTimeTask(10, () -> order.add("load"));

            // GrimPlayer publishes the ACK before replaying interactions and draining transaction tasks.
            CountDownLatch acknowledged = new CountDownLatch(1);
            Future<?> ack = loop.submit(() -> {
                player.lastTransactionReceived.set(10);
                acknowledged.countDown();
                assertTrue(enqueued.await(5, TimeUnit.SECONDS));
                latency.handleNettySyncTransaction(10);
                return null;
            });
            assertTrue(acknowledged.await(5, TimeUnit.SECONDS));
            latency.addRealTimeTask(10, () -> order.add("unload"));
            enqueued.countDown();
            ack.get(5, TimeUnit.SECONDS);
            loop.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals(List.of("load", "unload"), order);
        } finally {
            enqueued.countDown();
            loop.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        }
    }

    @Test
    void inLoopTaskAfterSkippedAckStaysBehindDueWorkAndAheadOfFutureWork() throws Exception {
        GrimPlayer player = GrimPlayerFixture.player();
        player.lastTransactionReceived.set(7);
        LatencyUtils latency = new LatencyUtils(player);
        List<Integer> order = new ArrayList<>();
        latency.addRealTimeTask(11, () -> order.add(11));
        latency.addRealTimeTask(8, () -> order.add(8));
        player.lastTransactionReceived.set(10);
        latency.addRealTimeTask(10, () -> order.add(10));
        latency.handleNettySyncTransaction(10);
        assertEquals(List.of(8, 10), order);
        latency.addRealTimeTask(10, () -> order.add(-10));
        assertEquals(List.of(8, 10, -10), order);
        player.lastTransactionReceived.set(11);
        latency.handleNettySyncTransaction(11);
        assertEquals(List.of(8, 10, -10, 11), order);
    }

    @Test
    void immediateTaskRejectedByUnregisteredChannelDoesNotRunOnNextAck() throws Exception {
        Channel channel = mock(Channel.class);
        when(channel.isRegistered()).thenReturn(false);
        User user = mock(User.class);
        when(user.getChannel()).thenReturn(channel);
        GrimPlayer player = GrimPlayerFixture.player();
        GrimPlayerFixture.set(player, "user", user);
        player.lastTransactionReceived.set(10);
        LatencyUtils latency = new LatencyUtils(player);
        List<Integer> order = new ArrayList<>();
        latency.addRealTimeTask(10, () -> order.add(10));
        assertTrue(order.isEmpty());
        when(channel.isRegistered()).thenReturn(true);
        player.lastTransactionReceived.set(11);
        latency.handleNettySyncTransaction(11);
        assertTrue(order.isEmpty());
    }

    @Test
    void rejectedLoopSubmissionDoesNotLeakIntoNextTransaction() throws Exception {
        EventLoop loop = mock(EventLoop.class);
        doThrow(new RejectedExecutionException()).when(loop).execute(any(Runnable.class));
        Channel channel = mock(Channel.class);
        when(channel.isRegistered()).thenReturn(true);
        when(channel.eventLoop()).thenReturn(loop);
        User user = mock(User.class);
        when(user.getChannel()).thenReturn(channel);
        GrimPlayer player = GrimPlayerFixture.player();
        GrimPlayerFixture.set(player, "user", user);
        player.lastTransactionReceived.set(10);
        LatencyUtils latency = new LatencyUtils(player);
        List<Integer> order = new ArrayList<>();
        latency.addRealTimeTask(10, () -> order.add(10));
        player.lastTransactionReceived.set(11);
        latency.handleNettySyncTransaction(11);
        assertTrue(order.isEmpty());
    }

    @Test
    void acceptedDrainDoesNotRunAnotherSubmissionBeforeItsRejection() throws Exception {
        DefaultEventLoop worker = new DefaultEventLoop();
        try {
            EventLoop loop = mock(EventLoop.class);
            Channel channel = mock(Channel.class);
            when(channel.isRegistered()).thenReturn(true);
            when(channel.eventLoop()).thenReturn(loop);
            User user = mock(User.class);
            when(user.getChannel()).thenReturn(channel);
            GrimPlayer player = GrimPlayerFixture.player();
            GrimPlayerFixture.set(player, "user", user);
            player.lastTransactionReceived.set(10);
            LatencyUtils latency = new LatencyUtils(player);
            List<Integer> order = new ArrayList<>();
            AtomicReference<Runnable> accepted = new AtomicReference<>();
            doAnswer(invocation -> {
                Runnable submission = invocation.getArgument(0);
                if (accepted.compareAndSet(null, submission)) return null;
                // The worker can drain the first submission while execute is rejecting the second.
                worker.submit(accepted.get()).get(5, TimeUnit.SECONDS);
                throw new RejectedExecutionException();
            }).when(loop).execute(any(Runnable.class));
            Runnable sameCallback = () -> order.add(10);
            latency.addRealTimeTask(10, sameCallback);
            latency.addRealTimeTask(10, sameCallback);
            assertEquals(List.of(10), order);
            player.lastTransactionReceived.set(11);
            worker.submit(() -> latency.handleNettySyncTransaction(11)).get(5, TimeUnit.SECONDS);
            assertEquals(List.of(10), order);
        } finally {
            worker.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        }
    }

    @Test
    void callbacksRunWithoutHoldingTransactionMapLock() throws Exception {
        GrimPlayer player = GrimPlayerFixture.player();
        player.lastTransactionReceived.set(0);
        LatencyUtils latency = new LatencyUtils(player);

        CountDownLatch insideCallback = new CountDownLatch(1);
        CountDownLatch enqueueFinished = new CountDownLatch(1);
        List<String> executed = new ArrayList<>();

        latency.addRealTimeTask(10, () -> {
            executed.add("tx10");
            insideCallback.countDown();
            try {
                assertTrue(enqueueFinished.await(3, TimeUnit.SECONDS),
                        "Concurrent addRealTimeTask blocked while callback was running");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail(e);
            }
        });

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> writer = pool.submit(() -> {
                try {
                    assertTrue(insideCallback.await(3, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                latency.addRealTimeTask(20, () -> executed.add("tx20"));
                enqueueFinished.countDown();
            });

            player.lastTransactionReceived.set(10);
            latency.handleNettySyncTransaction(10);
            writer.get(3, TimeUnit.SECONDS);

            player.lastTransactionReceived.set(20);
            latency.handleNettySyncTransaction(20);
            assertEquals(List.of("tx10", "tx20"), executed);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void reentrantHandleNettySyncTransactionAndAddRealTimeTaskDoNotThrow() throws Exception {
        GrimPlayer player = GrimPlayerFixture.player();
        player.lastTransactionReceived.set(0);
        LatencyUtils latency = new LatencyUtils(player);
        List<String> order = new ArrayList<>();

        latency.addRealTimeTask(5, () -> {
            order.add("tx5-start");
            latency.addRealTimeTask(6, () -> order.add("tx6-nested"));
            player.lastTransactionReceived.set(6);
            latency.handleNettySyncTransaction(6);
            order.add("tx5-end");
        });
        latency.addRealTimeTask(5, () -> order.add("tx5-second"));

        player.lastTransactionReceived.set(5);
        assertDoesNotThrow(() -> latency.handleNettySyncTransaction(5));
        assertEquals(List.of("tx5-start", "tx6-nested", "tx5-end", "tx5-second"), order);
    }
}
