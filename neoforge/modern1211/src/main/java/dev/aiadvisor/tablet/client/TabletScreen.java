package dev.aiadvisor.tablet.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.aiadvisor.tablet.AdvisorRuntime;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Client-only UI; parsing outside the screen never propagates malformed input to the game. */
public final class TabletScreen extends Screen {
    private static final int FRAME = 0xff18243a, PANEL = 0xff101827, SURFACE = 0xff080f1c;
    private static final int LINE = 0xff2d4058, MUTED = 0xff9bb0c8, TEXT = 0xffe0edf7;
    private static final int ACCENT = 0xff6de7d1, ALERT = 0xffffa6a6, CARD = 0xff1b2d43;
    private static final int ROW = 11;
    private static final int MAX_TIMELINE = 100;
    private static final Pattern INLINE = Pattern.compile("\\*\\*([^\\n*]{1,180})\\*\\*|\u0060([^\\n\u0060]{1,180})\u0060|\\*([^\\n*]{1,180})\\*");
    private static final String[] PROVIDERS = {"openai", "gemini", "claude", "ollama", "lmstudio"};
    private static final String[] PROVIDER_LABELS = {"OpenAI compatible", "Gemini", "Claude", "Ollama", "LM Studio"};
    private static final HttpClient PROVISION_HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();

    private static final int CHAT = 0, SETTINGS = 1, CONTEXT = 2, CREDENTIALS = 3;
    private final Consumer<String> sender;
    private final String session;
    private final boolean ru;
    private final ClientItemHints itemHints = new ClientItemHints();
    private final List<Entry> timeline = new ArrayList<>();
    private final List<DrawRow> rows = new ArrayList<>();
    private int tab = CHAT, left, top, right, bottom, bodyL, bodyR, bodyT, bodyB;
    private int chatTop, chatBottom, contentHeight, scroll, historyPage, recipes, mods, revision;
    private boolean owner, canUse, canSaveKey, hasKey, guestAllowed, shareContext, shareInventory;
    private boolean draftGuest, draftContext, draftInventory, generating, released, older, keyPending;
    private boolean toastError;
    private String notice = "", revoked = "", draftMessage = "", provider = "openai";
    private String endpoint = "", model = "", systemPrompt = "";
    private String draftProvider = "openai", draftEndpoint = "", draftModel = "", draftTemperature = "0.4", draftPrompt = "";
    private String provisioningUrl = "", provisioningToken = "";
    private double temperature = 0.4;
    private boolean canRescan, indexing;
    private int indexPollTicks, rescanTicks, rescanRevision;
    private MultiLineEditBox composer;
    private MultiLineEditBox promptInput;
    private EditBox endpointInput, modelInput, temperatureInput;
    private SecretBox keyInput;
    private Button sendButton, cancelButton, historyButton;

    private TabletScreen(JsonObject opened, Consumer<String> sender) {
        super(Component.literal("AI Advisor Tablet"));
        this.sender = sender;
        this.session = str(opened, "session", "");
        this.ru = Minecraft.getInstance().getLanguageManager().getSelected().startsWith("ru");
        applySettings(opened);
        applyIndex(opened);
    }

    /** Called by the client network adapter on the Minecraft client main thread. */
    public static void receive(String json, Consumer<String> sender) {
        if (json == null || json.length() > 131072) return;
        try {
            JsonObject data = JsonParser.parseString(json).getAsJsonObject();
            Minecraft mc = Minecraft.getInstance();
            String op = str(data, "op", "");
            if ("opened".equals(op)) {
                TabletScreen screen = new TabletScreen(data, sender);
                if (screen.session.isBlank()) return;
                mc.setScreen(screen);
                screen.askForHistory(0);
                screen.send("index", o -> {});
            } else if (mc.screen instanceof TabletScreen screen) {
                String responseSession = str(data, "session", "");
                if (responseSession.isEmpty() || screen.session.equals(responseSession)) screen.onPacket(op, data);
            } else if ("error".equals(op) && str(data, "session", "").isEmpty()) {
                TabletScreen screen = new TabletScreen(data, sender);
                screen.revoked = str(data, "message", screen.tr("Access refused.", "Доступ запрещён."));
                mc.setScreen(screen);
            }
        } catch (IllegalArgumentException | IllegalStateException | com.google.gson.JsonParseException ignored) {
            // Bad payloads are ignored without printing secrets or chat.
        }
    }

