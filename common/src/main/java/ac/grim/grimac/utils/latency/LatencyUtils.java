package ac.grim.grimac.utils.latency;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.anticheat.LogUtil;
import ac.grim.grimac.utils.anticheat.MessageUtil;
import ac.grim.grimac.utils.common.arguments.CommonGrimArguments;
import io.netty.channel.Channel;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;

public class LatencyUtils {
    private final ArrayDeque<TransactionTask> transactionMap = new ArrayDeque<>();
    private final ConcurrentLinkedQueue<Runnable> immediateTasks = new ConcurrentLinkedQueue<>();
    private final GrimPlayer player;

    public LatencyUtils(GrimPlayer player) {
        this.player = player;
    }

    public void addRealTimeTask(int transaction, Runnable runnable) {
        addRealTimeTask(transaction, false, runnable);
    }

    public void addRealTimeTaskAsync(int transaction, Runnable runnable) {
        addRealTimeTask(transaction, true, runnable);
    }

    public void addRealTimeTask(int transaction, boolean async, Runnable runnable) {
        boolean runNow;
        synchronized (transactionMap) {
            runNow = player.lastTransactionReceived.get() >= transaction;
            if (!runNow) {
                insertOrdered(new TransactionTask(transaction, runnable));
            }
        }

        if (runNow) {
            if (async) {
                player.runSafely(runnable);
            } else {
                immediateTasks.add(runnable);
                runOnEventLoopOrInline(this::drainImmediateTasks);
            }
        }
    }

    private void insertOrdered(TransactionTask task) {
        if (transactionMap.isEmpty() || transactionMap.peekLast().transactionId <= task.transactionId) {
            transactionMap.addLast(task);
            return;
        }
        // Rare out-of-order enqueue from concurrent callers: preserve monotonic order for early break in handleNettySyncTransaction.
        ArrayDeque<TransactionTask> tail = new ArrayDeque<>();
        while (!transactionMap.isEmpty() && transactionMap.peekLast().transactionId > task.transactionId) {
            tail.addFirst(transactionMap.removeLast());
        }
        transactionMap.addLast(task);
        transactionMap.addAll(tail);
    }

    private void runOnEventLoopOrInline(Runnable runnable) {
        Object channelObj = player.user != null ? player.user.getChannel() : null;
        if (channelObj instanceof Channel channel) {
            if (!channel.isRegistered()) {
                return;
            }
            if (channel.eventLoop().inEventLoop()) {
                runnable.run();
                return;
            }
            if (!channel.eventLoop().isShuttingDown()) {
                try {
                    channel.eventLoop().execute(runnable);
                } catch (RejectedExecutionException ignored) {
                    // EventLoop shut down between isShuttingDown() and execute()
                }
            }
            return;
        }
        runnable.run();
    }

    private void drainImmediateTasks() {
        Runnable task;
        while ((task = immediateTasks.poll()) != null) {
            runTaskSafely(task);
        }
    }

    private void runTaskSafely(Runnable runnable) {
        try {
            runnable.run();
        } catch (Exception e) {
            LogUtil.error("An error has occurred when running transactions for player: " + player.user.getName(), e);
            if (CommonGrimArguments.KICK_ON_TRANSACTION_ERRORS.value()) {
                player.disconnect(MessageUtil.miniMessage(MessageUtil.replacePlaceholders(player, GrimAPI.INSTANCE.getConfigManager().getDisconnectPacketError())));
            }
        }
    }

    public void handleNettySyncTransaction(int transaction) {
        drainImmediateTasks();

        List<Runnable> batch = null;
        synchronized (transactionMap) {
            Iterator<TransactionTask> iterator = transactionMap.iterator();
            while (iterator.hasNext()) {
                TransactionTask task = iterator.next();

                if (transaction + 1 < task.transactionId)
                    break;

                if (transaction == task.transactionId - 1)
                    continue;

                if (batch == null) {
                    batch = new ArrayList<>();
                }
                batch.add(task.runnable);
                iterator.remove();
            }
        }

        if (batch == null) return;

        for (Runnable runnable : batch) {
            runTaskSafely(runnable);
        }
    }

    private record TransactionTask(int transactionId, Runnable runnable) {}
}
