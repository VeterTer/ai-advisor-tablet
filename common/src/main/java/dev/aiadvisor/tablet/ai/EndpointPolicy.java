package dev.aiadvisor.tablet.ai;

import java.net.URI;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class EndpointPolicy {
    private static final String OPENAI = "https://api.openai.com";
    private static final String GEMINI = "https://generativelanguage.googleapis.com";
    private static final String CLAUDE = "https://api.anthropic.com";
    private static final String QWEN = "https://dashscope-intl.aliyuncs.com";
    private static final String DEEPSEEK = "https://api.deepseek.com";
    private static final String DASHSCOPE_BASE = "/compatible-mode/v1";
    private static final Map<String, String> OFFICIAL = Map.of(
            "openai", OPENAI, "gemini", GEMINI, "claude", CLAUDE, "qwen", QWEN, "deepseek", DEEPSEEK);
    private static final Map<String, String> DEFAULTS = Map.of(
            "openai", OPENAI + "/v1", "gemini", GEMINI + "/v1beta", "claude", CLAUDE + "/v1",
            "ollama", "http://127.0.0.1:11434", "lmstudio", "http://127.0.0.1:1234/v1",
            "qwen", QWEN + DASHSCOPE_BASE, "deepseek", DEEPSEEK);
    private static final Pattern PATH = Pattern.compile("(?:/[A-Za-z0-9_~.:-]+)*/?");
    private static final Pattern GEMINI_MODEL = Pattern.compile("[A-Za-z0-9._-]{1,128}");
    private static final Pattern MODEL = Pattern.compile("[A-Za-z0-9_./:-]{1,128}");
    private final Set<String> allowlist;
    private final boolean allowLoopback;

    EndpointPolicy(Set<String> extra, boolean allowLoopback) {
        Set<String> origins = new HashSet<>();
        for (String entry : extra == null ? Set.<String>of() : extra) {
            Parts parts = parse(entry);
            if (!parts.path.isEmpty()) throw fail("BAD_CONFIGURATION");
            if (!parts.scheme.equals("https") && !(allowLoopback && parts.loopback()))
                throw fail("BAD_CONFIGURATION");
            origins.add(parts.origin());
        }
        this.allowlist = Set.copyOf(origins);
        this.allowLoopback = allowLoopback;
    }

    private static AiClient.Failure fail(String code) { return new AiClient.Failure(code); }

    Resolved resolve(AiClient.Config cfg) {
        return resolve(cfg, true);
    }

    Resolved resolve(AiClient.Config cfg, boolean requireModel) {
        if (cfg == null || cfg.provider() == null) throw fail("BAD_CONFIGURATION");
        String provider = cfg.provider().strip().toLowerCase(Locale.ROOT);
        if (provider.equals("openai-compatible") || provider.equals("openai_compatible")) provider = "openai";
        if (provider.equals("lm-studio") || provider.equals("lm_studio")) provider = "lmstudio";
        String defaults = DEFAULTS.get(provider);
        if (defaults == null) throw fail("BAD_CONFIGURATION");
        String requested = cfg.model() == null ? "" : cfg.model().strip();
        String model = requested.isEmpty() && !requireModel
                ? "discovery-placeholder" : normalizeModel(provider, requested);
        if (model.isEmpty()) throw fail("BAD_CONFIGURATION");
        if (!Double.isFinite(cfg.temperature()) || cfg.temperature() < 0 || cfg.temperature() > 2
                || (cfg.systemPrompt() != null && cfg.systemPrompt().length() > 4_096))
            throw fail("BAD_CONFIGURATION");
        String raw = cfg.endpoint();
        Parts parts = parse(raw == null || raw.isBlank() ? defaults : raw);
        String official = OFFICIAL.get(provider);
        boolean officialEndpoint = parts.origin().equals(official);
        boolean isLocal = allowLoopback && parts.loopback();
        if (!officialEndpoint && !isLocal && !allowlist.contains(parts.origin())) throw fail("BLOCKED_ENDPOINT");
        if (!parts.scheme.equals("https") && !isLocal) throw fail("BLOCKED_ENDPOINT");
        // An official provider's credentials are never silently accepted by a different provider adapter.
        if (OFFICIAL.containsValue(parts.origin()) && !officialEndpoint) throw fail("BLOCKED_ENDPOINT");

        String path = parts.path;
        String catalogPath;
        switch (provider) {
            case "openai", "lmstudio", "qwen", "deepseek" -> {
                path = stripExactSuffix(path, "/models");
                String defaultPath = switch (provider) {
                    case "qwen" -> DASHSCOPE_BASE;
                    case "deepseek" -> "";
                    default -> "/v1";
                };
                path = route(path, defaultPath, "/chat/completions");
                catalogPath = path.substring(0, path.length() - "/chat/completions".length()) + "/models";
            }
            case "claude" -> {
                path = stripExactSuffix(path, "/models");
                path = route(path, "/v1", "/messages");
                catalogPath = path.substring(0, path.length() - "/messages".length()) + "/models";
            }
            case "ollama" -> {
                path = stripExactSuffix(path, "/api/tags");
                path = stripExactSuffix(path, "/api");
                path = route(path, "", "/api/chat");
                catalogPath = path.substring(0, path.length() - "/api/chat".length()) + "/api/tags";
            }
            case "gemini" -> {
                int formerModelAt = path.indexOf("/models/");
                if (formerModelAt >= 0) {
                    String former = path.substring(formerModelAt + "/models/".length());
                    if (!former.endsWith(":generateContent")
                            || !GEMINI_MODEL.matcher(former.substring(0, former.length() - ":generateContent".length())).matches())
                        throw fail("BAD_CONFIGURATION");
                    path = path.substring(0, formerModelAt);
                } else {
                    path = stripExactSuffix(path, "/models");
                }
                String base = path.isEmpty() ? "/v1beta" : path;
                catalogPath = base + "/models";
                path = catalogPath + "/" + model + ":generateContent";
            }
            default -> throw fail("BAD_CONFIGURATION");
        }
        // Avoid accidental credential disclosure to unrelated paths on built-in cloud origins.
        if (officialEndpoint) {
            boolean canonical = switch (provider) {
                case "openai" -> path.equals("/v1/chat/completions");
                case "claude" -> path.equals("/v1/messages");
                case "qwen" -> path.equals(DASHSCOPE_BASE + "/chat/completions");
                case "deepseek" -> path.equals("/chat/completions");
                case "gemini" -> path.equals("/v1beta/models/" + model + ":generateContent")
                        || path.equals("/v1/models/" + model + ":generateContent");
                default -> false;
            };
            if (!canonical) throw fail("BLOCKED_ENDPOINT");
        }
        return new Resolved(provider, model, URI.create(parts.origin() + path),
                URI.create(parts.origin() + catalogPath), parts.origin(),
                officialEndpoint || !isLocal && Set.of("gemini", "claude", "qwen", "deepseek").contains(provider));
    }

    static String normalizeModel(String provider, String model) {
        if ("gemini".equals(provider) && model.startsWith("models/")) model = model.substring("models/".length());
        return ("gemini".equals(provider) ? GEMINI_MODEL : MODEL).matcher(model).matches() ? model : "";
    }

    private static String stripExactSuffix(String path, String suffix) {
        return path.endsWith(suffix) ? path.substring(0, path.length() - suffix.length()) : path;
    }

    private static String route(String path, String defaultPath, String suffix) {
        if (path.endsWith(suffix)) return path;
        return (path.isEmpty() ? defaultPath : path) + suffix;
    }

    private static Parts parse(String value) {
        try {
            if (value == null || value.length() > 512) throw fail("BAD_CONFIGURATION");
            URI uri = URI.create(value.strip());
            String host = uri.getHost();
            String scheme = uri.getScheme();
            String path = uri.getRawPath();
            int port = uri.getPort();
            if (host == null || scheme == null || path == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || !PATH.matcher(path).matches()
                    || port == 0 || port > 65_535) throw fail("BAD_CONFIGURATION");
            scheme = scheme.toLowerCase(Locale.ROOT);
            host = host.toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) throw fail("BLOCKED_ENDPOINT");
            // A local hostname is rewritten to a literal; no DNS or system proxy can redirect its traffic.
            if (host.equals("localhost")) host = "127.0.0.1";
            if (host.equals("[0:0:0:0:0:0:0:1]")) host = "[::1]";
            for (String segment : path.split("/"))
                if (segment.equals(".") || segment.equals("..")) throw fail("BAD_CONFIGURATION");
            if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            if ((scheme.equals("https") && port == 443) || (scheme.equals("http") && port == 80)) port = -1;
            return new Parts(scheme, host, port, path);
        } catch (AiClient.Failure failure) {
            throw failure;
        } catch (IllegalArgumentException invalidUri) {
            throw fail("BAD_CONFIGURATION");
        }
    }

    record Resolved(String provider, String model, URI uri, URI catalogUri, String origin, boolean keyRequired) {}
    private record Parts(String scheme, String host, int port, String path) {
        String origin() { return scheme + "://" + host + (port < 0 ? "" : ":" + port); }
        boolean loopback() { return host.equals("127.0.0.1") || host.equals("[::1]"); }
    }
}
