package ac.grim.grimac.platform.api.scheduler;

import ac.grim.grimac.api.plugin.GrimPlugin;
import ac.grim.grimac.platform.api.player.PlatformPlayer;
import lombok.Getter;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public abstract class BasicPacketLoopScheduler implements PacketLoopScheduler {

    private final ConcurrentHashMap<GrimPlugin, AtomicBoolean> activePluginTokens = new ConcurrentHashMap<>();

    @Override
    public TaskHandle run(@NotNull GrimPlugin plugin, @NotNull PlatformPlayer player, @NotNull Runnable task) {
        AtomicBoolean batchCancelled = activePluginTokens.get(plugin);
        if (batchCancelled == null) {
            batchCancelled = activePluginTokens.computeIfAbsent(plugin, ignored -> new AtomicBoolean(false));
        }
        PacketLoopTaskHandle handle = new PacketLoopTaskHandle(plugin, task, batchCancelled);
        injectIntoPacketLoop(player, handle);
        return handle;
    }

    @Override
    public void cancel(@NotNull GrimPlugin plugin) {
        // Flip the token under the bucket lock before removing the entry so concurrent cancel/run calls cannot observe a stale false.
        activePluginTokens.computeIfPresent(plugin, (ignored, token) -> {
            token.set(true);
            return null;
        });
    }

    public void cancelAll() {
        for (GrimPlugin plugin : activePluginTokens.keySet()) {
            cancel(plugin);
        }
    }

    protected abstract void injectIntoPacketLoop(@NotNull PlatformPlayer player, @NotNull PacketLoopTaskHandle handle);

    protected static final class PacketLoopTaskHandle implements Runnable, TaskHandle {
        @Getter
        private final @NotNull GrimPlugin plugin;
        private final @NotNull Runnable runnable;
        private final @NotNull AtomicBoolean batchCancelled;
        private volatile boolean cancelled;

        private PacketLoopTaskHandle(@NotNull GrimPlugin plugin, @NotNull Runnable runnable, @NotNull AtomicBoolean batchCancelled) {
            this.plugin = plugin;
            this.runnable = runnable;
            this.batchCancelled = batchCancelled;
        }

        @Override
        public boolean isSync() {
            return false;
        }

        @Override
        public boolean isCancelled() {
            return this.cancelled || this.batchCancelled.get();
        }

        @Override
        public void cancel() {
            this.cancelled = true;
        }

        @Override
        public void run() {
            if (isCancelled()) {
                return;
            }
            runnable.run();
        }
    }
}
