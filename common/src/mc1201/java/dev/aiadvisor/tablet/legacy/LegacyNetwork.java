package dev.aiadvisor.tablet.legacy;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Set;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

final class LegacyNetwork {
    private static final String VERSION = "5-fan";
    private static final int C2S_LIMIT = 12_288;
    private static final int S2C_LIMIT = 30_000;
    private static final Set<String> OPS = Set.of("chat", "personalContext", "cancel", "close", "settings", "test", "models", "history", "index", "rescan", "structures", "blueprint", "fanCosmetic");
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(AdvisorMod.MOD_ID,"tablet"), () -> VERSION, VERSION::equals, VERSION::equals);

    record Up(String body) {}
    record Down(String body) {}
    static final class HeldSession {
        private final InteractionHand hand;
        private final TabletItem.Binding binding;
        private final boolean local;
        private boolean opened;
        private String token = "";
        private final long started = System.nanoTime();

        HeldSession(InteractionHand hand, TabletItem.Binding binding, boolean local) {
            this.hand=hand; this.binding=binding; this.local=local;
        }

        InteractionHand hand() { return hand; }

        boolean opened() { return opened; }
    }

    static final class Budget {
        long window;
        int messages;
    }

    private LegacyNetwork() {}

    static void register() {
        CHANNEL.messageBuilder(Up.class,0,NetworkDirection.PLAY_TO_SERVER)
                .encoder((packet,buffer) -> buffer.writeUtf(packet.body(),C2S_LIMIT))
                .decoder(buffer -> new Up(readBounded(buffer,C2S_LIMIT)))
                .consumerMainThread((packet, ctx) -> {
                    ServerPlayer player = ctx.get().getSender();
                    if (player != null) receive(player, packet.body());
                    ctx.get().setPacketHandled(true);
                }).add();
        CHANNEL.messageBuilder(Down.class,1,NetworkDirection.PLAY_TO_CLIENT)
                .encoder((packet,buffer) -> buffer.writeUtf(packet.body(),S2C_LIMIT))
                .decoder(buffer -> new Down(readBounded(buffer,S2C_LIMIT)))
                .consumerMainThread((packet, ctx) -> {
                    DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> LegacyClient.receive(packet.body()));
                    ctx.get().setPacketHandled(true);
                }).add();
    }

    private static String readBounded(FriendlyByteBuf buffer, int limit) {
        // Vanilla's UTF decoder also caps characters; apply a stricter whole wire bound.
        if (buffer.readableBytes() > limit + 5) throw new IllegalArgumentException("Tablet payload exceeds protocol bound");
        String value = buffer.readUtf(limit);
        if (buffer.isReadable()) throw new IllegalArgumentException("Unexpected trailing tablet payload");
        return value;
    }

    static void toServer(String body) {
        if (body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= C2S_LIMIT) CHANNEL.sendToServer(new Up(body));
    }

    private static void toPlayer(ServerPlayer player, String json) {
        if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= S2C_LIMIT) {
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new Down(json));
        } else {
            error(player,"response_size","Ответ превышает лимит планшета.");
        }
    }

    static void fanWelcome(ServerPlayer player,boolean worldOption) { toPlayer(player,dev.aiadvisor.tablet.fan.GameFan.welcome(worldOption)); }

    static void error(ServerPlayer player, String code, String message) {
        JsonObject body = new JsonObject();
        body.addProperty("op","error");
        body.addProperty("code",code);
        body.addProperty("message",message);
        toPlayer(player,body.toString());
    }

    static void open(ServerPlayer player, AdvisorMod.ServerState state, InteractionHand hand, TabletItem.Binding binding) {
        if (AdvisorMod.blockedHostClaim(player)||!admit(player,state)) return;
        close(player,state,false);
        HeldSession held = new HeldSession(hand,binding,AdvisorMod.localHost(player));
        state.sessions.put(player.getUUID(),held);
        JsonObject request = new JsonObject();
        request.addProperty("op","open");
        dispatch(player,state,held,request);
    }

    private static void receive(ServerPlayer player, String body) {
        AdvisorMod.ServerState state = AdvisorMod.state(player.server);
        if (state == null || !player.isAlive() || !admit(player,state)) return;
        JsonObject request = parse(body);
        if (request == null) return;
        JsonElement name = request.get("op");
        if (name == null || !name.isJsonPrimitive() || !name.getAsJsonPrimitive().isString()) return;
        String op = name.getAsString();
        if (!OPS.contains(op)) return;

        HeldSession held = state.sessions.get(player.getUUID());
        if (held == null || !valid(player,state,held)) {
            close(player,state,true);
            return;
        }
        if (!held.opened) return;
        JsonElement requestedSession = request.get("session");
        if (requestedSession == null || !requestedSession.isJsonPrimitive()
                || !requestedSession.getAsJsonPrimitive().isString() || !held.token.equals(requestedSession.getAsString())) return;
        if ("fanCosmetic".equals(op)) {
            if (state.runtime.personalLanEnabled() && AdvisorMod.personalLanEligible(player,held.binding.owner()))
                toPlayer(player,dev.aiadvisor.tablet.fan.GameFan.personal(player,request).toString());
            return;
        }
        if ("rescan".equals(op)) {
            if (!AdvisorMod.localHost(player) && !player.hasPermissions(2)) {
                error(player,"permission","Пересканирование доступно администратору.");
                return;
            }
            if (state.recipeIterator == null && !state.reloadQueued) state.reloadQueued = true;
        }
        dispatch(player,state,held,request);
        if ("close".equals(op)) close(player,state,false);
    }

    private static boolean admit(ServerPlayer player, AdvisorMod.ServerState state) {
        long window = player.server.getTickCount() / 20L;
        Budget budget = state.packetBudgets.computeIfAbsent(player.getUUID(), id -> new Budget());
        if (budget.window != window) {
            budget.window = window;
            budget.messages = 0;
        }
        return ++budget.messages <= 24;
    }

    private static JsonObject parse(String body) {
        boolean quoted=false, escaped=false;
        int depth=0;
        for (int i=0; i<body.length(); i++) {
            char c=body.charAt(i);
            if (quoted) {
                if (escaped) escaped=false;
                else if (c=='\\') escaped=true;
                else if (c=='"') quoted=false;
            } else if (c=='"') quoted=true;
            else if (c=='{' || c=='[') { if (++depth>16) return null; }
            else if (c=='}' || c==']') { if (--depth<0) return null; }
        }
        if (quoted || depth!=0) return null;
        try {
            JsonElement value=JsonParser.parseString(body);
            return value.isJsonObject() ? value.getAsJsonObject() : null;
        } catch (RuntimeException malformed) { return null; }
    }

    private static void dispatch(ServerPlayer player, AdvisorMod.ServerState state, HeldSession held, JsonObject request) {
        final MinecraftServer server = player.server;
        final UUID holder = player.getUUID();
        request.remove("apiKey");
        request.remove("key");
        request.remove("secret");
        request.addProperty("local",held.local && AdvisorMod.localHost(player));
        request.remove("provision");
        request.remove("borrowed");
        request.remove("lanPersonalEligible");
        if ("open".equals(request.get("op").getAsString())) {
            request.addProperty("provision", server.isDedicatedServer() && server.usesAuthentication());
            request.addProperty("borrowed", AdvisorMod.borrowedHostTablet(player,held.binding.owner()));
            request.addProperty("lanPersonalEligible", AdvisorMod.personalLanEligible(player,held.binding.owner()));
        }
        try {
            String op = request.get("op").getAsString();
            String context = "";
            if ("chat".equals(op)) {
                context = state.context(player,held.hand);
            } else if ("personalContext".equals(op) && state.runtime.personalLanEnabled()
                    && AdvisorMod.personalLanEligible(player,held.binding.owner())) {
                boolean share = optedIn(request,"shareContext");
                context = state.context(player,held.hand,share,share && optedIn(request,"shareInventory"));
            }
            state.runtime.handle(holder,held.binding.owner(),held.binding.tablet(),request.toString(),context,
                    answer -> {
                        Runnable send = () -> {
                            if (AdvisorMod.state(server) != state || server.getPlayerList().getPlayer(holder) != player
                                    || state.sessions.get(holder) != held || !valid(player,state,held)) return;
                            JsonObject result = parse(answer);
                            if (result == null) {
                                error(player,"response","Сервер вернул неподдерживаемый ответ.");
                                return;
                            }
                            String event = result.has("op") ? result.get("op").getAsString() : "";
                            if ("opened".equals(event)) {
                                held.token = result.get("session").getAsString();
                                held.opened = true;
                                announcePose(player,held.hand,true);
                            } else if ("error".equals(event)) {
                                String code = result.has("code") ? result.get("code").getAsString() : "";
                                if (!held.opened || Set.of("GUEST_DENIED","SESSION_EXPIRED","REVOKED").contains(code)) {
                                    if (held.opened) {
                                        result.addProperty("op","revoked");
                                        result.addProperty("session",held.token);
                                    }
                                    toPlayer(player,result.toString());
                                    close(player,state,false);
                                    return;
                                }
                            }
                            String outgoing="result".equals(event)
                                ?dev.aiadvisor.tablet.fan.GameFan.process(player,answer,player.getItemInHand(held.hand),
                                    held.binding.owner().equals(holder)):answer;
                            toPlayer(player,outgoing);
                        };
                        if (server.isSameThread()) send.run(); else server.execute(send);
                    });
        } catch (RuntimeException failed) {
            error(player,"server","Не удалось обработать действие планшета.");
        }
    }

    private static boolean optedIn(JsonObject request, String name) {
        JsonElement value = request.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() && value.getAsBoolean();
    }

    private static boolean valid(ServerPlayer player, AdvisorMod.ServerState state, HeldSession held) {
        ItemStack stack = player.getItemInHand(held.hand);
        return player.isAlive() && !AdvisorMod.blockedHostClaim(player) && System.nanoTime()-held.started < java.util.concurrent.TimeUnit.MINUTES.toNanos(30)
                && (!held.local || AdvisorMod.localHost(player)) && stack.is(AdvisorMod.TABLET.get())
                && held.binding.equals(TabletItem.read(stack)) && state.runtime.isActive(held.binding.owner(),held.binding.tablet());
    }

    static void checkSession(ServerPlayer player, AdvisorMod.ServerState state) {
        HeldSession held = state.sessions.get(player.getUUID());
        if (held != null && !valid(player,state,held)) close(player,state,true);
    }

    static void reopenPersonalLanSessions(MinecraftServer server, AdvisorMod.ServerState state) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            HeldSession held = state.sessions.get(player.getUUID());
            if (held != null && AdvisorMod.personalLanEligible(player,held.binding.owner())) {
                close(player,state,"Режим личного ИИ по LAN изменился. Открой планшет заново.");
            }
        }
    }

    static void close(ServerPlayer player, AdvisorMod.ServerState state, boolean notify) {
        close(player,state,notify ? "Планшет закрыт: предмет сменился или был отозван." : null);
    }

    private static void close(ServerPlayer player, AdvisorMod.ServerState state, String notice) {
        HeldSession held = state.sessions.remove(player.getUUID());
        if (held == null) return;
        state.runtime.disconnect(player.getUUID());
        if (held.opened) announcePose(player,held.hand,false);
        if (notice != null) {
            JsonObject body = new JsonObject();
            body.addProperty("op","revoked");
            if (!held.token.isEmpty()) body.addProperty("session",held.token);
            body.addProperty("message",notice);
            toPlayer(player,body.toString());
        }
    }

    private static String pose(ServerPlayer holder, InteractionHand hand, boolean open) {
        JsonObject body = new JsonObject();
        body.addProperty("op","pose");
        body.addProperty("player",holder.getUUID().toString());
        body.addProperty("mainHand",hand==InteractionHand.MAIN_HAND);
        body.addProperty("open",open);
        return body.toString();
    }

    private static void announcePose(ServerPlayer holder, InteractionHand hand, boolean open) {
        CHANNEL.send(PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> holder),new Down(pose(holder,hand,open)));
    }

    static void sendPose(ServerPlayer viewer, ServerPlayer holder, InteractionHand hand, boolean open) {
        toPlayer(viewer,pose(holder,hand,open));
    }
}
