package ac.grim.grimac.manager.tick.impl;

import ac.grim.grimac.GrimAPI;
import ac.grim.grimac.manager.tick.Tickable;
import ac.grim.grimac.player.GrimPlayer;
import ac.grim.grimac.utils.anticheat.LogUtil;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public class TickInventory implements Tickable {
    private final AtomicLong nextWarning = new AtomicLong(System.nanoTime());

    @Override
    public void tick() {
        for (GrimPlayer player : GrimAPI.INSTANCE.getPlayerDataManager().getEntries()) {
            try {
                player.inventory.inventory.getInventoryStorage().tickWithBukkit();
            } catch (RuntimeException failure) {
                // One broken inventory must not prevent other players from being checked.
                long next = nextWarning.get();
                long now = System.nanoTime();
                if (now - next >= 0 && nextWarning.compareAndSet(next, now + TimeUnit.SECONDS.toNanos(10))) {
                    LogUtil.warn("Failed to sync inventory for " + player.uuid, failure);
                }
            }
        }
    }
}
