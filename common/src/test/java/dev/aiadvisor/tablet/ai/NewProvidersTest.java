package dev.aiadvisor.tablet.ai;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

final class NewProvidersTest {
    private static final String KEY = "private-test-key";

    private static AiClient.Config config(String provider, String endpoint, String model) {
        return new AiClient.Config(provider, endpoint, model, .2, "");
    }

    @Test void defaultEndpointsAreCanonicalAndCannotBorrowAnotherProviderOrigin() {
        var policy = new EndpointPolicy(Set.of(), false);
        var qwen = policy.resolve(config("qwen", "", "qwen3.8-flash"));
        assertEquals("https://dashscope-intl.aliyuncs.com/compatible-mode/v1/chat/completions", qwen.uri().toString());
        assertEquals("https://dashscope-intl.aliyuncs.com/compatible-mode/v1/models", qwen.catalogUri().toString());
        assertTrue(qwen.keyRequired());
        var deepseek = policy.resolve(config("deepseek", "", "deepseek-flash"));
        assertEquals("https://api.deepseek.com/chat/completions", deepseek.uri().toString());
        assertEquals("https://api.deepseek.com/models", deepseek.catalogUri().toString());
        assertTrue(deepseek.keyRequired());
        assertThrows(AiClient.Failure.class, () -> policy.resolve(config("qwen", "https://api.deepseek.com", "qwen3.8-flash")));
        assertThrows(AiClient.Failure.class, () -> policy.resolve(config("deepseek", "https://api.deepseek.com/unrelated", "deepseek-flash")));
        assertThrows(AiClient.Failure.class, () -> policy.resolve(config("qwen", "https://dashscope-intl.aliyuncs.com.evil.invalid", "qwen3.8-flash")));
    }

    @Test void discoveryAndConversationUseProviderSpecificParameters() throws Exception {
        var failure = new AtomicReference<Throwable>();
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        server.createContext("/", exchange -> {
            try (exchange) {
                var body = "{}";
                int status = 200;
                try {
                    assertEquals("Bearer " + KEY, exchange.getRequestHeaders().getFirst("Authorization"));
                    assertNull(exchange.getRequestURI().getRawQuery());
                    var path = exchange.getRequestURI().getPath();
                    boolean qwen = path.startsWith("/compatible-mode/v1/");
                    if (path.endsWith("/models")) {
                        assertEquals("GET", exchange.getRequestMethod());
                        body = qwen ? "{\"data\":[{\"id\":\"qwen3.8-flash\"},{\"id\":\"qwen-tts\"},{\"id\":\"third-party\"}]}"
                            : "{\"data\":[{\"id\":\"deepseek-flash\",\"name\":\"DeepSeek Flash\",\"output_modalities\":[\"text\"]},"
                                + "{\"id\":\"nontext\",\"output_modalities\":[\"image\"]}]}";
                    } else {
                        assertEquals(qwen ? "/compatible-mode/v1/chat/completions" : "/chat/completions", path);
                        assertEquals("POST", exchange.getRequestMethod());
                        var request = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                        assertEquals(qwen ? "qwen3.8-flash" : "deepseek-flash", request.get("model").getAsString());
                        assertFalse(request.get("stream").getAsBoolean());
                        assertNotNull(request.get("max_tokens"));
                        if (qwen) assertFalse(request.get("enable_thinking").getAsBoolean());
                        else assertEquals("disabled", request.getAsJsonObject("thinking").get("type").getAsString());
                        body = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"Answer\",\"reasoning_content\":\"not displayed\"}}]}";
                    }
                    calls.incrementAndGet();
                } catch (RuntimeException | AssertionError e) {
                    status = 500;
                    failure.compareAndSet(null, e);
                }
                byte[] response = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        try (var client = new AiClient(true)) {
            var qwen = config("qwen", origin, "qwen3.8-flash");
            var deepseek = config("deepseek", origin, "deepseek-flash");
            assertEquals(List.of(new AiClient.Model("qwen3.8-flash", "qwen3.8-flash")), client.listModels(qwen, KEY).join());
            assertEquals(List.of(new AiClient.Model("deepseek-flash", "DeepSeek Flash")), client.listModels(deepseek, KEY).join());
            var message = List.of(new AiClient.Line("user", "Hello"));
            assertEquals("Answer", client.ask(qwen, KEY, message, "").join());
            assertEquals("Answer", client.ask(deepseek, KEY, message, "").join());
            assertEquals(4, calls.get());
        } finally {
            server.stop(0);
            assertNull(failure.get(), "mock verified the HTTP route, header and body");
        }
    }
}
