package dev.aiadvisor.tablet.legacy;

import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;

final class TabletItem extends Item {
    private static final String OWNER = "ownerUuid";
    private static final String TABLET = "tabletId";
    private static final String CRAFT = "craftPreview";

    record Binding(UUID owner, UUID tablet) {}

    TabletItem(Properties props) { super(props); }

    static boolean hasIdentityData(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        return tag != null && (tag.contains(OWNER) || tag.contains(TABLET));
    }

    static Binding read(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null || !tag.hasUUID(OWNER) || !tag.hasUUID(TABLET)) return null;
        return new Binding(tag.getUUID(OWNER), tag.getUUID(TABLET));
    }

    static void markCraftCandidate(ItemStack stack, UUID token) {
        stack.getOrCreateTag().putUUID(CRAFT,token);
    }

    static UUID craftCandidate(ItemStack stack) {
        CompoundTag tag=stack.getTag();
        return tag != null && tag.hasUUID(CRAFT) ? tag.getUUID(CRAFT) : null;
    }

    static void bind(ItemStack stack, UUID owner, UUID tablet) {
        CompoundTag tag = stack.getOrCreateTag();
        tag.remove(CRAFT);
        tag.putUUID(OWNER, owner);
        tag.putUUID(TABLET, tablet);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player actor, InteractionHand hand) {
        ItemStack held = actor.getItemInHand(hand);
        if (!(actor instanceof ServerPlayer player)) return InteractionResultHolder.sidedSuccess(held, level.isClientSide);
        if (AdvisorMod.blockedHostClaim(player)) return InteractionResultHolder.fail(held);
        AdvisorMod.ServerState state = AdvisorMod.state(player.server);
        if (state == null) {
            LegacyNetwork.error(player,"server","Планшет недоступен в этом мире.");
            return InteractionResultHolder.fail(held);
        }
        state.adoptCraft(held);
        if (state.invalid(held)) {
            held.setCount(0);
            LegacyNetwork.error(player, "revoked", "Этот планшет больше не действует.");
            return InteractionResultHolder.fail(held);
        }
        Binding binding = read(held);
        if (binding == null) {
            try {
                bind(held, player.getUUID(), state.runtime.activate(player.getUUID()));
                binding = read(held);
            } catch (RuntimeException failed) {
                LegacyNetwork.error(player, "storage", "Не удалось привязать планшет.");
                return InteractionResultHolder.fail(held);
            }
        }
        if (held.getCount()>1) held.setCount(1);
        LegacyNetwork.open(player, state, hand, binding);
        return InteractionResultHolder.sidedSuccess(held, false);
    }

    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity holder, int slot, boolean selected) {
        if (level instanceof ServerLevel serverLevel) {
            AdvisorMod.ServerState state = AdvisorMod.state(serverLevel.getServer());
            if (state != null) {
                state.adoptCraft(stack);
                if (state.invalid(stack)) stack.setCount(0);
            }
        }
    }

    @Override
    public boolean onEntityItemUpdate(ItemStack stack, ItemEntity entity) {
        if (entity.level() instanceof ServerLevel level) {
            AdvisorMod.ServerState state = AdvisorMod.state(level.getServer());
            if (state != null) {
                state.adoptCraft(stack);
                if (state.invalid(stack)) {
                    entity.discard();
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public void initializeClient(Consumer<IClientItemExtensions> consumer) {
        LegacyClient.installRendering(consumer);
    }
}
