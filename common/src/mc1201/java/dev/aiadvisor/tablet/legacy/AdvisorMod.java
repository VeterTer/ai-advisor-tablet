package dev.aiadvisor.tablet.legacy;

import dev.aiadvisor.tablet.AdvisorRuntime;
import dev.aiadvisor.tablet.GameStarterTablet;
import dev.aiadvisor.tablet.fan.GameTabletReactions;
import com.mojang.logging.LogUtils;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.item.ItemTossEvent;
import net.minecraftforge.event.entity.player.PlayerContainerEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

@Mod(AdvisorMod.MOD_ID)
public final class AdvisorMod {
    public static final String MOD_ID = "ai_advisor_tablet";
    private static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, MOD_ID);
    static final RegistryObject<Item> TABLET = ITEMS.register("tablet", () -> new TabletItem(new Item.Properties().stacksTo(1)));
    private static final DeferredRegister<RecipeSerializer<?>> RECIPE_SERIALIZERS =
            DeferredRegister.create(ForgeRegistries.RECIPE_SERIALIZERS, MOD_ID);
    static final RegistryObject<RecipeSerializer<TabletRecipe>> TABLET_RECIPE =
            RECIPE_SERIALIZERS.register("tablet_crafting", TabletRecipe.Serializer::new);
    private static final Map<MinecraftServer, ServerState> STATES = new HashMap<>();
    private static final ResourceKey<CreativeModeTab> TOOLS =
            ResourceKey.create(Registries.CREATIVE_MODE_TAB,new ResourceLocation("minecraft","tools_and_utilities"));
    private static final int RECIPES_PER_TICK = 192;
    private static final int CHUNKS_PER_TICK = 4;
    private static final int MAX_PENDING_CHUNKS = 2048;

    public AdvisorMod() {
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        ITEMS.register(modBus);
        RECIPE_SERIALIZERS.register(modBus);
        modBus.addListener(this::creativeTab);
        LegacyNetwork.register();
        MinecraftForge.EVENT_BUS.register(this);
    }

    private void creativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey().equals(TOOLS)) event.accept(TABLET);
    }

    static ServerState state(MinecraftServer server) { return STATES.get(server); }
    static UUID hostIdentity(MinecraftServer server) {
        if(server==null||server.isDedicatedServer()||server.getSingleplayerProfile()==null)return null;
        return server.getSingleplayerProfile().getId();
    }
    static boolean localHost(ServerPlayer player) {
        UUID host=hostIdentity(player.server);
        return host!=null&&host.equals(player.getUUID())&&player.connection!=null
                && player.connection.getRemoteAddress() instanceof io.netty.channel.local.LocalAddress;
    }
    static boolean blockedHostClaim(ServerPlayer player) {
        UUID host=hostIdentity(player.server);
        return host!=null&&host.equals(player.getUUID())&&!localHost(player);
    }
    static boolean borrowedHostTablet(ServerPlayer player,UUID owner) {
        UUID host=hostIdentity(player.server);
        return host!=null&&host.equals(owner)&&player.server.isPublished()&&!host.equals(player.getUUID());
    }

    /** Only a remote player holding their own tablet in a published integrated world qualifies. */
    static boolean personalLanEligible(ServerPlayer player, UUID owner) {
        UUID host = hostIdentity(player.server);
        return host != null && player.server.isPublished() && owner.equals(player.getUUID())
                && !host.equals(player.getUUID()) && player.connection != null
                && !(player.connection.getRemoteAddress() instanceof io.netty.channel.local.LocalAddress);
    }

    @SubscribeEvent
    public void registerCommands(RegisterCommandsEvent event) {
        dev.aiadvisor.tablet.fan.GameFan.register(event.getDispatcher(),AdvisorMod::localHost,LegacyNetwork::toPlayer);
        event.getDispatcher().register(Commands.literal("aiadvisor")
                .requires(source -> source.source instanceof ServerPlayer player && source.getEntity() == player && localHost(player))
                .then(Commands.literal("lan").then(Commands.literal("personal")
                        .then(Commands.literal("on").executes(context -> personalLanCommand(context.getSource(), true)))
                        .then(Commands.literal("off").executes(context -> personalLanCommand(context.getSource(), false)))
                        .then(Commands.literal("status").executes(context -> personalLanCommand(context.getSource(), null))))));
    }

    private static int personalLanCommand(CommandSourceStack source, Boolean enabled) {
        // /execute can replace the selected entity but not the command origin.
        if (!(source.source instanceof ServerPlayer player) || source.getEntity() != player || !localHost(player)) return 0;
        ServerState state = state(source.getServer());
        if (state == null) {
            source.sendFailure(Component.translatable("ai_advisor_tablet.lan.unavailable"));
            return 0;
        }
        if (enabled != null && state.runtime.personalLanEnabled() != enabled) {
            state.runtime.setPersonalLanEnabled(enabled);
            LegacyNetwork.reopenPersonalLanSessions(player.server, state);
        }
        boolean active = state.runtime.personalLanEnabled();
        source.sendSuccess(() -> Component.translatable(active ? "ai_advisor_tablet.lan.on"
                : "ai_advisor_tablet.lan.off"), false);
        return 1;
    }

    @SubscribeEvent
    public void starting(ServerAboutToStartEvent event) {
        MinecraftServer server = event.getServer();
        try {
            STATES.put(server,new ServerState(new AdvisorRuntime(server.getWorldPath(LevelResource.ROOT))));
        } catch (RuntimeException unavailable) {
            LogUtils.getLogger().error("AI Advisor Tablet could not open its server data; the tablet is disabled for this world.");
        }
    }

    @SubscribeEvent
    public void started(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        ServerState state = state(server);
        if (state != null) state.rebuild(server);
    }

    @SubscribeEvent
    public void stopping(ServerStoppingEvent event) {
        dev.aiadvisor.tablet.fan.GameFan.stop(event.getServer());
        ServerState state = STATES.remove(event.getServer());
        if (state != null) state.runtime.close();
    }

    @SubscribeEvent
    public void synced(OnDatapackSyncEvent event) {
        if (event.getPlayer() != null) return;
        MinecraftServer server = event.getPlayerList().getServer();
        ServerState state = state(server);
        if (state != null) state.reloadQueued = true;
    }

    @SubscribeEvent
    public void starterLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            ServerState state = state(player.server);
            if (state != null) state.grantStarter(player);
        }
    }

    @SubscribeEvent
    public void crafted(PlayerEvent.ItemCraftedEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.isSpectator() || blockedHostClaim(player)) return;
        ServerState state = state(player.server);
        ItemStack stack = event.getCrafting();
        UUID candidate = TabletItem.craftCandidate(stack);
        if (state == null || candidate == null || state.pendingCrafts.containsKey(candidate)) return;
        // The event is about a real result. If quick-move already copied it into an inventory
        // slot, match that copy by the preview nonce instead of relying on object identity.
        try {
            UUID owner = player.getUUID();
            UUID tablet = state.runtime.activate(owner);
            ServerState.Crafted pending = new ServerState.Crafted(new TabletItem.Binding(owner,tablet),
                    player.server.getTickCount() + 40);
            state.pendingCrafts.put(candidate,pending);
            state.adoptCraft(stack);
            state.adoptCraft(player.containerMenu.getCarried());
            for (int i=0; i<player.getInventory().getContainerSize(); i++) state.adoptCraft(player.getInventory().getItem(i));
        } catch (RuntimeException failed) {
            LegacyNetwork.error(player, "storage", "Не удалось записать новый планшет.");
        }
    }

    @SubscribeEvent
    public void joined(EntityJoinLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !(event.getEntity() instanceof ItemEntity item)) return;
        ServerState state = state(level.getServer());
        if (state != null) state.adoptCraft(item.getItem());
        if (state != null && state.invalid(item.getItem())) {
            item.discard();
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public void opened(PlayerContainerEvent.Open event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        ServerState state = state(player.server);
        if (state == null) return;
        for (Slot slot : event.getContainer().slots) {
            ItemStack item = slot.getItem();
            state.adoptCraft(item);
            if (state.invalid(item)) slot.set(ItemStack.EMPTY);
        }
        if (!blockedHostClaim(player))
            state.tabletReactions.sample(player, event.getContainer(), stack -> state.reactionIdentity(player, stack));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void tabletTossed(ItemTossEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player) || blockedHostClaim(player)) return;
        ServerState state = state(player.server);
        if (state != null) state.tabletReactions.dropped(player, state.reactionIdentity(player, event.getEntity().getItem()));
    }

    @SubscribeEvent
    public void tabletContainerClosed(PlayerContainerEvent.Close event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || blockedHostClaim(player)) return;
        ServerState state = state(player.server);
        if (state != null) state.tabletReactions.sample(player, event.getContainer(), stack -> state.reactionIdentity(player, stack));
    }

    @SubscribeEvent
    public void chunkLoaded(ChunkEvent.Load event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !(event.getChunk() instanceof LevelChunk chunk)) return;
        MinecraftServer server = level.getServer();
        Runnable enqueue = () -> {
            ServerState state = state(server);
            if (state != null && state.pendingChunks.size() < MAX_PENDING_CHUNKS) state.pendingChunks.add(chunk);
        };
        // Chunk events can be posted during integration on non-game threads.
        if (server.isSameThread()) enqueue.run(); else server.execute(enqueue);
    }

    @SubscribeEvent
    public void tick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        MinecraftServer server = event.getServer();
        dev.aiadvisor.tablet.fan.GameFan.tick(server);
        ServerState state = state(server);
        if (state == null) return;
        if (state.reloadQueued) {
            state.reloadQueued = false;
            state.rebuild(server);
        }
        state.indexSlice(server);
        int now = server.getTickCount();
        state.pendingCrafts.values().removeIf(entry -> entry.expiresAt() < now);
        for (int n=0; n<CHUNKS_PER_TICK && !state.pendingChunks.isEmpty(); n++) {
            LevelChunk chunk = state.pendingChunks.removeFirst();
            ServerLevel level = (ServerLevel) chunk.getLevel();
            if (level.getChunkSource().getChunkNow(chunk.getPos().x, chunk.getPos().z) != chunk) continue;
            for (BlockEntity block : chunk.getBlockEntities().values()) {
                if (block.isRemoved() || !(block instanceof Container container)) continue;
                // Never call getItem() while inspecting an unopened loot container:
                // some implementations generate its loot on first inventory access.
                if (block instanceof net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity loot
                        && loot.saveWithoutMetadata().contains(net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity.LOOT_TABLE_TAG)) continue;
                try {
                    for (int slot=0; slot<container.getContainerSize(); slot++) {
                        if (state.invalid(container.getItem(slot))) container.setItem(slot, ItemStack.EMPTY);
                    }
                } catch (RuntimeException opaqueInventory) {
                    // Specialized containers may require their own integration; never force access.
                }
            }
        }
        if (server.getTickCount() % 5 != 0) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (now % 20 == 0) {
                state.prunePlayer(player);
                state.grantStarter(player);
            }
            if (now % 10 == 0 && !blockedHostClaim(player))
                state.tabletReactions.sample(player, player.containerMenu, stack -> state.reactionIdentity(player, stack));
            LegacyNetwork.checkSession(player, state);
        }
    }

    @SubscribeEvent
    public void fanLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && dev.aiadvisor.tablet.fan.GameFan.needsWelcome(player))
            LegacyNetwork.fanWelcome(player,localHost(player)&&!player.server.isPublished());
    }

    @SubscribeEvent
    public void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        ServerState state = state(player.server);
        if (state != null) {
            LegacyNetwork.close(player, state, false);
            state.packetBudgets.remove(player.getUUID());
            state.tabletReactions.forget(player.getUUID());
        }
    }

    @SubscribeEvent
    public void tracking(PlayerEvent.StartTracking event) {
        if (!(event.getEntity() instanceof ServerPlayer viewer) || !(event.getTarget() instanceof ServerPlayer holder)) return;
        ServerState state = state(viewer.server);
        LegacyNetwork.HeldSession session = state == null ? null : state.sessions.get(holder.getUUID());
        if (session != null && session.opened()) LegacyNetwork.sendPose(viewer, holder, session.hand(), true);
    }

    static final class ServerState {
        final AdvisorRuntime runtime;
        private final GameStarterTablet starter = new GameStarterTablet();
        private final GameTabletReactions tabletReactions = new GameTabletReactions();
        final Map<UUID, LegacyNetwork.HeldSession> sessions = new HashMap<>();
        final Map<UUID, LegacyNetwork.Budget> packetBudgets = new HashMap<>();
        final ArrayDeque<LevelChunk> pendingChunks = new ArrayDeque<>();
        record Crafted(TabletItem.Binding binding, int expiresAt) {}
        final Map<UUID,Crafted> pendingCrafts = new HashMap<>();
        Iterator<Recipe<?>> recipeIterator;
        List<AdvisorRuntime.Recipe> recipeViews = new ArrayList<>();
        List<String> modViews = List.of();
        boolean reloadQueued;

        ServerState(AdvisorRuntime runtime) { this.runtime = runtime; }

        void grantStarter(ServerPlayer player) {
            if (!blockedHostClaim(player)) starter.grant(runtime, player, TABLET.get(), TabletItem::bind);
        }

        UUID reactionIdentity(ServerPlayer player, ItemStack stack) {
            if (!stack.is(TABLET.get())) return null;
            var id = TabletItem.read(stack);
            return id != null && player.getUUID().equals(id.owner()) && runtime.isActive(id.owner(), id.tablet())
                    ? id.tablet() : null;
        }

        boolean invalid(ItemStack stack) {
            if (!stack.is(TABLET.get()) || !TabletItem.hasIdentityData(stack)) return false;
            TabletItem.Binding binding = TabletItem.read(stack);
            return binding == null || !runtime.isActive(binding.owner(), binding.tablet());
        }

        void adoptCraft(ItemStack stack) {
            if (!stack.is(TABLET.get())) return;
            Crafted pending = pendingCrafts.get(TabletItem.craftCandidate(stack));
            if (pending != null) TabletItem.bind(stack,pending.binding().owner(),pending.binding().tablet());
        }

        void prunePlayer(ServerPlayer player) {
            Set<TabletItem.Binding> seen = new HashSet<>();
            for (int n=0; n<player.getInventory().getContainerSize(); n++) {
                ItemStack item = player.getInventory().getItem(n);
                adoptCraft(item);
                if (!item.is(TABLET.get()) || !TabletItem.hasIdentityData(item)) continue;
                TabletItem.Binding identity = TabletItem.read(item);
                if (identity == null || !runtime.isActive(identity.owner(), identity.tablet()) || !seen.add(identity)) {
                    player.getInventory().setItem(n, ItemStack.EMPTY);
                } else if (item.getCount() > 1) {
                    item.setCount(1);
                }
            }
            if (player.containerMenu != player.inventoryMenu) {
                for (Slot slot : player.containerMenu.slots) {
                    if (invalid(slot.getItem())) slot.set(ItemStack.EMPTY);
                }
            }
        }

        void rebuild(MinecraftServer server) {
            var resources = server.getResourceManager();
            runtime.reloadBlueprints(() -> dev.aiadvisor.tablet.structure.GameBlueprints.load(resources, "structures"));
            runtime.indexStarted();
            recipeViews = new ArrayList<>();
            modViews = ModList.get().getMods().stream().map(mod -> mod.getModId() + " — " + mod.getDisplayName()).sorted().toList();
            recipeIterator = server.getRecipeManager().getRecipes().iterator();
        }

        void indexSlice(MinecraftServer server) {
            if (recipeIterator == null) return;
            long stopAt=System.nanoTime()+2_500_000;
            for (int n=0; n<RECIPES_PER_TICK && recipeIterator.hasNext() && (n==0||System.nanoTime()<stopAt); n++) {
                Recipe<?> recipe = recipeIterator.next();
                try {
                    ItemStack result = recipe.getResultItem(server.registryAccess());
                    ResourceLocation type = BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
                    if (result.isEmpty()) {
                        recipeViews.add(new AdvisorRuntime.Recipe(recipe.getId().toString(),
                                type == null ? "unknown" : type.toString(),"","[dynamic output]",List.of()));
                        continue;
                    }
                    List<String> ingredients = new ArrayList<>();
                    int width = recipe instanceof net.minecraftforge.common.crafting.IShapedRecipe<?> shaped
                            ? shaped.getRecipeWidth() : 0;
                    int height = recipe instanceof net.minecraftforge.common.crafting.IShapedRecipe<?> shaped
                            ? shaped.getRecipeHeight() : 0;
                    if (width>0 && height>0) ingredients.add("Grid "+width+"x"+height+" (row,column)");
                    else if (recipe instanceof net.minecraft.world.item.crafting.ShapelessRecipe) ingredients.add("Shapeless");
                    int slot=0;
                    for (Ingredient ingredient : recipe.getIngredients()) {
                        String position=width>0&&height>0 ? "("+(slot/width+1)+","+(slot%width+1)+") " : "";
                        slot++;
                        if (ingredient.isEmpty()) {
                            if (!position.isEmpty()) ingredients.add(position+"[empty]");
                        } else {
                            ItemStack[] options = ingredient.getItems();
                            StringBuilder text = new StringBuilder();
                            for (int i=0; i<Math.min(options.length, 8); i++) {
                                if (i>0) text.append(" | ");
                                text.append(BuiltInRegistries.ITEM.getKey(options[i].getItem()));
                                if(options[i].getCount()>1)text.append(" ×").append(options[i].getCount());
                            }
                            if (options.length > 8) text.append(" | …");
                            ingredients.add(position+(text.isEmpty() ? "[custom ingredient]" : text.toString()));
                        }
                        if (ingredients.size() >= 64) break;
                    }
                    recipeViews.add(new AdvisorRuntime.Recipe(recipe.getId().toString(), type == null ? "unknown" : type.toString(),
                            BuiltInRegistries.ITEM.getKey(result.getItem()).toString(),
                            result.getHoverName().getString() + (result.getCount()>1 ? " ×"+result.getCount() : ""), List.copyOf(ingredients)));
                } catch (RuntimeException ignored) {
                    // An opaque mod recipe must not stop the rest of the index from being built.
                }
            }
            if (!recipeIterator.hasNext()) {
                runtime.replaceIndex(List.copyOf(recipeViews), modViews);
                recipeIterator = null;
                recipeViews = new ArrayList<>();
            }
        }

        String context(ServerPlayer player, InteractionHand hand) {
            return context(player, hand, runtime.sharesContext(player.getUUID()),
                    runtime.sharesInventory(player.getUUID()));
        }

        String context(ServerPlayer player, InteractionHand hand, boolean share, boolean inventory) {
            if (!share) return "";
            String biome = player.serverLevel().getBiome(player.blockPosition()).unwrapKey()
                    .map(key -> key.location().toString()).orElse("unknown");
            StringBuilder text = new StringBuilder("Dimension: ").append(player.serverLevel().dimension().location())
                    .append("; biome: ").append(biome)
                    .append("; tablet hand: ").append(hand.name())
                    .append("; main hand: ").append(BuiltInRegistries.ITEM.getKey(player.getMainHandItem().getItem()))
                    .append("; off hand: ").append(BuiltInRegistries.ITEM.getKey(player.getOffhandItem().getItem()));
            text.append("; ").append(dev.aiadvisor.tablet.fan.GameSocialSnapshot.capture(player));
            if (inventory) {
                text.append("; inventory (item IDs and counts only): ");
                for (int index=0; index<player.getInventory().getContainerSize(); index++) {
                    ItemStack stack = player.getInventory().getItem(index);
                    if (!stack.isEmpty()) text.append(BuiltInRegistries.ITEM.getKey(stack.getItem()))
                            .append(" x").append(stack.getCount()).append("; ");
                }
            }
            return text.toString();
        }
    }
}
