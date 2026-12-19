package dev.aiadvisor.tablet;

import dev.aiadvisor.tablet.fan.FanEmotions;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.aiadvisor.tablet.ai.AiClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/** An owner-controlled profile for a client connected to a LAN game. It never writes to a world or network. */
public final class PersonalLanAi implements AutoCloseable {
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Set<String> PROVIDERS = Set.of("openai", "gemini", "claude", "ollama", "lmstudio", "qwen", "deepseek");
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(job -> {
        Thread thread = new Thread(job, "ai-advisor-personal-io");
        thread.setDaemon(true);
        return thread;
    });
    private static final int HISTORY_SIZE = 40;
    private static final int MAX_FILE_BYTES = 262_144;
    private final AiClient ai;
    private final UUID player;
    private final Path file;
    private final AdvisorVault vault;
    private final String pinnedTestEndpoint;

    public PersonalLanAi(Path gameDirectory, UUID player) {
        this(gameDirectory, player, "", new AiClient(true));
    }

    PersonalLanAi(Path gameDirectory, UUID player, String testEndpoint, AiClient ai) {
        Path local = gameDirectory.toAbsolutePath().normalize().resolve("config").resolve("ai-advisor-personal-fan");
        this.player = player;
        this.file = local.resolve(player.toString() + ".json");
        this.vault = new AdvisorVault(local.resolve("client-lan-v1"), local.resolve("vault"));
        this.ai = ai;
        this.pinnedTestEndpoint = testEndpoint;
    }

    public CompletableFuture<JsonObject> loadSettings() {
        return io(() -> settings(load()));
    }

    public CompletableFuture<JsonObject> changeSettings(JsonObject requested) {
        JsonObject changes = requested.deepCopy();
        return io(() -> {
            JsonObject profile = load();
            String current = text(profile, "provider", "openai", 16);
            String provider = text(changes, "provider", current, 16).strip().toLowerCase(Locale.ROOT);
            if (!PROVIDERS.contains(provider)) throw new AiClient.Failure("BAD_CONFIGURATION");
            String model = text(changes, "model", current.equals(provider) ? text(profile, "model", "", 120) : "", 120).strip();
            String prompt = text(changes, "systemPrompt", text(profile, "systemPrompt", "", 1024), 1024);
            double temperature = number(changes, "temperature", number(profile, "temperature", .4));
            boolean context = bool(changes, "shareContext", bool(profile, "shareContext", false));
            boolean inventory = context && bool(changes, "shareInventory", bool(profile, "shareInventory", false));
            var config = new AiClient.Config(provider, pinnedTestEndpoint, model, temperature, prompt);
            String scope = scope(config);
            if (bool(changes, "clearKey", false)) vault.remove(player, provider, scope);
            profile.addProperty("provider", provider);
            profile.addProperty("model", model);
            profile.addProperty("systemPrompt", prompt);
            profile.addProperty("temperature", temperature);
            profile.addProperty("shareContext", context);
            profile.addProperty("shareInventory", inventory);
            write(profile);
            return settings(profile);
        });
    }

    public CompletableFuture<JsonObject> putKey(String key) {
        if (key == null || key.isBlank() || key.length() > 2048
                || key.chars().anyMatch(c -> c < 33 || c > 126)) {
            return CompletableFuture.failedFuture(new AiClient.Failure("AUTH"));
        }
        return io(() -> {
            JsonObject profile = load();
            AiClient.Config cfg = config(profile);
            vault.put(player, cfg.provider(), scope(cfg), key);
            return settings(profile);
        });
    }

    public CompletableFuture<List<AiClient.Model>> models() {
        return operation(false, (cfg, key) -> ai.listModels(cfg, key));
    }

    public CompletableFuture<String> test() {
        return operation(true, ai::test);
    }

    public CompletableFuture<String> prepareLookup(String text) {
        return io(() -> redact(text, key(config(load()))));
    }

    public CompletableFuture<String> prepareQuestion(String text) {
        return io(() -> {
            AiClient.Config cfg = config(load());
            if (cfg.model().isBlank()) throw new AiClient.Failure("MODEL_REQUIRED");
            String key = key(cfg);
            requireKey(cfg, key);
            return redact(text, key);
        });
    }

