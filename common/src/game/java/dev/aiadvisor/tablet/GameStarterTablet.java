package dev.aiadvisor.tablet;

import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Server-thread delivery shared by the legacy and modern loaders. */
public final class GameStarterTablet {
    private long retryAfter;
    private boolean storageRetry;

    @FunctionalInterface
    public interface Binder {
        void bind(ItemStack stack, UUID owner, UUID tablet);
    }

    public void grant(AdvisorRuntime runtime, ServerPlayer player, Item item, Binder binder) {
        if (!player.isAlive() || player.isSpectator()) return;
        if (storageRetry && System.nanoTime() - retryAfter < 0) return;

        var inventory = player.getInventory();
        int available = inventory.getFreeSlot();
        // If another starter kit filled the inventory, leave the binding unclaimed and retry
        // on the main server thread. Do not drop an unclaimed tablet or overwrite any slot.
        if (available < 0) return;
        UUID owner = player.getUUID();
        UUID tablet;
        try {
            tablet = runtime.activateStarter(owner).orElse(null);
            storageRetry = false;
        } catch (IllegalStateException failed) {
            retryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            storageRetry = true;
            LogUtils.getLogger().warn("AI Advisor Tablet could not persist a starter tablet binding; will retry.");
            return;
        }
        if (tablet == null) return;

        ItemStack stack = new ItemStack(item);
        binder.bind(stack, owner, tablet);
        inventory.setItem(available, stack);
        inventory.setChanged();
    }
}
