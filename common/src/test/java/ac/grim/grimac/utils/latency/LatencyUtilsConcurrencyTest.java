package ac.grim.grimac.utils.latency;

import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.testutil.GrimPlayerFixture;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class LatencyUtilsConcurrencyTest {
    @BeforeAll
    static void init() {
        GrimPlayerFixture.initializePacketEvents();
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