    public CompletableFuture<String> ask(String user, String context) {
        return operation(true, (cfg, key) -> {
            List<AiClient.Line> conversation = new ArrayList<>();
            String lastRelationship="";
            try {
                JsonArray saved = history(load());
                for(int i=saved.size()-1;i>=0;i--){
                    JsonElement row=saved.get(i);
                    if(!row.isJsonObject())continue;
                    var object=row.getAsJsonObject();
                    if(!"assistant".equals(text(object,"role","",12)))continue;
                    var previous=FanEmotions.relationship(text(object,"relationship","",16));
                    if(previous.isPresent()){lastRelationship=previous.get().key();break;}
                }
                for (int i = Math.max(0, saved.size() - 12); i < saved.size(); i++) {
                    JsonElement row = saved.get(i);
                    if (!row.isJsonObject()) continue;
                    String role = text(row.getAsJsonObject(), "role", "", 12);
                    String message = redact(text(row.getAsJsonObject(), "text", "", 1500), key);
                    if (("user".equals(role) || "assistant".equals(role)) && !message.isBlank()) {
                        conversation.add(new AiClient.Line(role, message));
                    }
                }
            } catch (IOException damaged) {
                return CompletableFuture.failedFuture(damaged);
            }
            conversation.add(new AiClient.Line("user", redact(user, key)));
            var filtered = new AiClient.Config(cfg.provider(), cfg.endpoint(), cfg.model(), cfg.temperature(),
                    redact(cfg.systemPrompt(), key));
            String relationshipContext=lastRelationship.isEmpty()?"":" Previously reported fictional relationship: "+lastRelationship+".";
            return ai.ask(filtered, key, conversation, redact(context, key)+relationshipContext);
        });
    }

    public CompletableFuture<JsonObject> historyPage(int page) {
        return io(() -> {
            JsonArray all = history(load());
            int end = Math.max(0, all.size() - Math.max(0, Math.min(100, page)) * 5);
            int start = Math.max(0, end - 5);
            JsonArray messages = new JsonArray();
            for (int i = start; i < end; i++) messages.add(all.get(i));
            JsonObject data = new JsonObject();
            data.addProperty("page", page);
            data.addProperty("hasMore", start > 0);
            data.add("messages", messages);
            if (page==0) data.add("emotions",FanEmotions.summarize(all));
            return data;
        });
    }

    public CompletableFuture<Void> remember(String question, String answer, JsonArray recipes) {
        return remember(question,answer,recipes,new JsonArray(),"calm");
    }

    public CompletableFuture<Void> remember(String question, String answer, JsonArray recipes, JsonArray structures, String mood) {
        return remember(question,answer,recipes,structures,mood,null);
    }

    public CompletableFuture<Void> remember(String question, String answer, JsonArray recipes, JsonArray structures, String mood,
                                             FanEmotions.Relationship relationship) {
        final JsonArray storedCards = new JsonArray();
        // Keep complete cards, including their slot coordinates, within the local history budget.
        int bytes = 2;
        for (JsonElement card : recipes) {
            if (storedCards.size() == 3) break;
            if (!card.isJsonObject()) continue;
            int next = JSON.toJson(card).getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1;
            if (bytes + next > 4096) continue;
            storedCards.add(card.deepCopy());
            bytes += next;
        }
        return io(() -> {
            JsonObject profile = load();
            String key = key(config(profile));
            JsonArray history = history(profile);
            history.add(line("user", redact(question, key), new JsonArray()));
            var saved=line("assistant", redact(answer, key), storedCards);
            saved.add("structures",structures.deepCopy());
            saved.addProperty("mood",mood);
            if(relationship!=null)saved.addProperty("relationship",relationship.key());
            history.add(saved);
            while (history.size() > HISTORY_SIZE) history.remove(0);
            profile.add("history", history);
            write(profile);
            return null;
        });
    }

    private JsonObject settings(JsonObject profile) throws IOException {
        AiClient.Config cfg = config(profile);
        JsonObject out = new JsonObject();
        out.addProperty("provider", cfg.provider());
        out.addProperty("model", cfg.model());
        out.addProperty("systemPrompt", cfg.systemPrompt());
        out.addProperty("temperature", cfg.temperature());
        out.addProperty("owner", true);
        out.addProperty("canUse", true);
        out.addProperty("canEdit", true);
        out.addProperty("canSaveKey", true);
        out.addProperty("borrowed", false);
        out.addProperty("hasKey", !key(cfg).isEmpty());
        boolean context = bool(profile, "shareContext", false);
        out.addProperty("shareContext", context);
        out.addProperty("shareInventory", context && bool(profile, "shareInventory", false));
        return out;
    }

