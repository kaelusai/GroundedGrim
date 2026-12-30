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
import java.util.concurrent.RejectedExecutionException;

public class LatencyUtils {
    private final ArrayDeque<TransactionTask> transactionMap = new ArrayDeque<>();
    // Both queues are guarded by transactionMap. Never call execute or a callback under the lock.
    private final ArrayDeque<ImmediateTask> immediateTasks = new ArrayDeque<>();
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
        ImmediateTask submission = null;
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
                // GrimPlayer publishes the ACK before taking the corresponding batch.
                // An immediate callback must not pass older work still waiting for that ACK.
                if (!transactionMap.isEmpty() && transactionMap.peekFirst().transactionId <= transaction) {
                    insertOrdered(new TransactionTask(transaction, runnable));
                    return;
                }
                boolean inline = loop == null || loop.inEventLoop();
                if (!inline || !immediateTasks.isEmpty()) {
                    // Reserve the FIFO position before execute: producers can return out of order.
                    submission = new ImmediateTask(runnable, inline);
                    immediateTasks.addLast(submission);
                }
            }
        }

        if (async) {
            player.runSafely(runnable);
        } else if (submission == null) {
            runTaskSafely(runnable);
        } else if (submission.accepted) {
            drainImmediateTasks();
        } else {
            submit(loop, submission);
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

    private void submit(EventLoop loop, ImmediateTask task) {
        try {
            loop.execute(() -> {
                task.accepted = true;
                drainImmediateTasks();
            });
            // Either successful return or the worker starting confirms acceptance.
            task.accepted = true;
        } catch (RuntimeException | Error failure) {
            // Any failure before acceptance must release the reservation, otherwise a
            // broken executor can block every later callback for this player.
            boolean wake;
            synchronized (transactionMap) {
                boolean head = task == immediateTasks.peekFirst();
                immediateTasks.remove(task);
                wake = head && !immediateTasks.isEmpty() && immediateTasks.peekFirst().accepted;
            }
            if (wake) {
                // A later drain may already have stopped at the rejected reservation.
                try {
                    loop.execute(this::drainImmediateTasks);
                } catch (RejectedExecutionException shuttingDown) {
                    // A later ACK can drain accepted work on the correct thread.
                } catch (RuntimeException | Error wakeFailure) {
                    if (wakeFailure != failure) failure.addSuppressed(wakeFailure);
                    throw failure;
                }
            }
            if (!(failure instanceof RejectedExecutionException)) throw failure;
        }
    }

    private void drainImmediateTasks() {
        while (true) {
            ImmediateTask task;
            synchronized (transactionMap) {
                task = immediateTasks.peekFirst();
                if (task == null || !task.accepted) return;
                immediateTasks.removeFirst();
            }
            runTaskSafely(task.runnable);
        }
    }

    private static final class ImmediateTask {
        final Runnable runnable;
        volatile boolean accepted;

        ImmediateTask(Runnable runnable, boolean accepted) {
            this.runnable = runnable;
            this.accepted = accepted;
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
            if (batch != null && !immediateTasks.isEmpty()) {
                // A submission may still be inside execute. Keep the whole batch behind it
                // so a nested ACK retains its own independent batch.
                List<Runnable> deferred = batch;
                immediateTasks.addLast(new ImmediateTask(() -> runBatch(deferred), true));
                batch = null;
            }
        }

        if (batch == null) drainImmediateTasks();
        else runBatch(batch);
    }

    private void runBatch(List<Runnable> batch) {
        for (Runnable runnable : batch) {
            runTaskSafely(runnable);
        }
    }

    private record TransactionTask(int transactionId, Runnable runnable) {}
}
