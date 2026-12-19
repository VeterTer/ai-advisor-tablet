package dev.aiadvisor.tablet.ai;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

import dev.aiadvisor.tablet.ai.AiClient.Config;
import dev.aiadvisor.tablet.ai.AiClient.Line;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import com.google.gson.JsonParser;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class AiClientTest {
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<Throwable> handlerFailure = new AtomicReference<>();
    static final List<Line> conversation = List.of(new Line("user","previous question"), new Line("assistant","previous answer"), new Line("user","find copper"));
    static final String context = "recipe_id=test:copper";
    static final String key = "test-FAKE-key-not-a-real-secret";


    private HttpServer server;
    private AiClient enabled;
    private AiClient disabled;
    private String origin;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),8);
        server.createContext("/", this::handle);
        server.start();
        origin = "http://127.0.0.1:" + server.getAddress().getPort();
        enabled = new AiClient(true);
        disabled = new AiClient();
    }

    @AfterEach
    void stop() {
        if (enabled != null) enabled.close();
        if (disabled != null) disabled.close();
        if (server != null) server.stop(0);
        assertNull(handlerFailure.get(), "provider mock request validation");
    }

    @Test
    void allAdaptersSendExpectedFormatAndReadResponses() {
        for (String provider : List.of("openai","gemini","claude","lmstudio","ollama")) {
            Config cfg = new Config(provider,origin,"test-model",0.3,"test instructions");
            assertEquals("verified [redacted]",enabled.ask(cfg,key,conversation,context).join(), provider);
        }
        assertEquals("OK",enabled.test(new Config("ollama",origin,"test-model",0.3,""),key).join());
        assertEquals(6, requests.get());
    }

    @Test
    void endpointPolicyAndCredentialScopesPreventUnsafeForwarding() {
        expect("BLOCKED_ENDPOINT",disabled.ask(new Config("openai",origin,"test-model",0,""),key,conversation,context));
        expect("BAD_CONFIGURATION",enabled.ask(new Config("openai",origin+"/%2e%2e","test-model",0,""),key,conversation,context));
        expect("BAD_CONFIGURATION",enabled.ask(new Config("openai",origin+"?key=someone","test-model",0,""),key,conversation,context));
        expect("NO_KEY",disabled.ask(new Config("openai","","gpt-5",0,""),"",conversation,context));
        assertEquals(0,requests.get());
        expect("BLOCKED_ENDPOINT",enabled.ask(new Config("openai",origin+"/redirect","test-model",0,""),key,conversation,context));
        assertEquals(1,requests.get(),"redirect never followed");
        Config a = new Config("gemini",origin,"one",0,""), b = new Config("gemini",origin,"two",0,"");
        assertEquals(enabled.credentialScope(a), enabled.credentialScope(b),"Gemini model does not change endpoint scope");
        assertNotEquals(enabled.credentialScope(a),enabled.credentialScope(new Config("gemini",origin+"/v1","one",0,"")));
        assertNotEquals(enabled.credentialScope(a),enabled.credentialScope(new Config("claude",origin,"one",0,"")));
    }

    @Test
    void exposesSafeErrorsAndRejectsOversizedResponses() {
        expect("AUTH",enabled.ask(new Config("openai",origin+"/auth","test-model",0,""),key,conversation,context));
        expect("RATE_LIMIT",enabled.ask(new Config("openai",origin+"/rate","test-model",0,""),key,conversation,context));
        expect("CONTEXT_LIMIT",enabled.ask(new Config("openai",origin+"/context","test-model",0,""),key,conversation,context));
        expect("RESPONSE_TOO_LARGE",enabled.ask(new Config("openai",origin+"/large","test-model",0,""),key,conversation,context));
        expect("RESPONSE_TOO_LARGE",enabled.ask(new Config("openai",origin+"/chunk","test-model",0,""),key,conversation,context));
        expect("INVALID_RESPONSE",enabled.ask(new Config("openai",origin+"/bad","test-model",0,""),key,conversation,context));
    }
    static void require(boolean assertion,String name) { if(!assertion) throw new AssertionError(name); }
    static void expect(String code,CompletableFuture<String> job) {
        try { job.join(); throw new AssertionError("expected "+code); }
        catch (CompletionException expected) {
            if(!(expected.getCause() instanceof AiClient.Failure failure) || !failure.code().equals(code))
                throw new AssertionError("expected "+code+" but received "+expected.getCause());
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        try {
            String path=exchange.getRequestURI().getPath();
            String raw=new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            require("POST".equals(exchange.getRequestMethod()),"HTTP method");
            require(!raw.contains(key) && exchange.getRequestURI().getRawQuery()==null, "key confined to header");
            if(path.startsWith("/redirect/")) {
                exchange.getResponseHeaders().set("Location","/not-allowed");
                respond(exchange,307,"{}");
                return;
            }
            if(path.startsWith("/auth/")) { respond(exchange,401,"{}"); return; }
            if(path.startsWith("/rate/")) { respond(exchange,429,"{}"); return; }
            if(path.startsWith("/context/")) { respond(exchange,400,"{\"error\":\"context_length_exceeded\"}"); return; }
            if(path.startsWith("/large/")) { respond(exchange,200,"A".repeat(300_000)); return; }
            if(path.startsWith("/chunk/")) {
                exchange.sendResponseHeaders(200,0);
                try { exchange.getResponseBody().write("A".repeat(300_000).getBytes(StandardCharsets.UTF_8)); }
                catch(IOException cancelled) {}
                return;
            }
            if(path.startsWith("/bad/")) { respond(exchange,200,"NOT JSON"); return; }
            JsonObject payload=JsonParser.parseString(raw).getAsJsonObject();
            String verified="verified "+key;
            boolean test=raw.contains("Reply with OK.");
            require(test || raw.contains(context) && raw.contains("find copper") && raw.contains("previous answer"),"assembled request contains context and history");
            if(path.equals("/v1/chat/completions")) {
                require(("Bearer "+key).equals(exchange.getRequestHeaders().getFirst("Authorization")),"OpenAI header");
                require(payload.has("messages") && payload.has("max_tokens"),"OpenAI payload");
                require(!payload.getAsJsonArray("messages").get(0).toString().contains(context),"world data is not a system instruction");
                respond(exchange,200,"{\"choices\":[{\"message\":{\"content\":\""+verified+"\"},\"finish_reason\":\"stop\"}]}");
            } else if(path.equals("/v1beta/models/test-model:generateContent")) {
                require(key.equals(exchange.getRequestHeaders().getFirst("x-goog-api-key")),"Gemini header");
                require(payload.has("contents") && payload.has("systemInstruction"),"Gemini payload");
                respond(exchange,200,"{\"candidates\":[{\"content\":{\"parts\":[{\"thought\":true,\"text\":\"private thought\"},{\"text\":\""+verified+"\"}]}}]}");
            } else if(path.equals("/v1/messages")) {
                require(key.equals(exchange.getRequestHeaders().getFirst("x-api-key")),"Claude header");
                require("2023-06-01".equals(exchange.getRequestHeaders().getFirst("anthropic-version")),"Claude version");
                require(payload.has("system") && payload.has("max_tokens"),"Claude payload");
                respond(exchange,200,"{\"content\":[{\"type\":\"thinking\",\"text\":\"private thought\"},{\"type\":\"text\",\"text\":\""+verified+"\"}]}");
            } else if(path.equals("/api/chat")) {
                require(payload.has("options") && !payload.get("stream").getAsBoolean(),"Ollama payload");
                respond(exchange,200,"{\"message\":{\"content\":\""+verified+"\"},\"done\":true}");
            } else {
                throw new AssertionError(path);
            }
        } catch (AssertionError failure) {
            handlerFailure.compareAndSet(null,failure);
            respond(exchange,500,"{}");
        } catch (IOException closed) {
            if(!exchange.getRequestURI().getPath().startsWith("/large/")) throw closed;
        } finally { exchange.close(); }
    }

    static void respond(HttpExchange ex,int status,String json) throws IOException {
        byte[] b=json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type","application/json");
        ex.sendResponseHeaders(status,b.length);
        ex.getResponseBody().write(b);
    }
}