    private static JsonObject line(String role, String value, JsonArray recipes) {
        JsonObject obj = new JsonObject();
        obj.addProperty("role", role);
        obj.addProperty("text", clipped(value, 840));
        obj.add("recipes", recipes);
        return obj;
    }

    private <T> CompletableFuture<T> operation(boolean needsModel, Operation<T> op) {
        CompletableFuture<T> result = new CompletableFuture<>();
        AtomicReference<CompletableFuture<T>> active = new AtomicReference<>();
        io(() -> {
            if (result.isCancelled()) return null;
            AiClient.Config cfg = config(load());
            if (needsModel && cfg.model().isBlank()) throw new AiClient.Failure("MODEL_REQUIRED");
            String key = key(cfg);
            requireKey(cfg, key);
            if (result.isCancelled()) return null;
            CompletableFuture<T> request = op.start(cfg, key);
            active.set(request);
            if (result.isCancelled()) request.cancel(true);
            request.whenComplete((value, fail) -> {
                if (fail == null) result.complete(value);
                else result.completeExceptionally(fail);
            });
            return null;
        }).whenComplete((ignored, fail) -> {
            if (fail != null) result.completeExceptionally(fail);
        });
        result.whenComplete((ignored, fail) -> {
            CompletableFuture<T> request = active.get();
            if (result.isCancelled() && request != null) request.cancel(true);
        });
        return result;
    }

    private interface Operation<T> {
        CompletableFuture<T> start(AiClient.Config cfg, String key);
    }

    private static <T> CompletableFuture<T> io(Callable<T> action) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return action.call();
            } catch (AiClient.Failure known) {
                throw known;
            } catch (Exception damaged) {
                // Do not propagate messages that might include settings or secrets.
                throw new CompletionException(new AiClient.Failure("LOCAL_STORAGE"));
            }
        }, IO);
    }

    private static void requireKey(AiClient.Config cfg, String key) {
        if (key.isBlank() && !"ollama".equals(cfg.provider()) && !"lmstudio".equals(cfg.provider())) {
            throw new AiClient.Failure("NO_KEY");
        }
    }

    private String scope(AiClient.Config cfg) {
        return "personal-lan|" + ai.credentialScope(cfg);
    }

    private String key(AiClient.Config cfg) throws IOException {
        return vault.read(player, cfg.provider(), scope(cfg));
    }

    private AiClient.Config config(JsonObject profile) {
        String provider = text(profile, "provider", "openai", 16);
        if (!PROVIDERS.contains(provider)) provider = "openai";
        return new AiClient.Config(provider, pinnedTestEndpoint, text(profile, "model", "", 120),
                number(profile, "temperature", .4), text(profile, "systemPrompt", "", 1024));
    }

    private JsonObject load() throws IOException {
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return new JsonObject();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_FILE_BYTES) {
            throw new IOException("Invalid personal AI profile");
        }
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }

    private void write(JsonObject profile) throws IOException {
        String data = JSON.toJson(profile);
        if (data.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_FILE_BYTES) {
            throw new IOException("Personal profile exceeds limit");
        }
        AdvisorRuntime.atomic(file, data);
    }

    private static JsonArray history(JsonObject obj) {
        JsonElement one = obj.get("history");
        return one != null && one.isJsonArray() ? one.getAsJsonArray() : new JsonArray();
    }

    private static boolean bool(JsonObject obj, String name, boolean fallback) {
        JsonElement one = obj.get(name);
        return one != null && one.isJsonPrimitive() && one.getAsJsonPrimitive().isBoolean()
                ? one.getAsBoolean() : fallback;
    }

    private static double number(JsonObject obj, String name, double fallback) {
        JsonElement one = obj.get(name);
        if (one == null || !one.isJsonPrimitive() || !one.getAsJsonPrimitive().isNumber()) return fallback;
        double n = one.getAsDouble();
        return Double.isFinite(n) && n >= 0 && n <= 1 ? n : fallback;
    }

    private static String text(JsonObject obj, String name, String fallback, int max) {
        JsonElement one = obj.get(name);
        return one != null && one.isJsonPrimitive() && one.getAsJsonPrimitive().isString()
                ? clipped(one.getAsString(), max) : fallback;
    }

    private static String clipped(String value, int max) {
        if (value.length() <= max) return value;
        if (Character.isHighSurrogate(value.charAt(max - 1))) max--;
        return value.substring(0, max);
    }

    private static String redact(String value, String key) {
        return key.isEmpty() ? value : value.replace(key, "[redacted]");
    }

    @Override public void close() { ai.close(); }
}
