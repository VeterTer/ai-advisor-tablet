package dev.aiadvisor.tablet.fan;

import com.google.gson.*;
import com.mojang.brigadier.CommandDispatcher;
import java.lang.ref.WeakReference;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;
import java.util.function.Predicate;
import java.util.function.BiConsumer;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.GameRules;

/** The only bridge from fictional dialogue to Minecraft effects. Main server thread only. */
public final class GameFan {
    private enum Mode { CHAT, SHOW, SANDBOX }
    private record Prop(WeakReference<Entity> entity, long expires) {}
    private static final class Moments {
        final FanPrankPulse pulse=new FanPrankPulse();
        long nextTurn, nextVisual;
        int recentVisuals;
    }
    private static final Map<MinecraftServer,WorldRules> WORLDS=new WeakHashMap<>();
    private static final class WorldRules {
        Mode mode=Mode.CHAT;
        boolean worldOptIn;
        final Map<UUID,Boolean> optIn=new HashMap<>();
        final Path file;
        WorldRules(MinecraftServer server){
            file=server.getWorldPath(LevelResource.ROOT).resolve("data/ai-advisor-tablet/fan-world.json");
            try{
                if(!Files.isRegularFile(file)||Files.size(file)>262144)return;
                var body=JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                mode=Mode.valueOf(body.get("mode").getAsString());
                worldOptIn=body.has("worldOptIn")&&body.get("worldOptIn").getAsBoolean();
                var opts=body.getAsJsonObject("players");
                for(var e:opts.entrySet()){
                    if(optIn.size()>=4096)break;
                    if(e.getValue().isJsonPrimitive()&&e.getValue().getAsJsonPrimitive().isBoolean())
                        optIn.put(UUID.fromString(e.getKey()),e.getValue().getAsBoolean());
                }
            }catch(RuntimeException|IOException invalid){mode=Mode.CHAT;worldOptIn=false;optIn.clear();}
        }
        boolean mayShow(UUID id){return Boolean.TRUE.equals(optIn.get(id));}
        void save(){
            var body=new JsonObject();
            body.addProperty("mode",mode.name());
            body.addProperty("worldOptIn",worldOptIn);
            var opts=new JsonObject();optIn.forEach((id,on)->opts.addProperty(id.toString(),on));body.add("players",opts);
            Path temp=null;
            try{
                Files.createDirectories(file.getParent());
                temp=Files.createTempFile(file.getParent(),"fan-world-", ".tmp");
                Files.writeString(temp,body.toString());
                try{Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
                catch(AtomicMoveNotSupportedException unsupported){Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING);}
            }catch(IOException failed){
                java.util.logging.Logger.getLogger("AI Advisor Tablet").warning("Could not save Fan Edition world preferences.");
            }finally{
                if(temp!=null)try{Files.deleteIfExists(temp);}catch(IOException ignored){}
            }
        }
        final Map<UUID,Long> cooldown=new HashMap<>();
        final Map<ServerPlayer,Moments> moments=new WeakHashMap<>();
        final List<Prop> props=new ArrayList<>();
    }
    private GameFan() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, Predicate<ServerPlayer> localHost,BiConsumer<ServerPlayer,String> toPlayer) {
        var root=Commands.literal("aifan");
        root.then(Commands.literal("mode")
            .requires(s->s.hasPermission(2)||real(s)!=null&&localHost.test(real(s)))
            .executes(c->{
                var r=rules(c.getSource().getServer());
                c.getSource().sendSuccess(()->Component.literal("Fan Edition: "+r.mode.name().toLowerCase(Locale.ROOT)),false);
                return 1;
            })
            .then(Commands.literal("chat").executes(c->setMode(c.getSource(),Mode.CHAT,toPlayer)))
            .then(Commands.literal("show").executes(c->setMode(c.getSource(),Mode.SHOW,toPlayer)))
            .then(Commands.literal("sandbox").executes(c->setMode(c.getSource(),Mode.SANDBOX,toPlayer))));
        root.then(Commands.literal("quiet").requires(s->real(s)!=null)
            .then(Commands.literal("on").executes(c->{var p=real(c.getSource());toPlayer.accept(p,restoreMusic());return quiet(p,true,localHost);}))
            .then(Commands.literal("off").executes(c->quiet(real(c.getSource()),false,localHost))));
        root.then(Commands.literal("world").requires(s->real(s)!=null&&localHost.test(real(s))&&privateSolo(s.getServer()))
            .then(Commands.literal("on").executes(c->world(real(c.getSource()),true,localHost)))
            .then(Commands.literal("off").executes(c->world(real(c.getSource()),false,localHost))));
        dispatcher.register(root);
    }

    private static ServerPlayer real(CommandSourceStack s) {
        return s.source instanceof ServerPlayer player && s.getEntity()==player?player:null;
    }

    private static WorldRules rules(MinecraftServer server){return WORLDS.computeIfAbsent(server,WorldRules::new);}

    private static int setMode(CommandSourceStack source,Mode mode,BiConsumer<ServerPlayer,String> toPlayer){
        var r=rules(source.getServer());
        r.mode=mode;
        r.save();
        if(mode!=Mode.SANDBOX)discardProps(r);
        if(mode==Mode.CHAT)r.moments.clear();
        if(mode==Mode.CHAT)source.getServer().getPlayerList().getPlayers().forEach(p->toPlayer.accept(p,restoreMusic()));
        source.sendSuccess(()->Component.literal("Fan Edition: "+mode.name().toLowerCase(Locale.ROOT)),false);
        return 1;
    }

    private static int quiet(ServerPlayer p,boolean enabled,Predicate<ServerPlayer> localHost){
        var r=rules(p.server);
        UUID id=p.getUUID();
        boolean first=!r.optIn.containsKey(id);
        if(first&&r.optIn.size()>=4096)return 0;
        r.optIn.put(id,!enabled);
        if(enabled)r.moments.remove(p);
        if(!enabled&&first&&localHost.test(p)&&r.mode==Mode.CHAT)r.mode=Mode.SANDBOX;
        r.save();
        p.sendSystemMessage(Component.translatable(enabled?"fan.ai_advisor_tablet.quiet.on":"fan.ai_advisor_tablet.quiet.off"));
        return 1;
    }

    private static boolean privateSolo(MinecraftServer server) {
        return !server.isDedicatedServer()&&!server.isPublished()&&server.getPlayerList().getPlayerCount()<=1;
    }

    private static int world(ServerPlayer player,boolean enabled,Predicate<ServerPlayer> localHost) {
        if(!localHost.test(player)||!privateSolo(player.server))return 0;
        var r=rules(player.server);
        if(enabled&&quiet(player,false,localHost)==0)return 0;
        r.worldOptIn=enabled;
        if(enabled)r.mode=Mode.SANDBOX;
        r.save();
        player.sendSystemMessage(Component.translatable(enabled?"fan.ai_advisor_tablet.world.on":"fan.ai_advisor_tablet.world.off"));
        return 1;
    }

    public static String welcome(boolean worldOption) {
        JsonObject result=new JsonObject();
        result.addProperty("op","fanWelcome");
        result.addProperty("worldOption",worldOption);
        return result.toString();
    }

    public static boolean needsWelcome(ServerPlayer player) {
        return !player.isSpectator()&&!rules(player.server).optIn.containsKey(player.getUUID());
    }

    /** Playful responses require both the host's world mode and this player's opt-in. */
    public static boolean canShow(ServerPlayer player) {
        if (!player.isAlive() || player.isSpectator()) return false;
        var settings = rules(player.server);
        return settings.mode != Mode.CHAT && settings.mayShow(player.getUUID());
    }

    public static void tick(MinecraftServer server){
        WorldRules r=WORLDS.get(server);
        if(r==null||server.getTickCount()%20!=0)return;
        long now=server.getTickCount();
        r.cooldown.values().removeIf(until->until<=now);
        r.props.removeIf(p->{
            Entity e=p.entity.get();
            if(e==null||e.isRemoved())return true;
            if(now>=p.expires){e.discard();return true;}
            return false;
        });
    }

    public static void stop(MinecraftServer server){
        WorldRules r=WORLDS.remove(server);
        if(r!=null)discardProps(r);
    }

    private static void discardProps(WorldRules r){
        for(var p:r.props){Entity e=p.entity.get();if(e!=null && !e.isRemoved())e.discard();}
        r.props.clear();
    }

    /** Removes the raw tool selection from any reply before it leaves the server. */
    public static String process(ServerPlayer player,String answer,ItemStack device,boolean canMutate){
        JsonObject o;
        try{o=JsonParser.parseString(answer).getAsJsonObject();}catch(RuntimeException bad){return answer;}
        JsonElement raw=o.remove("fanAction");
        JsonElement music=o.remove("fanMusic");
        JsonElement mood=o.get("mood");
        if(raw==null&&music==null&&mood==null)return answer;
        if(music!=null)offerMusic(player,music,o);
        react(player,FanDialogue.action(raw),mood,device,canMutate,o);
        return o.toString();
    }

    /** Personal LAN can relay cosmetic effects only. It cannot perform world actions. */
    public static JsonObject personal(ServerPlayer player,JsonObject request){
        JsonObject response=new JsonObject();
        response.addProperty("op","fanNotice");
        response.add("session",request.get("session"));
        offerMusic(player,request.get("music"),response);
        var action=FanDialogue.action(request.get("action"));
        if(action!=null && !(action.kind().equals("title") || action.kind().equals("scene")))action=null;
        react(player,action,request.get("mood"),ItemStack.EMPTY,false,response);
        return response;
    }

    private static String restoreMusic(){return "{\"op\":\"fanMusicState\",\"fanMusic\":\"vanilla\"}";}

    private static void offerMusic(ServerPlayer p,JsonElement raw,JsonObject response){
        if(raw==null||!raw.isJsonPrimitive()||!raw.getAsJsonPrimitive().isString()||!p.isAlive()||p.isSpectator())return;
        var rules=rules(p.server);
        if(rules.mode==Mode.CHAT||!rules.mayShow(p.getUUID()))return;
        String track=FanMusic.select(raw.getAsString());
        if(!track.isEmpty())response.addProperty("fanMusic",track);
    }

    private static void react(ServerPlayer player,FanDialogue.Action action,JsonElement mood,
                              ItemStack device,boolean canMutate,JsonObject reply){
        if(!canShow(player))return;
        var r=rules(player.server);
        var moment=r.moments.computeIfAbsent(player,ignored->new Moments());
        long now=player.server.getTickCount();
        if(now<moment.nextTurn)return;
        moment.nextTurn=now+20;
        FanDialogue.Mood feeling = mood != null && mood.isJsonPrimitive() && mood.getAsJsonPrimitive().isString()
                ? FanDialogue.Mood.parse(mood.getAsString()) : null;
        FanDialogue.Action fallback = feeling == null ? null : moment.pulse.next(feeling);
        if (offer(player,action,device,canMutate,reply,r,moment,now)) {
            moment.pulse.performed();
        } else if (fallback != null) {
            // An explicit model action has priority. Personal LAN clients can never cause
            // a server-side effect with their locally generated mood or their scene requests.
            FanDialogue.Action accent = canMutate && r.mode == Mode.SANDBOX
                    ? FanPrankPulse.sandboxAccent(feeling, moment.recentVisuals) : null;
            if (offer(player,accent,device,canMutate,reply,r,moment,now)
                    || offer(player,fallback,ItemStack.EMPTY,false,reply,r,moment,now)) {
                moment.pulse.performed();
            }
        }
    }

    private static boolean offer(ServerPlayer player,FanDialogue.Action a,ItemStack device,boolean canMutate,
                                 JsonObject reply,WorldRules r,Moments moment,long now){
        if(a==null)return false;
        var holder=player.getUUID();
        if(a.kind().equals("scene")&&a.value().equals("fake_wipe")){
            if(r.cooldown.getOrDefault(holder,0L)>now)return false;
            if(canMutate&&r.mode==Mode.SANDBOX&&r.worldOptIn&&privateSolo(player.server)){
                r.cooldown.put(holder,now+6000);
                reply.addProperty("fanFake",true);
                return true;
            }
            return false;
        }
        if(a.kind().equals("title")||a.kind().equals("scene")){
            if(now<moment.nextVisual)return false;
            moment.nextVisual=now+100;
            moment.recentVisuals=Math.min(2,moment.recentVisuals+1);
            if(a.kind().equals("title")) {
                title(player,a.value(),Component.literal(a.text()));
                reply.add("fanOverlay",a.wire());
            } else {
                scene(player,a.value());
                reply.addProperty("fanScene",a.value());
            }
            return true;
        }
        if(r.cooldown.getOrDefault(holder,0L)>now)return false;
        boolean sandbox=r.mode==Mode.SANDBOX, optedIn=r.mayShow(holder);
        boolean global=FanWorldPolicy.permitsGlobal(sandbox,optedIn,canMutate,privateSolo(player.server),r.worldOptIn,a);
        if(device.isEmpty() || !global && !FanWorldPolicy.permitsWorldAction(sandbox,optedIn,canMutate,
                player.server.isHardcore(),a))return false;
        r.cooldown.put(holder,now+FanWorldPolicy.cooldown(a));
        try {
            if(global)runGlobal(player.server,a);
            else if(!run(player,a,r))return false;
            moment.recentVisuals=0;
            reply.addProperty("fanEvent",a.kind());
            return true;
        } catch(RuntimeException rejected) {
            // Other mods may veto an operation; a prank must not disrupt server ticks.
            return false;
        }
    }

    private static void runGlobal(MinecraftServer server,FanDialogue.Action action) {
        var overworld=server.overworld();
        if(overworld==null)return;
        switch(action.value()) {
            case "time_day","time_night" -> {
                long target=action.value().equals("time_day")?1000:13000;
                long next=overworld.getDayTime()+Math.floorMod(target-Math.floorMod(overworld.getDayTime(),24000L),24000L);
                for(var level:server.getAllLevels())level.setDayTime(next);
            }
            case "weather_clear" -> overworld.setWeatherParameters(2400,0,false,false);
            case "weather_rain" -> overworld.setWeatherParameters(0,2400,true,false);
            case "daylight_on","daylight_off" -> overworld.getGameRules().getRule(GameRules.RULE_DAYLIGHT)
                .set(action.value().endsWith("_on"),server);
            case "weather_cycle_on","weather_cycle_off" -> overworld.getGameRules().getRule(GameRules.RULE_WEATHER_CYCLE)
                .set(action.value().endsWith("_on"),server);
            case "mob_spawning_on","mob_spawning_off" -> overworld.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING)
                .set(action.value().endsWith("_on"),server);
            default -> { }
        }
    }

    private static boolean isTablet(ItemStack stack){
        var k=BuiltInRegistries.ITEM.getKey(stack.getItem());
        return "ai_advisor_tablet:tablet".equals(k.toString());
    }

    private static boolean run(ServerPlayer player,FanDialogue.Action a,WorldRules rules){
        var id=ResourceLocation.tryParse(a.value());
        return switch(a.kind()){
            case "give" -> {
                var item=BuiltInRegistries.ITEM.getOptional(id).orElse(null);
                if(item==null)yield false;
                var gift=new ItemStack(item,a.count());
                int before=gift.getCount();
                player.getInventory().add(gift);
                player.inventoryMenu.broadcastChanges();
                yield gift.getCount()<before;
            }
            case "spawn" -> {
                if(rules.props.size()>=12)yield false;
                var type=BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
                if(type==null)yield false;
                var level=player.serverLevel();
                var mob=type.create(level);
                if(mob==null)yield false;
                var p=player.blockPosition().relative(player.getDirection(),2);
                if(!level.hasChunkAt(p)||!level.getWorldBorder().isWithinBounds(p))yield false;
                mob.moveTo(p.getX()+.5,p.getY()+.05,p.getZ()+.5,0,0);
                if(!level.noCollision(mob)||!level.addFreshEntity(mob))yield false;
                rules.props.add(new Prop(new WeakReference<>(mob),player.server.getTickCount()+600L));
                yield true;
            }
            case "effect" -> {
                var effect=switch(a.value()){
                    case "speed"->MobEffects.MOVEMENT_SPEED;
                    case "regeneration"->MobEffects.REGENERATION;
                    case "night_vision"->MobEffects.NIGHT_VISION;
                    case "glowing"->MobEffects.GLOWING;
                    case "darkness"->MobEffects.DARKNESS;
                    default->null;
                };
                yield effect!=null&&player.addEffect(new MobEffectInstance(effect,effectTicks(a.value()),0));
            }
            case "clear" -> {
                var inv=player.getInventory();
                for(int n=0;n<inv.getContainerSize();n++)if(!isTablet(inv.getItem(n)))inv.setItem(n,ItemStack.EMPTY);
                inv.setChanged();
                player.inventoryMenu.broadcastChanges();
                yield true;
            }
            case "kill" -> {
                if(player.server.isHardcore())yield false;
                player.kill();yield true;
            }
            default -> false;
        };
    }

    private static int effectTicks(String id){
        return switch(id){case "regeneration"->140;case "night_vision"->220;case "speed"->200;default->60;};
    }

    private static void title(ServerPlayer p,String style,Component value){
        ChatFormatting color=switch(style){
            case "scold"->ChatFormatting.RED; case "glitch"->ChatFormatting.LIGHT_PURPLE;
            case "quiet"->ChatFormatting.GRAY; case "victory"->ChatFormatting.GOLD;
            default->ChatFormatting.LIGHT_PURPLE;
        };
        Component text=value.copy().withStyle(color);
        if(style.equals("scold")||style.equals("victory"))text=text.copy().withStyle(ChatFormatting.BOLD);
        if(style.equals("quiet"))text=text.copy().withStyle(ChatFormatting.ITALIC);
        if(style.equals("glitch"))text=Component.literal("[ ▓ ] ").withStyle(ChatFormatting.DARK_PURPLE).append(text);
        p.connection.send(new ClientboundSetTitlesAnimationPacket(5,45,12));
        p.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal("RIKA / FAN EDITION").withStyle(color)));
        p.connection.send(new ClientboundSetTitleTextPacket(text));
    }

    private static void scene(ServerPlayer p,String scene){
        ParticleOptions particle=switch(scene){
            case "spotlight"->ParticleTypes.END_ROD;case "applause"->ParticleTypes.HAPPY_VILLAGER;
            case "ominous"->ParticleTypes.LARGE_SMOKE;case "sparks"->ParticleTypes.ANGRY_VILLAGER;
            default->ParticleTypes.HEART;
        };
        p.serverLevel().sendParticles(p,particle,false,p.getX(),p.getY()+1.2,p.getZ(),12,.55,.45,.55,.001);
        String style=FanPrankPulse.style(scene);
        title(p,style,Component.translatable("fan.ai_advisor_tablet.scene."+scene));
    }
}
