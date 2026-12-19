package dev.aiadvisor.tablet.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ModelDiscoveryTest {
    private static final String KEY = "fake-test-key";
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<Throwable> handlerFailure = new AtomicReference<>();
    private HttpServer server;
    private AiClient enabled;
    private String origin;

    @BeforeEach void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        server.createContext("/", this::serve);
        server.start();
        origin = "http://127.0.0.1:" + server.getAddress().getPort();
        enabled = new AiClient(true);
    }

    @AfterEach void stop() {
        if (enabled != null) enabled.close();
        if (server != null) server.stop(0);
        assertNull(handlerFailure.get(), "model mock request validation");
    }

    @Test void geminiPaginatesFiltersNormalizesAndPrioritizesFlash() {
        var blank = config("gemini", "/google/v1beta", "");
        List<AiClient.Model> models = enabled.listModels(blank, KEY).join();
        assertEquals(List.of(
                new AiClient.Model("gemini-2.5-flash-lite", "Gemini 2.5 Flash Lite"),
                new AiClient.Model("gemini-2.5-flash", "Gemini 2.5 Flash"),
                new AiClient.Model("gemini-3-flash-preview", "Gemini 3 Flash Preview"),
                new AiClient.Model("gemini-2.5-pro", "Gemini 2.5 Pro")
        ), models);
        assertEquals(2, requests.get());

        var full = config("gemini", "/google/v1beta/models/gemini-2.5-pro:generateContent", "gemini-2.5-flash");
        assertEquals(enabled.credentialScope(blank), enabled.credentialScope(full));
        assertEquals("/google/v1beta/models/gemini-2.5-flash:generateContent",
                new EndpointPolicy(java.util.Set.of(), true).resolve(full).uri().getPath());
        assertThrows(AiClient.Failure.class, () -> new EndpointPolicy(java.util.Set.of(), true).resolve(blank));
    }

    @Test void openAiAndLmStudioFilterObviousNonChatIds() {
        List<AiClient.Model> expected = List.of(
                new AiClient.Model("gpt-5", "gpt-5"),
                new AiClient.Model("qwen/qwen3-instruct", "qwen/qwen3-instruct"));
        assertEquals(expected, enabled.listModels(config("openai", "/openai/v1/chat/completions", null), KEY).join());
        assertEquals(expected, enabled.listModels(config("lmstudio", "/lm/v1", null), KEY).join());
        assertEquals(2, requests.get());
    }

    @Test void claudePaginatesOllamaUsesTagsAndResultsAreBounded() {
        assertEquals(List.of(
                new AiClient.Model("claude-sonnet-model", "Claude Sonnet"),
                new AiClient.Model("claude-haiku-model", "Claude Haiku")),
                enabled.listModels(config("claude", "/anthropic/v1/messages", ""), KEY).join());
        assertEquals(List.of(new AiClient.Model("qwen3:8b", "qwen3:8b")),
                enabled.listModels(config("ollama", "/local/api", ""), "").join());
        assertEquals(64, enabled.listModels(config("openai", "/many/v1", ""), KEY).join().size());
        assertEquals(4, requests.get());
    }

    @Test void paginationHasGlobalPageLimitAndNeverFollowsRedirects() {
        assertEquals(1, enabled.listModels(config("gemini", "/loop/v1beta", ""), KEY).join().size());
        assertEquals(4, requests.get());
        assertFailure("BLOCKED_ENDPOINT", () -> enabled.listModels(config("gemini", "/redirect/v1beta", ""), KEY).join());
        assertEquals(5, requests.get());
        try (AiClient disabled = new AiClient()) {
            assertFailure("BLOCKED_ENDPOINT", () -> disabled.listModels(config("gemini", "/google/v1beta", ""), KEY).join());
            assertFailure("NO_KEY", () -> disabled.listModels(new AiClient.Config("gemini", "", "", 0, ""), "").join());
        }
        assertEquals(5, requests.get());
    }

    private AiClient.Config config(String p, String path, String model) {
        return new AiClient.Config(p, origin + path, model, 0, "");
    }

    private static void assertFailure(String code, org.junit.jupiter.api.function.Executable action) {
        CompletionException e = assertThrows(CompletionException.class, action);
        AiClient.Failure f = assertInstanceOf(AiClient.Failure.class, e.getCause());
        assertEquals(code, f.code());
    }

    private void serve(HttpExchange exchange) throws IOException {
        int received = requests.incrementAndGet();
        try {
            assertEquals("GET", exchange.getRequestMethod());
            assertEquals(0, exchange.getRequestBody().readAllBytes().length);
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getRawQuery();
            assertFalse(query != null && query.contains(KEY));
            switch (path) {
                case "/google/v1beta/models" -> {
                    googleHeaders(exchange);
                    if (query.equals("pageSize=64")) {
                        respond(exchange,200,
                                """
                                {"models":[
                                  {"name":"models/gemini-2.5-pro","displayName":"Gemini 2.5 Pro","supportedGenerationMethods":["generateContent"]},
                                  {"name":"models/gemini-2.5-tts","supportedGenerationMethods":["generateContent"]},
                                  {"name":"models/gemini-embedding-001","supportedGenerationMethods":["embedContent"]},
                                  {"name":"models/method-not-specified"},
                                  {"name":"models/fake-test-key"}],"nextPageToken":"Gem token/="}
                                """);
                    } else {
                        assertEquals("pageSize=64&pageToken=Gem+token%2F%3D", query);
                        respond(exchange,200,
                                """
                                {"models":[
                                  {"name":"models/gemini-3-flash-preview","displayName":"Gemini 3 Flash Preview","supportedGenerationMethods":["generateContent"]},
                                  {"name":"models/gemini-2.5-flash","displayName":"Gemini 2.5 Flash","supportedGenerationMethods":["generateContent"]},
                                  {"name":"models/gemini-2.5-flash-lite","displayName":"Gemini 2.5 Flash Lite","supportedGenerationMethods":["generateContent"]},
                                  {"name":"models/gemini-2.5-pro","supportedGenerationMethods":["generateContent"]}]}
                                """);
                    }
                }
                case "/openai/v1/models", "/lm/v1/models" -> {
                    assertNull(query);
                    assertEquals("Bearer " + KEY, exchange.getRequestHeaders().getFirst("Authorization"));
                    respond(exchange,200, """
                            {"data":[{"id":"gpt-5"},{"id":"text-embedding-3-small"},{"id":"whisper-1"},{"id":"omni-moderation"},
                            {"id":"gpt-3.5-turbo-instruct"},{"id":"qwen/qwen3-instruct"},{"id":"gpt-5"},{"id":"fake-test-key"}]}
                            """);
                }
                case "/anthropic/v1/models" -> {
                    assertEquals(KEY, exchange.getRequestHeaders().getFirst("x-api-key"));
                    assertEquals("2023-06-01", exchange.getRequestHeaders().getFirst("anthropic-version"));
                    if (query.equals("limit=64")) {
                        respond(exchange,200, """
                                {"data":[{"id":"claude-sonnet-model","display_name":"Claude Sonnet"}],
                                 "has_more":true,"last_id":"claude-sonnet-model"}
                                """);
                    } else {
                        assertEquals("limit=64&after_id=claude-sonnet-model",query);
                        respond(exchange,200, """
                                {"data":[{"id":"claude-haiku-model","display_name":"Claude Haiku"}],"has_more":false}
                                """);
                    }
                }
                case "/local/api/tags" -> {
                    assertNull(query);
                    assertNull(exchange.getRequestHeaders().getFirst("Authorization"));
                    respond(exchange,200,"{\"models\":[{\"name\":\"qwen3:8b\"},{\"model\":\"nomic-embed-text:latest\"}]}");
                }
                case "/many/v1/models" -> {
                    List<String> ids = new ArrayList<>();
                    for (int i = 0; i < 70; i++) ids.add("{\"id\":\"model-" + i + "\"}");
                    respond(exchange,200,"{\"data\":[" + String.join(",",ids) + "]}");
                }
                case "/loop/v1beta/models" -> {
                    googleHeaders(exchange);
                    respond(exchange,200,"{\"models\":[{\"name\":\"models/gemini-2.5-flash\",\"supportedGenerationMethods\":[\"generateContent\"]}],\"nextPageToken\":\"p" + received + "\"}");
                }
                case "/redirect/v1beta/models" -> {
                    exchange.getResponseHeaders().set("Location","/google/v1beta/models");
                    respond(exchange,302,"{}");
                }
                default -> throw new AssertionError("unexpected path "+path);
            }
        } catch (AssertionError | RuntimeException invalid) {
            handlerFailure.compareAndSet(null, invalid);
            respond(exchange,500,"{}");
        } finally {
            exchange.close();
        }
    }

    private static void googleHeaders(HttpExchange exchange) {
        assertEquals(KEY, exchange.getRequestHeaders().getFirst("x-goog-api-key"));
        assertNull(exchange.getRequestHeaders().getFirst("Authorization"));
    }

    private static void respond(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type","application/json");
        exchange.sendResponseHeaders(status,bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
