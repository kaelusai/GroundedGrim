package ac.grim.grimac.utils.latency;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import com.github.retrooper.packetevents.protocol.player.User;
import io.netty.channel.Channel;
import io.netty.channel.EventLoop;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LatencyUtilsConcurrencyTest {
    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
    }

    private static GrimPlayer playerOn(EventLoop loop) throws ReflectiveOperationException {
        Channel channel = mock(Channel.class);
        when(channel.isRegistered()).thenReturn(true);
        when(channel.eventLoop()).thenReturn(loop);
        User user = mock(User.class);
        when(user.getChannel()).thenReturn(channel);
        GrimPlayer player = GrimPlayerFixture.player();
        GrimPlayerFixture.set(player, "user", user);
        player.lastTransactionReceived.set(10);
        return player;
    }

    @Test
    void publishedAckKeepsDueWorkAheadOfNewCallbacks() throws Exception {
        EventLoop loop = mock(EventLoop.class);
        GrimPlayer player = playerOn(loop);
        LatencyUtils latency = new LatencyUtils(player);
        List<Integer> order = new ArrayList<>();
        latency.addRealTimeTask(13, () -> order.add(13));
        latency.addRealTimeTask(11, () -> order.add(11));
        // GrimPlayer publishes the ACK before replaying interactions and draining the queue.
        player.lastTransactionReceived.set(12);
        latency.addRealTimeTask(12, () -> order.add(12));
        when(loop.inEventLoop()).thenReturn(true);
        latency.addRealTimeTask(12, () -> order.add(-12));
        latency.handleNettySyncTransaction(12);
        assertEquals(List.of(11, 12, -12), order);
        player.lastTransactionReceived.set(13);
        latency.handleNettySyncTransaction(13);
        assertEquals(List.of(11, 12, -12, 13), order);
    }

    @Test
    void overlappingExecuteCallsKeepFifoAcrossProducersAndEventLoop() throws Exception {
        EventLoop loop = mock(EventLoop.class);
        AtomicBoolean onLoop = new AtomicBoolean();
        when(loop.inEventLoop()).thenAnswer(call -> onLoop.get());
        GrimPlayer player = playerOn(loop);
        LatencyUtils latency = new LatencyUtils(player);
        List<String> order = new ArrayList<>();
        ArrayDeque<Runnable> worker = new ArrayDeque<>();
        CountDownLatch accepted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            worker.add(call.getArgument(0));
            if (worker.size() == 1) {
                accepted.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
            }
            return null;
        }).when(loop).execute(any(Runnable.class));

        ExecutorService producer = Executors.newSingleThreadExecutor();
        try {
            Future<?> first = producer.submit(() -> latency.addRealTimeTask(10, () -> order.add("load")));
            assertTrue(accepted.await(5, TimeUnit.SECONDS));
            latency.addRealTimeTask(10, () -> order.add("unload"));
            onLoop.set(true);
            latency.addRealTimeTask(10, () -> order.add("inline"));
            latency.addRealTimeTask(11, () -> order.add("ack"));
            player.lastTransactionReceived.set(11);
            latency.handleNettySyncTransaction(11);
            release.countDown();
            first.get(5, TimeUnit.SECONDS);
            while (!worker.isEmpty()) worker.remove().run();
            assertEquals(List.of("load", "unload", "inline", "ack"), order);
        } finally {
            release.countDown();
            producer.shutdownNow();
        }
    }

    @Test
    void aDrainCannotStealARejectedSubmissionEvenWithTheSameCallback() throws Exception {
        EventLoop loop = mock(EventLoop.class);
        LatencyUtils latency = new LatencyUtils(playerOn(loop));
        List<Integer> order = new ArrayList<>();
        ArrayDeque<Runnable> worker = new ArrayDeque<>();
        doAnswer(call -> {
            if (!worker.isEmpty()) {
                worker.remove().run();
                throw new RejectedExecutionException();
            }
            worker.add(call.getArgument(0));
            return null;
        }).when(loop).execute(any(Runnable.class));
        Runnable task = () -> order.add(10);
        latency.addRealTimeTask(10, task);
        latency.addRealTimeTask(10, task);
        latency.handleNettySyncTransaction(11);
        assertEquals(List.of(10), order);
    }

    @Test
    void rejectingHeadWakesAcceptedWorkWithoutAnotherAck() throws Exception {
        EventLoop loop = mock(EventLoop.class);
        GrimPlayer player = playerOn(loop);
        LatencyUtils latency = new LatencyUtils(player);
        List<Integer> order = new ArrayList<>();
        latency.addRealTimeTask(11, () -> order.add(11));
        doAnswer(call -> {
            player.lastTransactionReceived.set(11);
            latency.handleNettySyncTransaction(11);
            throw new RejectedExecutionException();
        }).doAnswer(call -> {
            call.getArgument(0, Runnable.class).run();
            return null;
        }).when(loop).execute(any(Runnable.class));
        latency.addRealTimeTask(10, () -> order.add(10));
        assertEquals(List.of(11), order);
    }

    @Test
    void rejectedWakeupLeavesOnlyAcceptedWorkForTheNextAck() throws Exception {
        EventLoop loop = mock(EventLoop.class);
        GrimPlayer player = playerOn(loop);
        LatencyUtils latency = new LatencyUtils(player);
        List<Integer> order = new ArrayList<>();
        latency.addRealTimeTask(11, () -> order.add(11));
        doAnswer(call -> {
            player.lastTransactionReceived.set(11);
            latency.handleNettySyncTransaction(11);
            throw new RejectedExecutionException();
        }).doThrow(new RejectedExecutionException()).when(loop).execute(any(Runnable.class));
        latency.addRealTimeTask(10, () -> order.add(10));
        latency.handleNettySyncTransaction(12);
        assertEquals(List.of(11), order);
    }

    @Test
    void unexpectedExecuteFailureReleasesReservationAndPreservesCause() throws Exception {
        EventLoop loop = mock(EventLoop.class);
        GrimPlayer player = playerOn(loop);
        LatencyUtils latency = new LatencyUtils(player);
        List<Integer> order = new ArrayList<>();
        IllegalStateException failure = new IllegalStateException("submit");
        IllegalStateException wakeFailure = new IllegalStateException("wake");
        latency.addRealTimeTask(11, () -> order.add(11));
        doAnswer(call -> {
            player.lastTransactionReceived.set(11);
            latency.handleNettySyncTransaction(11);
            throw failure;
        }).doThrow(wakeFailure).when(loop).execute(any(Runnable.class));
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> latency.addRealTimeTask(10, () -> order.add(10))));
        assertArrayEquals(new Throwable[]{wakeFailure}, failure.getSuppressed());
        when(loop.inEventLoop()).thenReturn(true);
        latency.addRealTimeTask(11, () -> order.add(12));
        assertEquals(List.of(11, 12), order);
    }

    @Test
    void asyncRetainsPlayerDispatchForAcknowledgedTasksOnly() throws Exception {
        GrimPlayer player = GrimPlayerFixture.player();
        player.lastTransactionReceived.set(10);
        LatencyUtils latency = new LatencyUtils(player);
        Runnable immediate = mock(Runnable.class);
        Runnable future = mock(Runnable.class);
        latency.addRealTimeTaskAsync(10, immediate);
        latency.addRealTimeTaskAsync(11, future);
        verify(player).runSafely(immediate);
        verify(player, never()).runSafely(future);
        verifyNoInteractions(future);
        player.lastTransactionReceived.set(11);
        latency.handleNettySyncTransaction(11);
        verify(future).run();
    }

    @Test
    void unavailableChannelCannotLeakAnImmediateCallbackIntoASubsequentAck() throws Exception {
        EventLoop loop = mock(EventLoop.class);
        GrimPlayer player = playerOn(loop);
        Channel channel = (Channel) player.user.getChannel();
        LatencyUtils latency = new LatencyUtils(player);
        when(channel.isRegistered()).thenReturn(false, true);
        latency.addRealTimeTask(10, () -> fail("unregistered"));
        when(loop.isShuttingDown()).thenReturn(true);
        latency.addRealTimeTask(10, () -> fail("shutting down"));
        latency.handleNettySyncTransaction(11);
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