    private void onPacket(String op, JsonObject data) {
        switch (op) {
            case "settings" -> {
                applySettings(data);
                toast(str(data, "message", tr("Settings updated.", "Настройки сохранены.")), false);
                if (tab != CHAT) arrangeWidgets();
            }
            case "history" -> {
                int page = num(data, "page", 0);
                if (page != historyPage) return;
                List<Entry> received = new ArrayList<>();
                for (JsonElement one : list(data, "messages")) {
                    if (!one.isJsonObject() || received.size() == MAX_TIMELINE) break;
                    JsonObject message = one.getAsJsonObject();
                    received.add(new Entry(str(message, "role", "assistant"), limited(str(message, "text", ""), 12000), recipeList(message)));
                }
                int oldHeight = contentHeight;
                if (page == 0) timeline.clear();
                timeline.addAll(0, received);
                while (timeline.size() > MAX_TIMELINE) {
                    int drop = page == 0 ? 0 : timeline.size() - 1;
                    timeline.remove(drop);
                }
                older = bool(data, "hasMore", false);
                rebuildRows(page == 0);
                if (page > 0 && tab == CHAT) scroll = clamp(scroll + contentHeight - oldHeight, 0, maxScroll());
            }
            case "index" -> {
                applyIndex(data);
                String message = str(data, "message", "");
                if (!message.isBlank()) toast(message, false);
                if (tab == CONTEXT) arrangeWidgets();
            }
            case "status" -> {
                String state = str(data, "state", "idle");
                generating = state.equals("generating") || state.equals("testing");
                String message = str(data, "message", "");
                if (!message.isBlank()) toast(message, false);
            }
            case "result" -> {
                generating = false;
                String answer = str(data, "text", "");
                if (!answer.isBlank()) append(new Entry("assistant", limited(answer, 12000), recipeList(data)));
            }
            case "error" -> {
                generating = false;
                if (tab == CONTEXT && rescanTicks > 0) {
                    rescanTicks = 0;
                    arrangeWidgets();
                }
                toast(str(data, "message", tr("Request failed.", "Запрос не выполнен.")), true);
            }
            case "revoked" -> {
                generating = false;
                released = true;
                revoked = str(data, "message", tr("The tablet session has expired.", "Сеанс планшета завершён."));
                timeline.clear();
                rows.clear();
                arrangeWidgets();
            }
            default -> { }
        }
        updateButtons();
    }

    private void applySettings(JsonObject data) {
        owner = bool(data, "owner", owner);
        canUse = bool(data, "canUse", canUse);
        canSaveKey = bool(data, "canSaveKey", canSaveKey);
        hasKey = bool(data, "hasKey", hasKey);
        guestAllowed = bool(data, "guestAllowed", guestAllowed);
        shareContext = bool(data, "shareContext", shareContext);
        shareInventory = bool(data, "shareInventory", shareInventory);
        provider = str(data, "provider", provider).toLowerCase(Locale.ROOT);
        endpoint = str(data, "endpoint", endpoint);
        model = str(data, "model", model);
        systemPrompt = str(data, "systemPrompt", systemPrompt);
        temperature = decimal(data, "temperature", temperature);
        provisioningUrl = str(data, "keyProvisionUrl", "");
        provisioningToken = str(data, "keyProvisionToken", "");
        draftGuest = guestAllowed;
        draftContext = shareContext;
        draftInventory = shareInventory;
        draftProvider = provider;
        draftEndpoint = endpoint;
        draftModel = model;
        draftPrompt = systemPrompt;
        draftTemperature = Double.toString(temperature);
    }

    private void applyIndex(JsonObject data) {
        recipes = num(data, "recipes", recipes);
        mods = num(data, "mods", mods);
        revision = num(data, "revision", revision);
        canRescan = bool(data, "canRescan", canRescan || owner);
        indexing = bool(data, "indexing", indexing);
        if (rescanTicks > 0 && revision != rescanRevision && !indexing) rescanTicks = 0;
    }

    @Override protected void init() {
        if (composer != null && tab == CHAT) draftMessage = composer.getValue();
        if (tab == SETTINGS) keepSettingsDraft();
        arrangeWidgets();
    }

    private void arrangeWidgets() {
        clearWidgets();
        composer = null; promptInput = null; endpointInput = null; modelInput = null; temperatureInput = null;
        keyInput = null; sendButton = null; cancelButton = null; historyButton = null;
        int halfWidth = Math.min(268, (width - 12) / 2);
        int halfHeight = Math.min(180, (height - 10) / 2);
        left = width / 2 - halfWidth;
        right = width / 2 + halfWidth;
        top = height / 2 - halfHeight;
        bottom = height / 2 + halfHeight;
        bodyL = left + 10; bodyR = right - 10;
        bodyT = top + 51; bodyB = bottom - 23;

        addButton(right - 29, top + 7, 21, 17, "×", this::onClose);
        if (!revoked.isEmpty()) {
            addButton(bodyL, bodyB - 20, Math.min(130, bodyR - bodyL), 20, tr("Close", "Закрыть"), this::onClose);
            return;
        }

        int tabWidth = Math.max(35, (bodyR - bodyL - 8) / 3);
        addButton(bodyL, top + 27, tabWidth, 18, tr("Chat", "Чат"), () -> changeTab(CHAT)).active = tab != CHAT;
        addButton(bodyL + tabWidth + 4, top + 27, tabWidth, 18, tr("AI settings", "Настройки ИИ"),
            () -> changeTab(SETTINGS)).active = tab != SETTINGS && tab != CREDENTIALS;
        addButton(bodyL + 2 * (tabWidth + 4), top + 27, tabWidth, 18, tr("Context", "Контекст"),
            () -> changeTab(CONTEXT)).active = tab != CONTEXT;

        if (tab == CHAT) buildChat();
        else if (tab == SETTINGS) buildSettings();
        else if (tab == CREDENTIALS) buildCredentials();
        else buildContext();
        updateButtons();
    }

