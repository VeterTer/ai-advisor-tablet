package dev.aiadvisor.tablet;

import com.google.gson.*;
import dev.aiadvisor.tablet.structure.Blueprint;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class AdvisorRuntimeTest {
    @TempDir Path world;
    private static final Gson GSON=new Gson();
    private final UUID owner=UUID.randomUUID(),guest=UUID.randomUUID();
    private final BlockingQueue<JsonObject> replies=new LinkedBlockingQueue<>();
    private void op(AdvisorRuntime r,UUID holder,UUID id,Map<String,?> request) {
        r.handle(holder,owner,id,GSON.toJson(request),"",json->replies.add(JsonParser.parseString(json).getAsJsonObject()));
    }
    private JsonObject take(String event) throws InterruptedException {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(7);
        while(System.nanoTime()<deadline){
            JsonObject p=replies.poll(200,TimeUnit.MILLISECONDS);
            if(p!=null&&event.equals(p.get("op").getAsString()))return p;
        }
        throw new AssertionError("No packet "+event);
    }
    private String open(AdvisorRuntime r,UUID who,UUID id,boolean local)throws InterruptedException {
        op(r,who,id,Map.of("op","open","local",local));
        return take("opened").get("session").getAsString();
    }
    private void awaitIndex(AdvisorRuntime r, UUID holder, UUID id, String session) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        do {
            op(r,holder,id,Map.of("op","index","session",session));
            if (take("index").get("revision").getAsInt() != 0) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("Recipe index did not become ready");
    }
    @Test void blueprintsWorkWithoutApiCredentialsAndRespectSession() throws Exception {
        try (var runtime=new AdvisorRuntime(world)) {
            UUID id=runtime.activate(owner);
            String session=open(runtime,owner,id,true);
            var blueprint=new Blueprint("mod:blast_furnace",2,2,2,List.of("minecraft:stone"),List.of(new Blueprint.Cell(1,0,1,0)));
            runtime.reloadBlueprints(()->List.of(blueprint));
            JsonObject results;
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
            do {
                op(runtime,owner,id,Map.of("op","structures","session",session,"query","blast furnace","request","sample"));
                results=take("structures");
                if(results.get("loading").getAsBoolean())Thread.sleep(10);
            } while(results.get("loading").getAsBoolean() && System.nanoTime()<deadline);
            assertEquals("mod:blast_furnace",results.getAsJsonArray("ids").get(0).getAsString());
            assertEquals("sample",results.get("request").getAsString());
            op(runtime,owner,id,Map.of("op","blueprint","session",session,"id",blueprint.id()));
            assertEquals(blueprint,Blueprint.decode(take("blueprint").getAsJsonObject("blueprint")));
            op(runtime,owner,id,Map.of("op","blueprint","session","", "id",blueprint.id()));
            assertEquals("SESSION_EXPIRED",take("error").get("code").getAsString());
        }
    }
    @Test void activationPersistsAndRevokesAllOldIds() throws Exception {
        UUID old,current;
        try(AdvisorRuntime runtime=new AdvisorRuntime(world)) {
            old=runtime.activate(owner);
            String session=open(runtime,owner,old,true);
            current=runtime.activate(owner);
            assertNotEquals(old,current);
            assertFalse(runtime.isActive(owner,old));
            op(runtime,owner,old,Map.of("op","chat","session",session,"text","Hello"));
            assertEquals("REVOKED",take("error").get("code").getAsString());
        }
        try(AdvisorRuntime runtime=new AdvisorRuntime(world)){
            assertFalse(runtime.isActive(owner,old));
            assertTrue(runtime.isActive(owner,current));
        }
    }
    @Test void guestPermissionsDuplicateUseAndOfflineSecrets() throws Exception {
        try(AdvisorRuntime runtime=new AdvisorRuntime(world)){
            UUID id=runtime.activate(owner);
            op(runtime,guest,id,Map.of("op","open","local",false));
            assertEquals("GUEST_DENIED",take("error").get("code").getAsString());
            String ownerSession=open(runtime,owner,id,true);
            op(runtime,owner,id,Map.of("op","settings","session",ownerSession,"guestAllowed",true,"model","gpt-4.1-mini"));
            assertTrue(take("settings").get("guestAllowed").getAsBoolean());
            op(runtime,guest,id,Map.of("op","open","local",false));
            assertEquals("TABLET_IN_USE",take("error").get("code").getAsString());
            runtime.disconnect(owner);
            String session=open(runtime,guest,id,false);
            op(runtime,guest,id,Map.of("op","settings","session",session,"model","cannot-change","shareContext",true,"shareInventory",true));
            assertEquals("gpt-4.1-mini",take("settings").get("model").getAsString());
            assertTrue(runtime.sharesInventory(guest));
            op(runtime,guest,id,Map.of("op","chat","session",session,"text","question"));
            assertEquals("AUTH_REQUIRED",take("error").get("code").getAsString());
        }
    }
    @Test void loopbackChatUsesAuthoritativeRecipeAndKeepsKeyOffProtocolAndDisk() throws Exception {
        String home=System.getProperty("user.home");
        System.setProperty("user.home",world.resolve("fake-home").toString());
        AtomicReference<String> body=new AtomicReference<>(),header=new AtomicReference<>();
        HttpServer mock=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        String key="test-fake-advisor-key";
        mock.createContext("/v1/chat/completions",e->{
            try(e){
                body.set(new String(e.getRequestBody().readAllBytes(),UTF_8));
                header.set(e.getRequestHeaders().getFirst("Authorization"));
                String line = body.get().contains("Я нашёл медный слиток.")
                    ? "Мне нравится медь. minecraft:copper_ingot!\n[[FAN]]{\"recipes\":[\"custom:loaded_recipe\"]}"
                    : "Н-не для меня. Скрафти minecraft:copper_ingot. " + key
                        + "\n[[FAN]]{\"mood\":\"flustered\",\"relationship\":\"trusting\"}";
                byte[] b = GSON.toJson(Map.of("choices",List.of(Map.of("message",Map.of("content",line)))))
                    .getBytes(UTF_8);
                e.getResponseHeaders().set("Content-Type","application/json");
                e.sendResponseHeaders(200,b.length);e.getResponseBody().write(b);
            }
        });
        mock.createContext("/v1/models",e->{
            try(e){
                String authorization=e.getRequestHeaders().getFirst("Authorization");
                if(!("Bearer "+key).equals(authorization)){e.sendResponseHeaders(401,-1);return;}
                byte[] bytes="{\"data\":[{\"id\":\"fake-model\"}]}".getBytes(UTF_8);
                e.getResponseHeaders().set("Content-Type","application/json");
                e.sendResponseHeaders(200,bytes.length);e.getResponseBody().write(bytes);
            }
        });
        mock.start();
        try(AdvisorRuntime runtime=new AdvisorRuntime(world.resolve("mock-world"),Map.of("lmstudio","http://127.0.0.1:"+mock.getAddress().getPort()))){
            UUID id=runtime.activate(owner);
            String session=open(runtime,owner,id,true);
            AdvisorRuntime.stageLocalKey(UUID.fromString(session),key);
            op(runtime,owner,id,Map.of("op","settings","session",session,"provider","lmstudio",
                    "endpoint","https://invalid.example","applyStagedKey",true,"guestAllowed",true));
            JsonObject settings=take("settings");
            assertTrue(settings.get("hasKey").getAsBoolean());assertFalse(settings.toString().contains(key));
            assertFalse(settings.has("endpoint"));
            assertEquals("",settings.get("model").getAsString());
            JsonObject models=take("models");
            assertEquals("fake-model",models.getAsJsonArray("models").get(0).getAsJsonObject().get("id").getAsString());
            assertFalse(models.toString().contains(key));
            op(runtime,owner,id,Map.of("op","settings","session",session,"model","fake-model"));
            assertEquals("fake-model",take("settings").get("model").getAsString());
            runtime.replaceIndex(List.of(new AdvisorRuntime.Recipe("custom:loaded_recipe","minecraft:crafting","minecraft:copper_ingot","Copper Ingot",List.of("minecraft:copper_block"))),List.of("Example Mod"));
            awaitIndex(runtime,owner,id,session);
            op(runtime,owner,id,Map.of("op","chat","session",session,"text","Как получить медный слиток?",
                    "itemHints",List.of("minecraft:copper_ingot","unverified:no_recipe","https://invalid")));
            JsonObject result=take("result");
            assertEquals("custom:loaded_recipe",result.getAsJsonArray("recipes").get(0).getAsJsonObject().get("id").getAsString());
            assertEquals("Bearer "+key,header.get());
            assertTrue(body.get().contains("custom:loaded_recipe"));assertFalse(body.get().contains(key));
            assertFalse(result.toString().contains(key));
            op(runtime,owner,id,Map.of("op","history","session",session));
            var page=take("history");
            var archive=page.getAsJsonArray("messages");
            assertEquals("trusting",result.get("relationship").getAsString());
            assertEquals("trusting",page.getAsJsonArray("emotions").get(0).getAsJsonObject().get("relationship").getAsString());
            op(runtime,owner,id,Map.of("op","history","session",session,"page",1));
            assertFalse(take("history").has("emotions"));
            assertEquals(2,archive.size());
            assertEquals("custom:loaded_recipe",archive.get(1).getAsJsonObject().getAsJsonArray("recipes").get(0)
                    .getAsJsonObject().get("id").getAsString());
            op(runtime,owner,id,Map.of("op","chat","session",session,"text","/recipe minecraft:copper_ingot"));
            assertEquals("custom:loaded_recipe",take("result").getAsJsonArray("recipes").get(0)
                    .getAsJsonObject().get("id").getAsString());
            runtime.disconnect(owner);
            op(runtime,guest,id,Map.of("op","open","local",false,"borrowed",true));
            JsonObject lan=take("opened");
            assertTrue(lan.get("borrowed").getAsBoolean());
            assertTrue(lan.get("hasKey").getAsBoolean());
            assertFalse(lan.get("canSaveKey").getAsBoolean());
            assertFalse(lan.toString().contains(key));
            String guestSession=lan.get("session").getAsString();
            op(runtime,guest,id,Map.of("op","history","session",guestSession));
            var emptyGuestHistory=take("history");
            assertEquals(0,emptyGuestHistory.getAsJsonArray("messages").size());
            assertEquals(0,emptyGuestHistory.getAsJsonArray("emotions").size());
            op(runtime,guest,id,Map.of("op","models","session",guestSession));
            assertEquals("FORBIDDEN",take("error").get("code").getAsString());
            AdvisorRuntime.stageLocalKey(UUID.fromString(guestSession),"guest-attempted-override");
            op(runtime,guest,id,Map.of("op","settings","session",guestSession,"applyStagedKey",true));
            assertFalse(take("settings").get("canSaveKey").getAsBoolean());
            Thread.sleep(2550);
            op(runtime,guest,id,Map.of("op","chat","session",guestSession,"text","Я нашёл медный слиток.",
                    "itemHints",List.of("minecraft:copper_ingot")));
            JsonObject smallTalk = take("result");
            assertEquals("Мне нравится медь. minecraft:copper_ingot!",smallTalk.get("text").getAsString());
            assertTrue(smallTalk.getAsJsonArray("recipes").isEmpty());
            assertEquals("Bearer "+key,header.get());
            assertTrue(body.get().contains("custom:loaded_recipe")); // Indexed, but not displayed.
            op(runtime,guest,id,Map.of("op","history","session",guestSession));
            assertTrue(take("history").getAsJsonArray("messages").get(1).getAsJsonObject()
                    .getAsJsonArray("recipes").isEmpty());

        }finally{
            mock.stop(0);System.setProperty("user.home",home);
        }
        try(var paths=Files.walk(world)){
            for(Path file:paths.filter(Files::isRegularFile).toList()){
                byte[] bytes=Files.readAllBytes(file);
                assertFalse(new String(bytes,UTF_8).contains(key),"Key leaked into "+file.getFileName());
            }
        }
    }
    @Test void personalLanRequiresHostModeAndOwnTabletAndReturnsOnlyContext() throws Exception {
        try(AdvisorRuntime runtime=new AdvisorRuntime(world)){
            UUID id=runtime.activate(owner);
            runtime.replaceIndex(List.of(new AdvisorRuntime.Recipe("test:copper","crafting","test:copper","Copper",List.of("test:ore"))),List.of("testmod"));
            String requestId=UUID.randomUUID().toString();
            op(runtime,owner,id,Map.of("op","open","lanPersonalEligible",true));
            var opened=take("opened");
            assertFalse(opened.get("personalLan").getAsBoolean());
            assertFalse(runtime.personalLanEnabled());
            op(runtime,owner,id, Map.of("op","personalContext","session",opened.get("session").getAsString(),"text","Copper","requestId",requestId));
            assertEquals("FORBIDDEN",take("error").get("code").getAsString());

            runtime.setPersonalLanEnabled(true);
            op(runtime,owner,id,Map.of("op","open","provision",true,"lanPersonalEligible",true));
            assertFalse(take("opened").get("personalLan").getAsBoolean());
            op(runtime,owner,id,Map.of("op","open","local",true,"lanPersonalEligible",true));
            assertFalse(take("opened").get("personalLan").getAsBoolean());

            op(runtime,owner,id,Map.of("op","open","lanPersonalEligible",true));
            opened=take("opened");
            assertTrue(opened.get("personalLan").getAsBoolean());
            assertFalse(opened.get("hasKey").getAsBoolean());
            String token=opened.get("session").getAsString();
            op(runtime,owner,id,Map.of("op","settings","session",token,"provider","deepseek","applyStagedKey",true));
            assertEquals("LOCAL_PROFILE",take("error").get("code").getAsString());
            awaitIndex(runtime,owner,id,token);
            runtime.handle(owner,owner,id,GSON.toJson(Map.of("op","personalContext","session",token,"text","Copper",
                    "requestId",requestId,"shareInventory",true)), "player-inventory-secret",
                    json->replies.add(JsonParser.parseString(json).getAsJsonObject()));
            JsonObject result=take("personalContext");
            assertEquals(requestId,result.get("requestId").getAsString());
            assertTrue(result.get("context").getAsString().contains("testmod"));
            assertFalse(result.get("context").getAsString().contains("player-inventory-secret"));
            assertEquals("test:copper",result.getAsJsonArray("recipes").get(0).getAsJsonObject().get("id").getAsString());

            runtime.setPersonalLanEnabled(false);
            op(runtime,owner,id, Map.of("op","personalContext","session",token,"text","Copper","requestId",requestId));
            assertEquals("SESSION_EXPIRED",take("error").get("code").getAsString());
        }
    }
}
