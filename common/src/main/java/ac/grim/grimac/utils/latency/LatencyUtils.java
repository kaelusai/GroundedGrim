package ac.grim.grimac.utils.latency;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.anticheat.LogUtil;
import ac.grim.grimac.utils.anticheat.MessageUtil;
import ac.grim.grimac.utils.common.arguments.CommonGrimArguments;
import io.netty.channel.Channel;
import io.netty.channel.EventLoop;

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
        EventLoop loop = null;
        synchronized (transactionMap) {
            if (player.lastTransactionReceived.get() < transaction) {
                insertOrdered(new TransactionTask(transaction, runnable));
                return;
            }
            if (!async) {
                if (player.user != null && player.user.getChannel() instanceof Channel channel) {
                    if (!channel.isRegistered()) return;
                    loop = channel.eventLoop();
                    if (loop.isShuttingDown()) return;
                }
                // GrimPlayer publishes the ACK before it drains transactionMap. An immediate
                // task must not jump ahead of older work for the same or an earlier transaction.
                if (!transactionMap.isEmpty() && transactionMap.peekFirst().transactionId <= transaction) {
                    insertOrdered(new TransactionTask(transaction, runnable));
                    return;
                }
            }
        }

        if (async) {
            player.runSafely(runnable);
        } else {
            runOnEventLoopOrInline(loop, runnable);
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

    private void runOnEventLoopOrInline(EventLoop loop, Runnable runnable) {
        if (loop == null || loop.inEventLoop()) {
            if (loop != null && immediateTasks.isEmpty()) {
                runTaskSafely(runnable);
                return;
            }
            immediateTasks.add(runnable);
            drainImmediateTasks();
            return;
        }
        ImmediateSubmission task = new ImmediateSubmission(runnable);
        try {
            loop.execute(task);
        } catch (RejectedExecutionException ignored) {
            return;
        }
        task.publish();
    }

    private final class ImmediateSubmission implements Runnable {
        private final Runnable runnable;
        private boolean started;
        private boolean published;

        private ImmediateSubmission(Runnable runnable) {
            this.runnable = runnable;
        }

        // Make the task visible to other drains only after the EventLoop accepts it.
        private synchronized void publish() {
            if (started) return;
            immediateTasks.add(runnable);
            published = true;
        }

        @Override
        public void run() {
            boolean queued;
            synchronized (this) {
                started = true;
                queued = published;
            }
            if (queued) {
                drainImmediateTasks();
            } else {
                // The EventLoop got here before execute() returned to the producer.
                runTaskSafely(runnable);
            }
        }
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