    private void changeTab(int which) {
        if (tab == CHAT && composer != null) draftMessage = composer.getValue();
        if (tab == SETTINGS) keepSettingsDraft();
        tab = which;
        arrangeWidgets();
        if (which == CONTEXT) send("index", o -> {});
    }

    private void keepSettingsDraft() {
        if (endpointInput == null) return;
        draftEndpoint = endpointInput.getValue();
        draftModel = modelInput.getValue();
        draftTemperature = temperatureInput.getValue();
        draftPrompt = promptInput.getValue();
    }

    private void buildChat() {
        int boxHeight = clamp((bodyB - bodyT) / 4, 25, 59);
        int inputY = bodyB - boxHeight;
        int controls = clamp((bodyR - bodyL) / 5, 56, 96);
        int gap = 5;
        chatTop = bodyT + 18;
        chatBottom = inputY - 5;
        composer = new MultiLineEditBox(font, bodyL, inputY, Math.max(25, bodyR - bodyL - controls - gap),
            boxHeight, Component.literal(tr("Ask about this world…", "Спроси об этом мире…")),
            Component.literal(tr("Message", "Сообщение")));
        composer.setCharacterLimit(4096);
        composer.setValue(draftMessage);
        addRenderableWidget(composer);
        sendButton = addButton(bodyR - controls, inputY, controls, 19, tr("Send", "Отправить"), this::submitChat);
        cancelButton = addButton(bodyR - controls, inputY + 21, controls, 19, tr("Cancel", "Отмена"),
            () -> send("cancel", o -> {}));
        historyButton = addButton(bodyR - 91, bodyT, 91, 15, tr("Older messages", "Ранние сообщения"),
            () -> askForHistory(historyPage + 1));
        rebuildRows(true);
    }

    private void buildSettings() {
        int total = bodyR - bodyL, gap = 5, col = (total - gap) / 2, x2 = bodyL + col + gap;
        boolean shortView = bodyB - bodyT < 120;
        int first = bodyT + 10, second = first + (shortView ? 25 : 32);
        int fieldHeight = shortView ? 15 : 19;
        int footer = bodyB - 19;
        addButton(bodyL, first, col, fieldHeight, providerLabel(draftProvider), this::cycleProvider).active = owner;
        endpointInput = edit(x2, first, col, fieldHeight, tr("Approved endpoint", "Разрешённый адрес"),
            draftEndpoint, 320, owner);
        modelInput = edit(bodyL, second, col, fieldHeight, tr("Model", "Модель"), draftModel, 120, owner);
        temperatureInput = edit(x2, second, col, fieldHeight, tr("Temperature", "Температура"), draftTemperature, 8, owner);
        int promptY = second + fieldHeight + 13;
        int promptHeight = Math.max(13, footer - promptY - 5);
        promptInput = new MultiLineEditBox(font, bodyL, promptY, total, promptHeight,
            Component.literal(tr("System instructions…", "Инструкции для ИИ…")),
            Component.literal(tr("System prompt", "Системный промпт")));
        promptInput.setCharacterLimit(1024);
        promptInput.setValue(draftPrompt);
        if (owner) addRenderableWidget(promptInput);
        int third = Math.max(33, (total - 8) / 3);
        addButton(bodyL, footer, third, 19, tr("Save", "Сохранить"), this::saveSettings);
        addButton(bodyL + third + 4, footer, third, 19, tr("Test connection", "Проверить связь"),
            () -> send("test", o -> {})).active = owner;
        addButton(bodyL + 2 * (third + 4), footer, third, 19, tr("API key", "API-ключ"),
            () -> changeTab(CREDENTIALS)).active = owner;
    }

    private void buildCredentials() {
        int total = bodyR - bodyL;
        int editY = bodyT + 42;
        keyInput = new SecretBox(bodyL, editY, total, 20);
        keyInput.setMaxLength(2048);
        keyInput.active = localKeyAllowed() || dedicatedUrl() != null;
        addRenderableWidget(keyInput);
        int footer = bodyB - 19;
        int b = Math.max(44, (total - 8) / 3);
        URI destination = dedicatedUrl();
        if (destination != null && font.width(authority(destination)) > total - 7) keyInput.active = false;
        addButton(bodyL, footer, b, 19, tr("Back", "Назад"), () -> changeTab(SETTINGS));
        addButton(bodyL + b + 4, footer, b, 19, tr("Save key", "Записать ключ"), this::saveKey)
            .active = keyInput.active && !keyPending;
        addButton(bodyL + 2 * (b + 4), footer, b, 19, tr("Remove key", "Удалить ключ"),
            () -> {
                keyInput.setValue("");
                send("settings", data -> data.addProperty("clearKey", true));
            }).active = hasKey && !keyPending;
    }

