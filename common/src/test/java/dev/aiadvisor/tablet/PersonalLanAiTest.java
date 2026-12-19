package dev.aiadvisor.tablet;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.aiadvisor.tablet.ai.AiClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PersonalLanAiTest {
    @TempDir Path game;
    private static final String KEY = "unit-personal-secret-only";
    private static final String MODEL = "fake-personal-model";

    @Test void eachPlayerOwnsSettingsKeyHistoryAndProviderRequest() throws Exception {
        UUID owner = UUID.randomUUID();
        HttpServer mock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> submitted = new AtomicReference<>();
        mock.createContext("/v1/models", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] output = ("{\"data\":[{\"id\":\"" + MODEL + "\"}]}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, output.length);
            try (var response = exchange.getResponseBody()) { response.write(output); }
        });
        mock.createContext("/v1/chat/completions", exchange -> {
            submitted.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] output = "{\"choices\":[{\"message\":{\"content\":\"Use copper ingots.\"}}]}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, output.length);
            try (var response = exchange.getResponseBody()) { response.write(output); }
        });
        mock.start();
        String origin = "http://127.0.0.1:" + mock.getAddress().getPort() + "/v1";
        try (PersonalLanAi personal = new PersonalLanAi(game, owner, origin, new AiClient(true))) {
            assertFalse(personal.loadSettings().get(3, TimeUnit.SECONDS).get("hasKey").getAsBoolean());
            JsonObject change = new JsonObject();
            change.addProperty("provider", "openai");
            change.addProperty("model", MODEL);
            change.addProperty("endpoint", "https://example.invalid");
            assertEquals(MODEL, personal.changeSettings(change).get(3, TimeUnit.SECONDS).get("model").getAsString());
            JsonObject saved = personal.putKey(KEY).get(3, TimeUnit.SECONDS);
            assertTrue(saved.get("hasKey").getAsBoolean());
            assertFalse(saved.toString().contains(KEY));
            assertEquals(MODEL, personal.models().get(5, TimeUnit.SECONDS).get(0).id());
            assertEquals("Bearer " + KEY, authorization.get());
            assertEquals("Search [redacted]", personal.prepareQuestion("Search " + KEY).get(3, TimeUnit.SECONDS));
            assertEquals("Use copper ingots.", personal.ask("How? " + KEY, "Crafting context").get(5, TimeUnit.SECONDS));
            assertTrue(submitted.get().contains("Crafting context"));
            assertFalse(submitted.get().contains(KEY));
            personal.remember("How? " + KEY, "Use copper ingots.",new JsonArray(),new JsonArray(),"flustered",
                dev.aiadvisor.tablet.fan.FanEmotions.Relationship.TRUSTING).get(3,TimeUnit.SECONDS);
        } finally {
            mock.stop(0);
        }
        Path profile = game.resolve("config").resolve("ai-advisor-personal-fan").resolve(owner + ".json");
        assertFalse(Files.readString(profile).contains(KEY));
        try (PersonalLanAi reopened = new PersonalLanAi(game, owner, origin, new AiClient(true));
             PersonalLanAi other = new PersonalLanAi(game, UUID.randomUUID(), origin, new AiClient(true))) {
            assertTrue(reopened.loadSettings().get(3, TimeUnit.SECONDS).get("hasKey").getAsBoolean());
            var page=reopened.historyPage(0).get(3,TimeUnit.SECONDS);
            assertEquals(2,page.getAsJsonArray("messages").size());
            assertEquals("trusting",page.getAsJsonArray("emotions").get(0).getAsJsonObject().get("relationship").getAsString());
            assertEquals(0,other.historyPage(0).get(3,TimeUnit.SECONDS).getAsJsonArray("emotions").size());
            assertFalse(reopened.historyPage(1).get(3,TimeUnit.SECONDS).has("emotions"));
            assertFalse(other.loadSettings().get(3, TimeUnit.SECONDS).get("hasKey").getAsBoolean());
            assertEquals(0, other.historyPage(0).get(3, TimeUnit.SECONDS).getAsJsonArray("messages").size());
            assertEquals("MODEL_REQUIRED", assertInstanceOf(AiClient.Failure.class,
                    assertThrows(CompletionException.class, () -> other.prepareQuestion("How?").join()).getCause()).code());

            JsonObject clear = new JsonObject();
            clear.addProperty("clearKey", true);
            assertFalse(reopened.changeSettings(clear).get(3, TimeUnit.SECONDS).get("hasKey").getAsBoolean());
        }
    }
}
