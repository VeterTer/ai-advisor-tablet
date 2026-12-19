package dev.aiadvisor.tablet.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Bounded provider model discovery. A listing is not a billing, free quota, or compatibility commitment. */
final class ModelCatalog {
    static final int MAX_PAGES = 4;
    private static final int MAX_MODELS = 64;
    private static final String PAGE_SIZE = "64";
    // OpenAI-compatible servers generally expose no capability metadata. Exclude only clear non-chat IDs.
    private static final Pattern NON_CHAT = Pattern.compile(
            "(?:^|[./:_-])(?:ada|babbage|curie|davinci|"
                    + "whisper|moderation|embed|embeddings?|tts|audio|transcri(?:be|ption)|"
                    + "realtime|search|image|video|dall-e|sora|computer-use|rerank)(?:$|[./:_-])");

    private ModelCatalog() {}

    static URI pageUri(EndpointPolicy.Resolved endpoint, String cursor) {
        String query = switch (endpoint.provider()) {
            case "gemini" -> "pageSize=" + PAGE_SIZE + cursorParam("pageToken", cursor);
            case "claude" -> "limit=" + PAGE_SIZE + cursorParam("after_id", cursor);
            default -> "";
        };
        return query.isEmpty() ? endpoint.catalogUri() : URI.create(endpoint.catalogUri() + "?" + query);
    }

    private static String cursorParam(String name, String cursor) {
        return cursor.isEmpty() ? "" : "&" + name + "=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8);
    }

    static Page parse(String provider, JsonObject root) {
        String listField = switch (provider) {
            case "gemini", "ollama" -> "models";
            default -> "data";
        };
        JsonElement value = root.get(listField);
        if (value == null && provider.equals("gemini") && root.entrySet().isEmpty()) return new Page(List.of(), "");
        if (value == null || !value.isJsonArray()) throw new AiClient.Failure("INVALID_RESPONSE");
        List<AiClient.Model> entries = new ArrayList<>();
        for (JsonElement el : value.getAsJsonArray()) {
            if (!el.isJsonObject()) continue;
            JsonObject row = el.getAsJsonObject();
            String rawId = switch (provider) {
                case "gemini", "ollama" -> text(row, "name");
                default -> text(row, "id");
            };
            if (rawId.isEmpty() && provider.equals("ollama")) rawId = text(row, "model");
            String id = EndpointPolicy.normalizeModel(provider, rawId);
            if (id.isEmpty()) continue;
            String lower = id.toLowerCase(Locale.ROOT);
            if (provider.equals("gemini") && (!supportsGeneration(row)
                    || lower.contains("-image") || lower.contains("-audio") || lower.contains("-tts")
                    || lower.contains("-live") || lower.contains("deep-research"))) continue;
            if (provider.equals("qwen") && (!lower.startsWith("qwen") || lower.startsWith("qwen-mt")
                    || lower.contains("-omni") || lower.endsWith("-thinking"))) continue;
            if (provider.equals("deepseek") && (!allowsText(row, "input_modalities") || !allowsText(row, "output_modalities"))) continue;
            if (List.of("openai", "lmstudio", "ollama", "qwen", "deepseek").contains(provider)) {
                if (NON_CHAT.matcher(lower).find() || lower.startsWith("gpt-3.5-turbo-instruct")) continue;
            }
            String label = cleanLabel(switch (provider) {
                case "gemini" -> text(row, "displayName");
                case "claude" -> text(row, "display_name");
                case "deepseek" -> text(row, "name");
                default -> "";
            });
            entries.add(new AiClient.Model(id, label.isEmpty() ? id : label));
        }
        String next = switch (provider) {
            case "gemini" -> text(root, "nextPageToken");
            case "claude" -> bool(root, "has_more") ? text(root, "last_id") : "";
            default -> "";
        };
        if (next.length() > 2048) throw new AiClient.Failure("INVALID_RESPONSE");
        return new Page(entries, next);
    }

    private static boolean allowsText(JsonObject row, String field) {
        JsonElement value = row.get(field);
        if (value == null || value.isJsonNull()) return true;
        if (!value.isJsonArray()) return false;
        for (JsonElement modality : value.getAsJsonArray())
            if (modality.isJsonPrimitive() && modality.getAsJsonPrimitive().isString()
                    && modality.getAsString().equals("text")) return true;
        return false;
    }

    private static boolean supportsGeneration(JsonObject row) {
        JsonElement methods = row.get("supportedGenerationMethods");
        if (methods == null) methods = row.get("supportedActions");
        if (methods == null || !methods.isJsonArray()) return false;
        JsonArray arr = methods.getAsJsonArray();
        for (JsonElement method : arr)
            if (method.isJsonPrimitive() && method.getAsJsonPrimitive().isString()
                    && method.getAsString().equals("generateContent")) return true;
        return false;
    }

    static List<AiClient.Model> results(String provider, List<AiClient.Model> entries) {
        Map<String, AiClient.Model> unique = new LinkedHashMap<>();
        for (AiClient.Model entry : entries) unique.putIfAbsent(entry.id(), entry);
        List<AiClient.Model> sorted = new ArrayList<>(unique.values());
        if (provider.equals("gemini")) {
            sorted.sort(Comparator.comparingInt((AiClient.Model m) -> priority(m.id()))
                    .thenComparing(AiClient.Model::id, Comparator.reverseOrder()));
        }
        return List.copyOf(sorted.subList(0, Math.min(MAX_MODELS, sorted.size())));
    }

    private static int priority(String id) {
        if (!id.startsWith("gemini-")) return 8;
        boolean preview = id.contains("preview") || id.contains("-exp") || id.contains("experimental");
        if (id.contains("flash-lite")) return preview ? 3 : 0;
        if (id.contains("flash")) return preview ? 4 : 1;
        return preview ? 7 : 5;
    }

    private static String cleanLabel(String raw) {
        StringBuilder out = new StringBuilder();
        raw.strip().codePoints().filter(c -> c != 0x00a7 && !Character.isISOControl(c)
                && Character.getType(c) != Character.FORMAT && Character.getType(c) != Character.SURROGATE)
                .limit(96).forEach(out::appendCodePoint);
        return out.toString().strip();
    }

    private static boolean bool(JsonObject row, String name) {
        JsonElement value = row.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() && value.getAsBoolean();
    }

    private static String text(JsonObject row, String name) {
        JsonElement value = row.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }

    record Page(List<AiClient.Model> entries, String next) {}
}