    private void buildContext() {
        int total = bodyR - bodyL;
        int b = (total - 6) / 2;
        int third = Math.max(33, (total - 8) / 3);
        int row = bodyB - 38;
        addButton(bodyL, row, third, 16, (draftContext ? "✓ " : "○ ") + tr("World context", "Контекст мира"),
            () -> { draftContext = !draftContext;
                if (!draftContext) draftInventory = false;
                savePrivacy(); arrangeWidgets(); });
        addButton(bodyL + third + 4, row, third, 16, (draftInventory ? "✓ " : "○ ") + tr("Inventory", "Инвентарь"),
            () -> { draftInventory = !draftInventory; savePrivacy(); arrangeWidgets(); }).active = draftContext;
        addButton(bodyL + 2 * (third + 4), row, third, 16, (draftGuest ? "✓ " : "○ ") + tr("Guest access", "Доступ гостям"),
            () -> { draftGuest = !draftGuest; savePrivacy(); arrangeWidgets(); }).active = owner;
        addButton(bodyL, bodyB - 19, b, 19, tr("Refresh status", "Обновить статус"), () -> send("index", o -> {}));
        addButton(bodyL + b + 6, bodyB - 19, b, 19, tr("Rebuild recipes", "Пересканировать"), this::requestRescan)
            .active = canRescan && rescanTicks == 0 && !indexing;
    }

    private void requestRescan() {
        rescanTicks = 240;
        rescanRevision = revision;
        indexPollTicks = 0;
        send("rescan", data -> {});
        arrangeWidgets();
    }

    private EditBox edit(int x, int y, int w, int h, String label, String value, int max, boolean enabled) {
        EditBox box = new EditBox(font, x, y, w, h, Component.literal(label));
        box.setMaxLength(max);
        box.setValue(value);
        box.setEditable(enabled);
        addRenderableWidget(box);
        return box;
    }

    private Button addButton(int x, int y, int w, int h, String title, Runnable run) {
        return addRenderableWidget(new PanelButton(x, y, w, h, title, run));
    }

    private void cycleProvider() {
        keepSettingsDraft();
        int next = (providerIndex(draftProvider) + 1) % PROVIDERS.length;
        draftProvider = PROVIDERS[next];
        // An explicit new endpoint must be entered for a non-default, server-approved deployment.
        draftEndpoint = "";
        draftModel = "";
        arrangeWidgets();
    }

    private static int providerIndex(String name) {
        for (int i = 0; i < PROVIDERS.length; i++) if (PROVIDERS[i].equals(name)) return i;
        return 0;
    }

    private static String providerLabel(String value) { return PROVIDER_LABELS[providerIndex(value)]; }

    private void saveSettings() {
        keepSettingsDraft();
        double next = temperature;
        if (owner) {
            try {
                next = Double.parseDouble(draftTemperature.replace(',', '.'));
                if (!Double.isFinite(next) || next < 0 || next > 1) throw new NumberFormatException();
            } catch (NumberFormatException bad) {
                toast(tr("Temperature must be 0–1.", "Температура должна быть от 0 до 1."), true);
                return;
            }
        }
        double amount = next;
        send("settings", data -> {
            if (owner) {
                data.addProperty("provider", draftProvider);
                data.addProperty("endpoint", draftEndpoint.trim());
                data.addProperty("model", draftModel.trim());
                data.addProperty("temperature", amount);
                data.addProperty("systemPrompt", draftPrompt);
                data.addProperty("guestAllowed", draftGuest);
            }
            data.addProperty("shareContext", draftContext);
            data.addProperty("shareInventory", draftInventory);
        });
    }

    private void savePrivacy() {
        send("settings", data -> {
            if (owner) data.addProperty("guestAllowed", draftGuest);
            data.addProperty("shareContext", draftContext);
            data.addProperty("shareInventory", draftInventory);
        });
    }

    private boolean localKeyAllowed() {
        return owner && canSaveKey && Minecraft.getInstance().getSingleplayerServer() != null
            && !Minecraft.getInstance().getSingleplayerServer().isPublished();
    }

    private URI dedicatedUrl() {
        if (!owner || provisioningToken.isBlank() || Minecraft.getInstance().getConnection() == null
            || Minecraft.getInstance().getSingleplayerServer() != null) return null;
        try {
            URI uri = URI.create(provisioningUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getFragment() != null || uri.getQuery() != null || !"/v1/key".equals(uri.getPath())) return null;
            return uri;
        } catch (IllegalArgumentException wrong) {
            return null;
        }
    }

    private static String authority(URI uri) {
        return uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
    }

