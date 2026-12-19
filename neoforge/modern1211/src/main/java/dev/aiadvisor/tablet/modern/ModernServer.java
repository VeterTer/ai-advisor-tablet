package dev.aiadvisor.tablet.modern;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.TypeAdapter;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import dev.aiadvisor.tablet.AdvisorRuntime;
import dev.aiadvisor.tablet.GameStarterTablet;
import dev.aiadvisor.tablet.fan.GameTabletReactions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerContainerEvent;
import net.neoforged.neoforge.event.entity.item.ItemTossEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;

final class ModernServer {
    private static final Set<String> CLIENT_OPS =
            Set.of("chat", "personalContext", "cancel", "close", "settings", "test", "models", "history", "index", "rescan", "structures", "blueprint", "fanCosmetic");

    private static final int REQUEST_BYTES = 12 * 1024;
    private static final int REQUEST_DEPTH = 16;
    private static final TypeAdapter<JsonElement> JSON_TREE = new Gson().getAdapter(JsonElement.class);
    private static final int PACKETS_PER_SECOND = 24;
    private static final ResourceKey<CreativeModeTab> TOOLS = ResourceKey.create(Registries.CREATIVE_MODE_TAB,
            ResourceLocation.withDefaultNamespace("tools_and_utilities"));
    private static volatile State current;

    private ModernServer() {}

    static void register(IEventBus bus) {
        bus.addListener(ModernServer::prepare);
        bus.addListener(ModernServer::fanLogin);
        bus.addListener(ModernServer::registerCommands);
        bus.addListener(ModernServer::start);
        bus.addListener(ModernServer::stop);
        bus.addListener(ModernServer::craft);
        bus.addListener(ModernServer::starterLogin);
        bus.addListener(ModernServer::tickPlayer);
        bus.addListener(ModernServer::tickServer);
        bus.addListener(ModernServer::tickEntity);
        bus.addListener(ModernServer::openContainer);
        bus.addListener(ModernServer::tabletContainerClosed);
        bus.addListener(EventPriority.LOWEST, ModernServer::tabletTossed);
        bus.addListener(ModernServer::loadChunk);
        bus.addListener(ModernServer::reload);
        bus.addListener(ModernServer::logout);
        bus.addListener(ModernServer::startTracking);
    }

