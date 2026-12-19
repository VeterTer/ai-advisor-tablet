package dev.aiadvisor.tablet.fan;

import dev.aiadvisor.tablet.fan.FanTabletPresence.Event;
import dev.aiadvisor.tablet.fan.FanTabletPresence.Location;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.item.ItemStack;

/** Called only on the game thread. All outputs are scoped to the owner and work without an AI key. */
public final class GameTabletReactions {
    private static final long GLOBAL_GAP = 16, SAME_EVENT_GAP = 80;
    private final Map<UUID, PlayerState> players = new HashMap<>();

    private static final class PlayerState {
        final FanTabletPresence presence = new FanTabletPresence();
        final Map<Event, Long> nextPerEvent = new EnumMap<>(Event.class);
        long nextAny;
    }

    public void forget(UUID player) {
        players.remove(player);
    }

    public void dropped(ServerPlayer player, UUID activeTablet) {
        if (activeTablet == null || !enabled(player)) return;
        observe(player, activeTablet, Location.ON_GROUND);
    }

    public void sample(ServerPlayer player, AbstractContainerMenu menu, Function<ItemStack, UUID> activeIdentity) {
        if (!enabled(player)) return;
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            UUID id = activeIdentity.apply(inventory.getItem(i));
            if (id != null) {
                observe(player, id, Location.CARRIED);
                return;
            }
        }
        UUID cursor = activeIdentity.apply(menu.getCarried());
        if (cursor != null) {
            observe(player, cursor, Location.CURSOR);
            return;
        }
        // Standard chest, barrel, ender chest and shulker UIs use these menus. Do not
        // inspect arbitrary modded/virtual storage or load any chunk to find the item.
        if (!(menu instanceof ChestMenu || menu instanceof ShulkerBoxMenu)) return;
        for (int i = 0; i < Math.min(menu.slots.size(), 90); i++) {
            var slot = menu.slots.get(i);
            if (slot.container == inventory) continue;
            UUID id = activeIdentity.apply(slot.getItem());
            if (id != null) {
                observe(player, id, Location.STORAGE);
                return;
            }
        }
    }

    private boolean enabled(ServerPlayer player) {
        if (GameFan.canShow(player)) return true;
        forget(player.getUUID());
        return false;
    }

    private void observe(ServerPlayer player, UUID tablet, Location location) {
        PlayerState state = players.computeIfAbsent(player.getUUID(), unused -> new PlayerState());
        Event event = state.presence.observe(tablet, location);
        long now = player.server.getTickCount();
        if (event == null || state.nextAny > now || state.nextPerEvent.getOrDefault(event, 0L) > now) return;
        state.nextAny = now + GLOBAL_GAP;
        state.nextPerEvent.put(event, now + SAME_EVENT_GAP);
        show(player, event);
    }

    private static void show(ServerPlayer p, Event event) {
        String key = switch (event) {
            case DROPPED -> "dropped";
            case STORED -> "stored";
            case PICKED_UP -> "picked_up";
            case RETRIEVED -> "retrieved";
        };
        boolean upset = event == Event.DROPPED || event == Event.STORED;
        int variant = 1 + p.getRandom().nextInt(2);
        p.displayClientMessage(Component.translatable("fan.ai_advisor_tablet.tablet." + key + "." + variant)
                .withStyle(upset ? ChatFormatting.GOLD : ChatFormatting.LIGHT_PURPLE), true);
        ParticleOptions particles = switch (event) {
            case DROPPED -> ParticleTypes.ANGRY_VILLAGER;
            case STORED -> ParticleTypes.LARGE_SMOKE;
            case PICKED_UP -> ParticleTypes.HEART;
            case RETRIEVED -> ParticleTypes.END_ROD;
        };
        SoundEvent sound = switch (event) {
            case DROPPED -> SoundEvents.NOTE_BLOCK_BASS.value();
            case STORED -> SoundEvents.NOTE_BLOCK_HAT.value();
            case PICKED_UP -> SoundEvents.NOTE_BLOCK_CHIME.value();
            case RETRIEVED -> SoundEvents.NOTE_BLOCK_BELL.value();
        };
        p.serverLevel().sendParticles(p, particles, false, p.getX(), p.getY() + 0.9, p.getZ(), 8, 0.45, 0.35, 0.45, 0.01);
        p.playNotifySound(sound, SoundSource.PLAYERS, 0.5f, upset ? 0.8f : 1.2f);
    }
}