    private void saveKey() {
        if (keyInput == null || keyPending || !owner) return;
        String value = keyInput.getValue().trim();
        keyInput.setValue("");
        if (value.isEmpty() || value.length() > 2048 || value.chars().anyMatch(c -> c < 33 || c > 126)) {
            toast(tr("Enter a valid API key.", "Введи действующий API-ключ."), true);
            return;
        }
        if (localKeyAllowed()) {
            try {
                AdvisorRuntime.stageLocalKey(UUID.fromString(session), value);
                send("settings", data -> data.addProperty("applyStagedKey", true));
            } catch (RuntimeException refused) {
                toast(tr("The local key could not be stored.", "Не удалось сохранить локальный ключ."), true);
            }
            return;
        }
        URI uri = dedicatedUrl();
        if (uri == null) {
            toast(tr("The server did not provide a secure key endpoint.", "Сервер не предоставил защищённый адрес для ключа."), true);
            return;
        }
        JsonObject body = new JsonObject();
        body.addProperty("token", provisioningToken);
        body.addProperty("key", value);
        body.addProperty("provider", provider);
        body.addProperty("endpoint", endpoint);
        provisioningToken = "";
        keyPending = true;
        toast(tr("Saving key over HTTPS…", "Сохранение ключа по HTTPS…"), false);
        arrangeWidgets();
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(12))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)).build();
        PROVISION_HTTP.sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete((result, error) ->
            Minecraft.getInstance().execute(() -> {
                if (released || Minecraft.getInstance().screen != this) return;
                keyPending = false;
                if (error == null && result.statusCode() >= 200 && result.statusCode() < 300) {
                    hasKey = true;
                    toast(tr("API key saved.", "API-ключ сохранён."), false);
                } else {
                    toast(tr("Key was not saved. Reopen the tablet for a fresh permit.",
                        "Ключ не сохранён. Открой планшет заново, чтобы получить новое разрешение."), true);
                }
                if (tab == CREDENTIALS) arrangeWidgets();
            }));
    }

    private void submitChat() {
        if (!canUse || generating || composer == null) return;
        String value = composer.getValue().trim();
        if (value.isEmpty()) return;
        if (value.getBytes(StandardCharsets.UTF_8).length > 4096) {
            toast(tr("The message exceeds 4 KiB.", "Сообщение длиннее 4 КиБ."), true);
            return;
        }
        composer.setValue("");
        draftMessage = "";
        generating = true;
        notice = "";
        append(new Entry("user", value, List.of()));
        send("chat", o -> {
            o.addProperty("text", value);
            o.addProperty("requestId", UUID.randomUUID().toString());
            List<String> ids = itemHints.find(value);
            if (!ids.isEmpty()) {
                JsonArray hints = new JsonArray(ids.size());
                for (String id : ids) hints.add(id);
                o.add("itemHints", hints);
            }
        });
        updateButtons();
    }

    private void askForHistory(int page) {
        if (page < 0 || page > 100) return;
        historyPage = page;
        older = false;
        send("history", o -> o.addProperty("page", page));
        updateButtons();
    }

    private void send(String op, Consumer<JsonObject> body) {
        if (released || session.isBlank()) return;
        JsonObject json = new JsonObject();
        json.addProperty("op", op);
        json.addProperty("session", session);
        body.accept(json);
        sender.accept(json.toString());
    }

    private void append(Entry message) {
        timeline.add(message);
        if (timeline.size() > MAX_TIMELINE) timeline.remove(0);
        rebuildRows(true);
    }

    private void updateButtons() {
        if (sendButton != null) sendButton.active = canUse && !generating;
        if (cancelButton != null) cancelButton.active = generating;
        if (historyButton != null) historyButton.active = older;
    }

    private void toast(String text, boolean error) {
        notice = limited(text, 1024);
        toastError = error;
    }

    private void rebuildRows(boolean toBottom) {
        rows.clear();
        int y = 0, available = Math.max(34, bodyR - bodyL - 18);
        for (Entry entry : timeline) {
            boolean user = entry.role.equals("user");
            Component header = Component.literal(user ? tr("YOU", "ТЫ") : tr("ADVISOR", "СОВЕТНИК"))
                .withStyle(ChatFormatting.BOLD);
            rows.add(new DrawRow(y, header.getVisualOrderText(), user ? ACCENT : 0xffb5c9ff, ItemStack.EMPTY, false));
            y += 13;
            boolean code = false;
            String[] split = entry.text.split("\\R", -1);
            for (int i = 0; i < Math.min(split.length, 280); i++) {
                String line = split[i];
                if (line.stripLeading().startsWith("\u0060\u0060\u0060")) { code = !code; continue; }
                if (line.isBlank()) { y += 5; continue; }
                boolean heading = !code && line.matches("^#{1,6}\\s+.*");
                if (heading) line = line.replaceFirst("^#{1,6}\\s+", "");
                if (!code && (line.startsWith("- ") || line.startsWith("* "))) line = "• " + line.substring(2);
                Component content = code ? Component.literal(line).withStyle(ChatFormatting.AQUA) : formatted(line, heading);
                for (FormattedCharSequence piece : font.split(content, available)) {
                    rows.add(new DrawRow(y, piece, TEXT, ItemStack.EMPTY, false));
                    y += ROW;
                }
            }
            for (Recipe recipe : entry.recipes) {
                ResourceLocation id = ResourceLocation.tryParse(recipe.outputId);
                Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
                ItemStack icon = item == null ? ItemStack.EMPTY : new ItemStack(item);
                Component title = Component.literal(shorten(recipe.name + "   ·   " + recipe.type, available - 22))
                    .withStyle(ChatFormatting.BOLD);
                rows.add(new DrawRow(y, title.getVisualOrderText(), ACCENT, icon, true));
                y += 20;
                String ingredients = recipe.ingredients.isEmpty() ? tr("Ingredients unavailable", "Ингредиенты не отображаются")
                    : String.join("   +   ", recipe.ingredients);
                for (FormattedCharSequence ingredient : font.split(Component.literal(ingredients), available - 6)) {
                    rows.add(new DrawRow(y, ingredient, MUTED, ItemStack.EMPTY, true));
                    y += ROW;
                }
                rows.add(new DrawRow(y, Component.literal(shorten(recipe.id, available - 6)).getVisualOrderText(),
                    MUTED, ItemStack.EMPTY, true));
                y += ROW + 4;
            }
            y += 9;
        }
        contentHeight = y;
        scroll = toBottom ? maxScroll() : clamp(scroll, 0, maxScroll());
    }

    private static MutableComponent formatted(String line, boolean headline) {
        MutableComponent result = Component.empty();
        if (headline) result.withStyle(ChatFormatting.BOLD);
        Matcher matcher = INLINE.matcher(line);
        int cursor = 0;
        while (matcher.find()) {
            if (matcher.start() > cursor) result.append(Component.literal(line.substring(cursor, matcher.start())));
            if (matcher.group(1) != null) result.append(Component.literal(matcher.group(1)).withStyle(ChatFormatting.BOLD));
            else if (matcher.group(2) != null) result.append(Component.literal(matcher.group(2)).withStyle(ChatFormatting.AQUA));
            else result.append(Component.literal(matcher.group(3)).withStyle(ChatFormatting.ITALIC));
            cursor = matcher.end();
        }
        if (cursor < line.length()) result.append(Component.literal(line.substring(cursor)));
        return result;
    }

    private static List<Recipe> recipeList(JsonObject result) {
        List<Recipe> recipes = new ArrayList<>();
        for (JsonElement item : list(result, "recipes")) {
            if (recipes.size() >= 8) break;
            if (!item.isJsonObject()) continue;
            JsonObject data = item.getAsJsonObject();
            List<String> ingredients = new ArrayList<>();
            for (JsonElement ingredient : list(data, "ingredients")) {
                if (ingredients.size() >= 12) break;
                if (ingredient.isJsonPrimitive()) ingredients.add(limited(ingredient.getAsString(), 180));
            }
            String id = limited(str(data, "id", ""), 180);
            String output = limited(str(data, "outputId", ""), 180);
            recipes.add(new Recipe(id, limited(str(data, "type", ""), 80), output,
                limited(str(data, "outputName", output), 180), List.copyOf(ingredients)));
        }
        return List.copyOf(recipes);
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // The tablet draws its own backdrop before Screen renders widgets.
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float tick) {
        g.fill(0, 0, width, height, 0xc4081019);
        g.fill(left - 2, top - 2, right + 2, bottom + 2, 0xff091422);
        g.fill(left, top, right, bottom, FRAME);
        g.fill(left + 2, top + 2, right - 2, bottom - 2, PANEL);
        g.fill(left + 2, top + 2, right - 2, top + 4, ACCENT);
        g.drawString(font, "AI ADVISOR   /   TABLET", bodyL, top + 11, TEXT, false);
        g.fill(bodyL, top + 47, bodyR, top + 48, LINE);
        if (revoked.isEmpty()) {
            if (tab == CHAT) renderChat(g);
            else if (tab == SETTINGS) renderSettings(g);
            else if (tab == CREDENTIALS) renderCredentials(g);
            else renderContext(g);
        } else {
            int y = bodyT + 7;
            for (FormattedCharSequence row : font.split(Component.literal(revoked), Math.max(35, bodyR - bodyL))) {
                if (y >= bodyB - 23) break;
                g.drawString(font, row, bodyL, y, ALERT, false);
                y += ROW;
            }
        }
        g.fill(bodyL, bottom - 19, bodyR, bottom - 18, LINE);
        String status = !notice.isBlank() ? notice : (owner ? tr("OWNER MODE", "РЕЖИМ ВЛАДЕЛЬЦА")
            : tr("GUEST MODE · owner's provider", "ГОСТЕВОЙ РЕЖИМ · провайдер владельца"));
        g.drawString(font, shorten(status, Math.max(0, bodyR - bodyL)), bodyL, bottom - 14, toastError ? ALERT : MUTED, false);
        super.render(g, mouseX, mouseY, tick);
    }

    private void renderChat(GuiGraphics g) {
        String header = generating
            ? tr("Advisor is typing", "Советник печатает") + ".".repeat(1 + (int)(System.currentTimeMillis() / 350 % 3))
            : tr("Conversation", "Переписка");
        g.drawString(font, shorten(header, Math.max(20, bodyR - bodyL - 98)), bodyL, bodyT + 4,
            generating ? ACCENT : MUTED, false);
        if (chatBottom <= chatTop) return;
        g.fill(bodyL, chatTop, bodyR, chatBottom, SURFACE);
        g.enableScissor(bodyL, chatTop, bodyR, chatBottom);
        if (rows.isEmpty()) {
            String intro = canUse
                ? tr("Ask for a recipe, machine, or progression hint.", "Спроси о рецепте, станке или следующем шаге.")
                : tr("This profile does not allow guest requests.", "Этот профиль не разрешает гостевые запросы.");
            for (int i = 0; i < Math.min(2, font.split(Component.literal(intro), bodyR - bodyL - 16).size()); i++) {
                g.drawString(font, font.split(Component.literal(intro), bodyR - bodyL - 16).get(i),
                    bodyL + 7, chatTop + 7 + i * ROW, MUTED, false);
            }
        }
        for (DrawRow row : rows) {
            int y = chatTop + 5 + row.y - scroll;
            if (y < chatTop - 20) continue;
            if (y >= chatBottom) break;
            int x = bodyL + 7;
            if (row.card) {
                g.fill(bodyL + 4, y - 1, bodyR - 6, y + (row.icon.isEmpty() ? ROW : 19), CARD);
                x += 4;
            }
            if (!row.icon.isEmpty()) {
                g.renderItem(row.icon, x, y);
                x += 20;
                y += 4;
            }
            g.drawString(font, row.content, x, y, row.color, false);
        }
        if (maxScroll() > 0) {
            int h = chatBottom - chatTop;
            int thumb = Math.max(9, h * h / Math.max(h, contentHeight + 10));
            int y = chatTop + (h - thumb) * scroll / maxScroll();
            g.fill(bodyR - 4, y, bodyR - 2, y + thumb, ACCENT);
        }
        g.disableScissor();
    }

    private void renderSettings(GuiGraphics g) {
        int col = (bodyR - bodyL - 5) / 2;
        boolean shortView = bodyB - bodyT < 120;
        int first = bodyT + 10, second = first + (shortView ? 25 : 32), fieldH = shortView ? 15 : 19;
        g.drawString(font, tr("Provider", "Провайдер"), bodyL, first - 10, MUTED, false);
        g.drawString(font, shorten(tr("Approved endpoint", "Разрешённый адрес"), col), bodyL + col + 5, first - 10, MUTED, false);
        g.drawString(font, tr("Model", "Модель"), bodyL, second - 10, MUTED, false);
        g.drawString(font, tr("Temperature", "Температура"), bodyL + col + 5, second - 10, MUTED, false);
        g.drawString(font, owner ? tr("System prompt", "Системный промпт") : tr("Owner-managed profile", "Профиль настраивает владелец"),
            bodyL, second + fieldH + 3, MUTED, false);
    }

    private void renderCredentials(GuiGraphics g) {
        String status = hasKey ? tr("API KEY CONFIGURED · write-only", "КЛЮЧ НАСТРОЕН · только запись")
            : tr("NO API KEY · write-only", "КЛЮЧ НЕ ЗАДАН · только запись");
        g.drawString(font, shorten(status, bodyR - bodyL), bodyL, bodyT + 1, hasKey ? ACCENT : MUTED, false);
        URI allowed = dedicatedUrl();
        String description;
        if (localKeyAllowed()) description = tr("Stored locally. Never sent in a Minecraft packet.",
            "Хранится локально. Через игровые пакеты не передаётся.");
        else if (allowed != null) {
            String host = authority(allowed);
            // Display the entire hostname, wrapping instead of hiding the destination.
            description = tr("Save sends this key over HTTPS to:", "Ключ будет отправлен по HTTPS на:") + "\n" + host;
        } else description = tr("This server did not configure secure key entry.", "На сервере не настроен защищённый ввод ключа.");
        int y = bodyT + 14;
        for (FormattedCharSequence row : font.split(Component.literal(description), Math.max(35, bodyR - bodyL))) {
            if (y >= bodyT + 40) break;
            g.drawString(font, row, bodyL, y, MUTED, false);
            y += ROW;
        }
        String detail = tr("Save provider and model in settings before sending a key.", "Сначала сохрани провайдера и модель в настройках.");
        if (bodyB - bodyT >= 105) g.drawString(font, shorten(detail, bodyR - bodyL), bodyL, bodyT + 66, MUTED, false);
    }

    private void renderContext(GuiGraphics g) {
        int gap = 5, total = bodyR - bodyL, col = (total - gap) / 2, y = bodyT + 2;
        int cardHeight = Math.max(32, Math.min(57, bodyB - bodyT - 48));
        g.fill(bodyL, y, bodyL + col, y + cardHeight, CARD);
        g.fill(bodyL + col + gap, y, bodyR, y + cardHeight, CARD);
        g.drawString(font, tr("SERVER MODS", "МОДЫ СЕРВЕРА"), bodyL + 7, y + 6, MUTED, false);
        g.drawString(font, Integer.toString(mods), bodyL + 7, y + 19, ACCENT, false);
        g.drawString(font, tr("RECIPES", "РЕЦЕПТЫ"), bodyL + col + gap + 7, y + 6, MUTED, false);
        g.drawString(font, Integer.toString(recipes), bodyL + col + gap + 7, y + 19, ACCENT, false);
        String info = tr("Index revision: ", "Ревизия индекса: ") + revision;
        if (indexing || rescanTicks > 0) info = tr("Indexing recipes…", "Индексируются рецепты…");
        else if (revision == 0) info = tr("Waiting for the server index.", "Ожидание индекса сервера.");
        if (y + cardHeight + 10 < bodyB - 39) g.drawString(font, shorten(info, total), bodyL, y + cardHeight + 7, MUTED, false);
        if (y + cardHeight + 25 < bodyB - 39) {
            String help = tr("Quick lookups in chat: /recipe item_id and /mods",
                "Поиск в чате: /recipe item_id и /mods");
            g.drawString(font, shorten(help, total), bodyL, y + cardHeight + 21, MUTED, false);
        }
    }

    @Override public void tick() {
        super.tick();
        if (!released && canUse) itemHints.tick();
        if (rescanTicks > 0 && --rescanTicks == 0 && tab == CONTEXT && !released) arrangeWidgets();
        if (tab == CONTEXT && (indexing || rescanTicks > 0) && !released && ++indexPollTicks >= 40) {
            indexPollTicks = 0;
            send("index", data -> {});
        }
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double delta) {
        if (tab == CHAT && x >= bodyL && x < bodyR && y >= chatTop && y < chatBottom) {
            return scrollChat(delta);
        }
        return super.mouseScrolled(x, y, horizontal, delta);
    }

    private boolean scrollChat(double delta) {
        int movement = (int) Math.round(delta * 28);
        scroll = clamp(scroll - movement, 0, maxScroll());
        return true;
    }

    @Override public boolean keyPressed(int key, int scan, int mods) {
        if (tab == CHAT && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)
            && hasControlDown() && composer != null) {
            submitChat();
            return true;
        }
        if (tab == CHAT && (key == GLFW.GLFW_KEY_PAGE_UP || key == GLFW.GLFW_KEY_PAGE_DOWN)) {
            scroll = clamp(scroll + (key == GLFW.GLFW_KEY_PAGE_UP ? -1 : 1) * Math.max(10, chatBottom - chatTop - 12),
                0, maxScroll());
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void removed() {
        if (keyInput != null) keyInput.setValue("");
        if (!released) send("close", o -> {});
        released = true;
        super.removed();
    }

    private int maxScroll() { return Math.max(0, contentHeight + 8 - Math.max(1, chatBottom - chatTop)); }
    private String tr(String en, String russian) { return ru ? russian : en; }

    private String shorten(String value, int w) {
        if (w <= 0) return "";
        return font.width(value) <= w ? value : font.plainSubstrByWidth(value, Math.max(0, w - font.width("…"))) + "…";
    }

    private static int clamp(int a, int lo, int hi) { return Math.min(Math.max(a, lo), hi); }
    private static String limited(String value, int cap) { return value.length() > cap ? value.substring(0, cap) : value; }

    private static String str(JsonObject object, String key, String fallback) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return fallback;
        return value.getAsString();
    }

    private static boolean bool(JsonObject object, String key, boolean fallback) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() ? value.getAsBoolean() : fallback;
    }

    private static int num(JsonObject object, String key, int fallback) {
        JsonElement value = object.get(key);
        try { return value != null && value.isJsonPrimitive() ? value.getAsInt() : fallback; }
        catch (NumberFormatException wrong) { return fallback; }
    }

    private static double decimal(JsonObject object, String key, double fallback) {
        JsonElement value = object.get(key);
        try { return value != null && value.isJsonPrimitive() ? value.getAsDouble() : fallback; }
        catch (NumberFormatException wrong) { return fallback; }
    }

    private static JsonArray list(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray(0);
    }

    private final class PanelButton extends Button {
        private PanelButton(int x, int y, int w, int h, String label, Runnable action) {
            super(x, y, w, h, Component.literal(label), b -> action.run(), DEFAULT_NARRATION);
        }

        @Override protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            boolean highlight = isHoveredOrFocused();
            int edge = highlight && active ? ACCENT : LINE;
            int skin = active ? (highlight ? 0xff294a5a : 0xff213449) : 0xff111c2c;
            g.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(), edge);
            g.fill(getX() + 1, getY() + 1, getX() + getWidth() - 1, getY() + getHeight() - 1, skin);
            String caption = shorten(getMessage().getString(), getWidth() - 6);
            g.drawString(font, caption, getX() + (getWidth() - font.width(caption)) / 2,
                getY() + (getHeight() - font.lineHeight) / 2 + 1, active ? TEXT : MUTED, false);
        }
    }

    private final class SecretBox extends EditBox {
        private SecretBox(int x, int y, int w, int h) {
            super(TabletScreen.this.font, x, y, w, h, Component.literal(TabletScreen.this.tr("API key, write-only", "API-ключ, только запись")));
            setFormatter((value, offset) -> FormattedCharSequence.forward("*".repeat(value.length()),
                net.minecraft.network.chat.Style.EMPTY));
        }

        @Override public boolean keyPressed(int key, int scan, int mods) {
            if (hasControlDown() && (key == GLFW.GLFW_KEY_C || key == GLFW.GLFW_KEY_X)) return true;
            return super.keyPressed(key, scan, mods);
        }

        @Override public void updateWidgetNarration(NarrationElementOutput narration) {
            narration.add(NarratedElementType.TITLE, Component.literal(tr("API key, hidden", "API-ключ скрыт")));
        }
    }

    private record Entry(String role, String text, List<Recipe> recipes) {}
    private record Recipe(String id, String type, String outputId, String name, List<String> ingredients) {}
    private record DrawRow(int y, FormattedCharSequence content, int color, ItemStack icon, boolean card) {}
}