    static void creativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey().equals(TOOLS)) event.accept(ModernTablet.TABLET.get());
    }

    private static void registerCommands(RegisterCommandsEvent event) {
        dev.aiadvisor.tablet.fan.GameFan.register(event.getDispatcher(),ModernServer::localHost,ModernNetwork::send);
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
        State state = state(source.getServer());
        if (state == null) {
            source.sendFailure(Component.translatable("ai_advisor_tablet.lan.unavailable"));
            return 0;
        }
        if (enabled != null && state.runtime.personalLanEnabled() != enabled) {
            state.runtime.setPersonalLanEnabled(enabled);
            for (ServerPlayer guest : state.server.getPlayerList().getPlayers()) {
                Held held = state.held.get(guest.getUUID());
                if (held != null && personalLanEligible(guest, held.id.owner)) {
                    closeHeld(state, guest, "Режим личного ИИ по LAN изменился. Открой планшет заново.");
                }
            }
        }
        boolean active = state.runtime.personalLanEnabled();
        source.sendSuccess(() -> Component.translatable(active ? "ai_advisor_tablet.lan.on"
                : "ai_advisor_tablet.lan.off"), false);
        return 1;
    }

    private static void prepare(ServerAboutToStartEvent event) {
        State old = current;
        if (old != null) old.runtime.close();
        current = new State(event.getServer());
    }

    private static void start(ServerStartedEvent event) {
        State state = state(event.getServer());
        if (state != null) state.beginIndex();
    }

    private static void stop(ServerStoppingEvent event) {
        dev.aiadvisor.tablet.fan.GameFan.stop(event.getServer());
        State state = state(event.getServer());
        if (state != null) {
            current = null;
            state.runtime.close();
        }
    }

    private static State state(MinecraftServer server) {
        State state = current;
        return state != null && state.server == server ? state : null;
    }

    private static State state(ServerPlayer player) {
        return state(player.getServer());
    }

    private static boolean isTablet(ItemStack stack) {
        return stack.is(ModernTablet.TABLET.get());
    }

    private static Identity identity(ItemStack stack) {
        if (!isTablet(stack)) return null;
        UUID owner = stack.get(ModernTablet.OWNER.get());
        UUID tablet = stack.get(ModernTablet.TABLET_ID.get());
        return owner != null && tablet != null ? new Identity(owner, tablet) : null;
    }

    private static boolean emptyIdentity(ItemStack stack) {
        return !stack.has(ModernTablet.OWNER.get()) && !stack.has(ModernTablet.TABLET_ID.get());
    }

    private static Identity activate(State state, ServerPlayer player, ItemStack stack) {
        UUID owner = player.getUUID();
        Identity id = new Identity(owner, state.runtime.activate(owner));
        bind(stack, id);
        return id;
    }

    private static void bind(ItemStack stack, Identity id) {
        stack.set(ModernTablet.OWNER.get(), id.owner);
        stack.set(ModernTablet.TABLET_ID.get(), id.tablet);
        stack.remove(ModernTablet.CRAFT_CANDIDATE.get());
    }

    private static void adoptCraft(State state, ItemStack stack) {
        if (!isTablet(stack) || !emptyIdentity(stack)) return;
        UUID candidate = stack.get(ModernTablet.CRAFT_CANDIDATE.get());
        Crafted craft = candidate == null ? null : state.pendingCrafts.get(candidate);
        if (craft != null) bind(stack, craft.id);
    }

    private static boolean stale(State state, ItemStack stack) {
        if (!isTablet(stack) || emptyIdentity(stack)) return false;
        Identity id = identity(stack);
        return id == null || !state.runtime.isActive(id.owner, id.tablet);
    }

    private static void craft(PlayerEvent.ItemCraftedEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.isSpectator() || blockedHostClaim(player)) return;
        State state = state(player);
        ItemStack result = event.getCrafting();
        if (state == null || !isTablet(result) || !emptyIdentity(result)) return;
        UUID candidate = result.get(ModernTablet.CRAFT_CANDIDATE.get());
        if (candidate != null && state.pendingCrafts.containsKey(candidate)) return;
        try {
            if (candidate == null) {
                // Supports an ordinary custom datapack recipe which directly yields an unbound tablet.
                activate(state, player, result);
            } else {
                Identity id = new Identity(player.getUUID(), state.runtime.activate(player.getUUID()));
                state.pendingCrafts.put(candidate, new Crafted(id, state.server.getTickCount() + 40));
                adoptCraft(state, result);
                adoptCraft(state, player.containerMenu.getCarried());
                var inventory = player.getInventory();
                for (int i = 0; i < inventory.getContainerSize(); i++) adoptCraft(state, inventory.getItem(i));
            }
            player.getInventory().setChanged();
        } catch (RuntimeException failure) {
            error(player, "STORAGE", "Не удалось сохранить привязку планшета.");
        }
    }

    static void open(ServerPlayer player, InteractionHand hand) {
        State state = state(player);
        if (state == null || player.isSpectator() || blockedHostClaim(player) || !takeBudget(state, player.getUUID())) return;
        ItemStack stack = player.getItemInHand(hand);
        if (!isTablet(stack)) return;
        adoptCraft(state, stack);
        if (stale(state, stack)) {
            player.setItemInHand(hand, ItemStack.EMPTY);
            player.getInventory().setChanged();
            error(player, "STALE_TABLET", "Этот планшет больше не действует.");
            return;
        }
        Identity id;
        try {
            id = emptyIdentity(stack) ? activate(state, player, stack) : identity(stack);
        } catch (RuntimeException failure) {
            error(player, "STORAGE", "Не удалось сохранить привязку планшета.");
            return;
        }
        if (id == null) return;
        closeHeld(state, player, false);
        Held held = new Held(hand, id, localHost(player));
        state.held.put(player.getUUID(), held);
        JsonObject msg = new JsonObject();
        msg.addProperty("op", "open");
        msg.addProperty("local", held.local);
        msg.addProperty("provision", state.server.isDedicatedServer() && state.server.usesAuthentication());
        UUID host=hostIdentity(state.server);
        msg.addProperty("borrowed",host!=null&&host.equals(id.owner)&&state.server.isPublished()&&!host.equals(player.getUUID()));
        msg.addProperty("lanPersonalEligible", personalLanEligible(player, id.owner));
        forward(state, player, held, msg);
    }

    private static UUID hostIdentity(MinecraftServer server) {
        if(server==null||server.isDedicatedServer()||server.getSingleplayerProfile()==null)return null;
        return server.getSingleplayerProfile().getId();
    }
    private static boolean localHost(ServerPlayer player) {
        UUID host=hostIdentity(player.getServer());
        return host!=null&&host.equals(player.getUUID())&&player.connection!=null
                && player.connection.getRemoteAddress() instanceof io.netty.channel.local.LocalAddress;
    }
    private static boolean blockedHostClaim(ServerPlayer player) {
        UUID host=hostIdentity(player.getServer());
        return host!=null&&host.equals(player.getUUID())&&!localHost(player);
    }

    private static boolean personalLanEligible(ServerPlayer player, UUID owner) {
        MinecraftServer server = player.getServer();
        UUID host = hostIdentity(server);
        return host != null && server.isPublished() && owner.equals(player.getUUID())
                && !host.equals(player.getUUID()) && player.connection != null
                && !(player.connection.getRemoteAddress() instanceof io.netty.channel.local.LocalAddress);
    }

    static void receive(ServerPlayer player, String json) {
        State state = state(player);
        if (state == null || player.isSpectator() || !player.isAlive() || !takeBudget(state, player.getUUID())) return;
        JsonObject msg = parseClientRequest(json);
        if (msg == null) {
            error(player, "BAD_PACKET", "Неверный запрос планшета.");
            return;
        }
        String op = string(msg, "op");
        if (!CLIENT_OPS.contains(op)) {
            error(player, "BAD_PACKET", "Неизвестное действие планшета.");
            return;
        }
        msg.remove("local");
        msg.remove("provision");
        msg.remove("borrowed");
        msg.remove("lanPersonalEligible");
        msg.remove("apiKey");
        msg.remove("key");
        msg.remove("secret");
        UUID holder = player.getUUID();
        Held held = state.held.get(holder);
        if (held == null || !valid(state, player, held)) {
            closeHeld(state, player, false);
            error(player, "TABLET_NOT_HELD", "Возьми действующий планшет в руку.");
            return;
        }
        if (!held.accepted || !held.session.equals(string(msg, "session"))) return;
        if ("close".equals(op)) {
            closeHeld(state, player, false);
            return;
        }
        if ("fanCosmetic".equals(op)) {
            if (state.runtime.personalLanEnabled() && personalLanEligible(player,held.id.owner))
                ModernNetwork.send(player,dev.aiadvisor.tablet.fan.GameFan.personal(player,msg).toString());
            return;
        }
        if ("rescan".equals(op)) {
            if (!localHost(player) && !player.hasPermissions(2)) {
                error(player, "FORBIDDEN", "Пересканирование доступно администратору сервера.");
                return;
            }
            int tick = state.server.getTickCount();
            if (tick - state.lastManualRescan < 100) {
                error(player, "RATE_LIMIT", "Подожди перед повторным сканированием.");
                return;
            }
            state.lastManualRescan = tick;
            state.beginIndex();
            msg.addProperty("op", "index");
        }
        forward(state, player, held, msg);
    }

    private static boolean takeBudget(State state, UUID holder) {
        long window = System.nanoTime() / 1_000_000_000L;
        Budget budget = state.budgets.computeIfAbsent(holder, id -> new Budget());
        if (budget.window != window) {
            budget.window = window;
            budget.remaining = PACKETS_PER_SECOND;
        }
        if (budget.remaining <= 0) return false;
        budget.remaining--;
        return true;
    }

    private static JsonObject parseClientRequest(String payload) {
        if (payload == null || payload.getBytes(StandardCharsets.UTF_8).length > REQUEST_BYTES) return null;
        boolean quoted = false, escaped = false;
        int depth = 0;
        for (int i = 0; i < payload.length(); i++) {
            char ch = payload.charAt(i);
            if (quoted) {
                if (escaped) escaped = false;
                else if (ch == '\\') escaped = true;
                else if (ch == '"') quoted = false;
            } else if (ch == '"') quoted = true;
            else if (ch == '{' || ch == '[') {
                if (++depth > REQUEST_DEPTH) return null;
            } else if (ch == '}' || ch == ']') {
                if (--depth < 0) return null;
            }
        }
        if (quoted || depth != 0) return null;
        try (JsonReader reader = new JsonReader(new StringReader(payload))) {
            reader.setLenient(false);
            JsonElement parsed = JSON_TREE.read(reader);
            return reader.peek() == JsonToken.END_DOCUMENT && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static boolean valid(State state, ServerPlayer player, Held held) {
        return player.isAlive() && !player.isSpectator() && !blockedHostClaim(player) && (!held.local || localHost(player))
                && held.id.equals(identity(player.getItemInHand(held.hand)))
                && state.runtime.isActive(held.id.owner, held.id.tablet);
    }

    private static void forward(State state, ServerPlayer player, Held held, JsonObject request) {
        UUID holder = player.getUUID();
        String requestOp = request.get("op").getAsString();
        String context = switch (requestOp) {
            case "chat" -> playerContext(player,state.runtime.sharesContext(holder),state.runtime.sharesInventory(holder));
            case "personalContext" -> {
                if (!state.runtime.personalLanEnabled() || !personalLanEligible(player,held.id.owner)) yield "";
                boolean share = optedIn(request,"shareContext");
                yield playerContext(player,share,share && optedIn(request,"shareInventory"));
            }
            default -> "";
        };
        state.runtime.handle(holder, held.id.owner, held.id.tablet, request.toString(), context, response ->
                state.server.execute(() -> {
                    if (state != current || state.server.getPlayerList().getPlayer(holder) != player
                            || state.held.get(holder) != held || !valid(state, player, held)) return;
                    String op = operation(response);
                    if ("opened".equals(op)) {
                        held.session = sessionId(response);
                        if (held.session.isEmpty()) return;
                        held.accepted = true;
                        ModernNetwork.sendPose(player, held.hand == InteractionHand.MAIN_HAND ? 1 : 2);
                    }
                    String outgoing="result".equals(op)
                        ?dev.aiadvisor.tablet.fan.GameFan.process(player,response,player.getItemInHand(held.hand),
                            held.id.owner.equals(holder)):response;
                    ModernNetwork.send(player,outgoing);
                    String code = errorCode(response);
                    if ("revoked".equals(op) || "error".equals(op) &&
                            (!held.accepted || "SESSION_EXPIRED".equals(code) || "GUEST_DENIED".equals(code))) {
                        closeHeld(state, player, held.accepted && "error".equals(op));
                    }
                }));
    }

    private static String operation(String json) {
        try { return JsonParser.parseString(json).getAsJsonObject().get("op").getAsString(); }
        catch (RuntimeException ignored) { return ""; }
    }

    private static void error(ServerPlayer player, String code, String message) {
        JsonObject out = new JsonObject();
        out.addProperty("op", "error");
        out.addProperty("code", code);
        out.addProperty("message", message);
        ModernNetwork.send(player, out.toString());
    }

    private static String sessionId(String json) {
        try { return string(JsonParser.parseString(json).getAsJsonObject(), "session"); }
        catch (RuntimeException ignored) { return ""; }
    }

    private static String errorCode(String json) {
        try { return string(JsonParser.parseString(json).getAsJsonObject(), "code"); }
        catch (RuntimeException ignored) { return ""; }
    }

    private static String string(JsonObject object, String key) {
        try { return object.get(key).getAsString(); }
        catch (RuntimeException ignored) { return ""; }
    }

    private static boolean optedIn(JsonObject request, String name) {
        JsonElement value = request.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() && value.getAsBoolean();
    }

    private static boolean closeHeld(State state, ServerPlayer player, boolean tellClient) {
        return closeHeld(state, player, tellClient ? "Планшет больше не находится в нужной руке." : null);
    }

    private static boolean closeHeld(State state, ServerPlayer player, String notice) {
        Held held = state.held.remove(player.getUUID());
        if (held != null) {
            state.runtime.disconnect(player.getUUID());
            if (held.accepted) ModernNetwork.sendPose(player, 0);
            if (notice != null) {
                JsonObject revoked = new JsonObject();
                revoked.addProperty("op", "revoked");
                if (!held.session.isEmpty()) revoked.addProperty("session", held.session);
                revoked.addProperty("message", notice);
                ModernNetwork.send(player, revoked.toString());
            }
        }
        return held != null;
    }

    private static void fanLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && dev.aiadvisor.tablet.fan.GameFan.needsWelcome(player))
            ModernNetwork.send(player,dev.aiadvisor.tablet.fan.GameFan.welcome(localHost(player)&&!player.server.isPublished()));
    }

    private static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            State state = state(player);
            if (state != null) {
                closeHeld(state, player, false);
                state.budgets.remove(player.getUUID());
                state.tabletReactions.forget(player.getUUID());
            }
        }
    }

    private static void starterLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        State state = state(player);
        if (state != null) grantStarter(state, player);
    }

    private static void grantStarter(State state, ServerPlayer player) {
        if (blockedHostClaim(player)) return;
        state.starter.grant(state.runtime, player, ModernTablet.TABLET.get(),
                (stack, owner, tablet) -> bind(stack, new Identity(owner, tablet)));
    }

    private static void startTracking(PlayerEvent.StartTracking event) {
        if (event.getEntity() instanceof ServerPlayer observer && event.getTarget() instanceof ServerPlayer tracked) {
            State state = state(observer);
            Held held = state == null ? null : state.held.get(tracked.getUUID());
            if (held != null && held.accepted) {
                ModernNetwork.sendPoseTo(observer, tracked, held.hand == InteractionHand.MAIN_HAND ? 1 : 2);
            }
        }
    }

    private static void tickPlayer(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        State state = state(player);
        if (state == null) return;

        Held held = state.held.get(player.getUUID());
        if (held != null && !valid(state, player, held)) closeHeld(state, player, true);
        if (player.tickCount % 10 != 0) return;
        if (player.tickCount % 20 == 0) grantStarter(state, player);

        // Retain a held instance before scanning the remaining slots; slot order is deterministic.
        Set<Identity> seen = new HashSet<>();
        Identity main = identity(player.getMainHandItem());
        Identity off = identity(player.getOffhandItem());
        if (main != null && !stale(state, player.getMainHandItem())) seen.add(main);
        if (off != null && !stale(state, player.getOffhandItem())) {
            if (!seen.add(off)) player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
        }
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!isTablet(stack)) continue;
            adoptCraft(state, stack);
            Identity id = identity(stack);
            boolean duplicate = id != null && stack != player.getMainHandItem() && stack != player.getOffhandItem()
                    && !seen.add(id);
            if (stale(state, stack) || duplicate) inventory.setItem(i, ItemStack.EMPTY);
        }
        if (!blockedHostClaim(player))
            state.tabletReactions.sample(player, player.containerMenu, stack -> reactionIdentity(state, player, stack));
    }

    private static void tickEntity(EntityTickEvent.Post event) {
        if (event.getEntity() instanceof ItemEntity item && item.level() instanceof ServerLevel level
                && item.tickCount % 20 == 0 && isTablet(item.getItem())) {
            State state = state(level.getServer());
            if (state != null && stale(state, item.getItem())) item.discard();
        }
    }

    private static void openContainer(PlayerContainerEvent.Open event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        State state = state(player);
        if (state == null) return;
        var menu = event.getContainer();
        int amount = Math.min(512, menu.slots.size());
        boolean changed = false;
        for (int i = 0; i < amount; i++) {
            var slot = menu.slots.get(i);
            try {
                if (stale(state, slot.getItem())) {
                    slot.set(ItemStack.EMPTY);
                    slot.setChanged();
                    changed = true;
                }
            } catch (RuntimeException inaccessible) {
                // Specialized and virtual slots can reject ordinary container access.
            }
        }
        if (changed) menu.broadcastChanges();
        if (!blockedHostClaim(player))
            state.tabletReactions.sample(player, menu, stack -> reactionIdentity(state, player, stack));
    }

    private static UUID reactionIdentity(State state, ServerPlayer player, ItemStack stack) {
        Identity id = identity(stack);
        return id != null && player.getUUID().equals(id.owner) && state.runtime.isActive(id.owner, id.tablet)
                ? id.tablet : null;
    }

    private static void tabletTossed(ItemTossEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player) || blockedHostClaim(player)) return;
        State state = state(player);
        if (state != null) state.tabletReactions.dropped(player, reactionIdentity(state, player, event.getEntity().getItem()));
    }

    private static void tabletContainerClosed(PlayerContainerEvent.Close event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || blockedHostClaim(player)) return;
        State state = state(player);
        if (state != null) state.tabletReactions.sample(player, event.getContainer(), stack -> reactionIdentity(state, player, stack));
    }

    private static void loadChunk(ChunkEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level && event.getChunk() instanceof LevelChunk chunk) {
            State state = state(level.getServer());
            if (state != null) state.pendingChunks.offer(chunk);
        }
    }

    private static void tickServer(ServerTickEvent.Post event) {
        dev.aiadvisor.tablet.fan.GameFan.tick(event.getServer());
        State state = state(event.getServer());
        if (state == null) return;
        for (int i = 0; i < 4; i++) {
            LevelChunk chunk = state.pendingChunks.poll();
            if (chunk == null) break;
            if (!(chunk.getLevel() instanceof ServerLevel level) ||
                    level.getChunkSource().getChunkNow(chunk.getPos().x, chunk.getPos().z) != chunk) continue;
            for (var blockEntity : chunk.getBlockEntities().values()) {
                if (blockEntity.isRemoved() || !(blockEntity instanceof Container container)) continue;
                if (blockEntity instanceof RandomizableContainer randomizable && randomizable.getLootTable() != null) continue;
                try {
                    int bound = Math.min(512, container.getContainerSize());
                    for (int slot = 0; slot < bound; slot++) {
                        if (stale(state, container.getItem(slot))) {
                            container.setItem(slot, ItemStack.EMPTY);
                            container.setChanged();
                        }
                    }
                } catch (RuntimeException inaccessible) {
                    // A modded container may not expose mutable slots for raw chunk-time access.
                }
            }
        }
        state.pendingCrafts.values().removeIf(craft -> craft.expires <= state.server.getTickCount());
        if (state.building != null && state.building.advance()) {
            state.runtime.replaceIndex(state.building.result(), state.building.mods());
            state.building = null;
        }
    }

    private static void reload(OnDatapackSyncEvent event) {
        if (event.getPlayer() != null) return;
        State state = state(event.getPlayerList().getServer());
        if (state != null) state.beginIndex();
    }

    private static String playerContext(ServerPlayer player, boolean share, boolean shareInventory) {
        var out = new StringBuilder();
        if (share) {
            out.append("Dimension: ").append(player.level().dimension().location())
                    .append("\nBiome: ").append(player.level().getBiome(player.blockPosition()).unwrapKey()
                            .map(key -> key.location().toString()).orElse("unknown"))
                    .append("\nMain hand: ").append(BuiltInRegistries.ITEM.getKey(player.getMainHandItem().getItem()));
        }
        if (share) out.append("\n").append(dev.aiadvisor.tablet.fan.GameSocialSnapshot.capture(player));
        if (share && shareInventory) {
            var counts = new java.util.TreeMap<String, Integer>();
            var inventory = player.getInventory();
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                ItemStack stack = inventory.getItem(i);
                if (!stack.isEmpty()) counts.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                        stack.getCount(), Integer::sum);
            }
            if (!counts.isEmpty()) {
                out.append("\nInventory (item IDs/counts only):");
                for (Map.Entry<String, Integer> entry : counts.entrySet()) {
                    if (out.length() + entry.getKey().length() + 16 > 1800) break;
                    out.append('\n').append(entry.getKey()).append(": ").append(entry.getValue());
                }
            }
        }
        return out.toString();
    }

    private record Identity(UUID owner, UUID tablet) {}
    private record Crafted(Identity id, int expires) {}
    private static final class Budget {
        long window = Long.MIN_VALUE;
        int remaining;
    }

    private static final class Held {
        final InteractionHand hand;
        final Identity id;
        final boolean local;
        boolean accepted;
        String session = "";
        Held(InteractionHand hand, Identity id, boolean local) {
            this.hand = hand;
            this.id = id;
            this.local = local;
        }
    }

    private static final class State {
        final MinecraftServer server;
        final AdvisorRuntime runtime;
        final GameStarterTablet starter = new GameStarterTablet();
        final GameTabletReactions tabletReactions = new GameTabletReactions();
        final Map<UUID, Held> held = new HashMap<>();
        final Map<UUID, Crafted> pendingCrafts = new HashMap<>();
        final Map<UUID, Budget> budgets = new HashMap<>();
        final ArrayBlockingQueue<LevelChunk> pendingChunks = new ArrayBlockingQueue<>(512);
        ModernRecipeSnapshot building;
        int lastManualRescan = -1000;

        State(MinecraftServer server) {
            this.server = server;
            this.runtime = new AdvisorRuntime(server.getWorldPath(LevelResource.ROOT));
        }

        void beginIndex() {
            var resources = server.getResourceManager();
            runtime.reloadBlueprints(() -> dev.aiadvisor.tablet.structure.GameBlueprints.load(resources, "structure"));
            runtime.indexStarted();
            building = new ModernRecipeSnapshot(server,
                    ModList.get().getMods().stream().map(info -> info.getModId() + " | " + info.getDisplayName())
                            .sorted().toList());
        }
    }
}

