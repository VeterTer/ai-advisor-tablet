package dev.aiadvisor.tablet.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.aiadvisor.tablet.AdvisorRuntime;
import dev.aiadvisor.tablet.PersonalLanAi;
import dev.aiadvisor.tablet.recipe.RecipePreview;
import dev.aiadvisor.tablet.structure.Blueprint;
import dev.aiadvisor.tablet.fan.FanDialogue;
import dev.aiadvisor.tablet.fan.FanEmotions;
import dev.aiadvisor.tablet.fan.FanPrankPulse;
import dev.aiadvisor.tablet.ai.AiClient;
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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Client-only UI; parsing outside the screen never propagates malformed input to the game. */
public final class TabletScreen extends Screen {
    private static final int FRAME = 0xff35213d, PANEL = 0xff101827, SURFACE = 0xff080f1c;
    private static final int LINE = 0xff2d4058, MUTED = 0xff9bb0c8, TEXT = 0xffe0edf7;
    private static final int ACCENT = 0xfff8a9da, ALERT = 0xffffa6a6, CARD = 0xff322340;
    private static final int ROW = 11, INGREDIENT_SLOT = 19;
    private static final int SLOT_BG = 0xff0c1625, SLOT_EDGE = 0xff52647f;
    private static final int MAX_TIMELINE = 100;
    private static final int MODEL_LOAD_TIMEOUT = 1200;
    private static final Pattern INLINE = Pattern.compile("\\*\\*([^\\n*]{1,180})\\*\\*|\u0060([^\\n\u0060]{1,180})\u0060|\\*([^\\n*]{1,180})\\*");
    private static final String[] PROVIDERS = {"openai", "gemini", "claude", "ollama", "lmstudio", "qwen", "deepseek"};
    private static final String[] PROVIDER_LABELS = {"OpenAI compatible", "Gemini", "Claude", "Ollama", "LM Studio", "Qwen (DashScope)", "DeepSeek"};
    private static final String GEMINI_KEYS = "https://aistudio.google.com/app/apikey";
    private static final int CHAT = 0, SETTINGS = 1, CONTEXT = 2, CREDENTIALS = 3, MODELS = 4, GEMINI_HELP = 5, STRUCTURES = 6, EMOTIONS = 7;
    private final List<FanEmotions.Point> emotions = new ArrayList<>();
    private final Consumer<String> sender;
    private final String session;
    private final PersonalLanAi personal;
    private CompletableFuture<?> personalChat, personalModels;
    private int personalContextTicks, personalLookupTicks;
    private String personalRequestId = "", personalQuestion = "";
    private final boolean ru;
    private final ClientItemHints itemHints = new ClientItemHints();
    private final List<Entry> timeline = new ArrayList<>();
    private final List<DrawRow> rows = new ArrayList<>();
    private PreviewTooltip previewTooltip;
    private FanDialogue.Action fanOverlay;
    private int fanOverlayTicks, fanFakeTicks;
    private FanDialogue.Mood fanMood=FanDialogue.Mood.CALM;
    private int tab = CHAT, left, top, right, bottom, bodyL, bodyR, bodyT, bodyB;
    private int chatTop, chatBottom, contentHeight, scroll, historyPage, recipes, mods, revision;
    private boolean owner, canUse, canSaveKey, hasKey, guestAllowed, shareContext, shareInventory, borrowed, canEdit;
    private boolean draftGuest, draftContext, draftInventory, generating, released, older, keyPending;
    private boolean toastError;
    private String notice = "", revoked = "", draftMessage = "", provider = "openai";
    private String model = "", systemPrompt = "";
    private String draftProvider = "openai", draftModel = "", draftTemperature = "0.4", draftPrompt = "";
    private final List<ModelChoice> providerModels = new ArrayList<>();
    private int modelPage, modelLoadTicks, afterSettingsTab = -1;
    private boolean manualModel;
    private String modelStatus = "";
    private String manualModelDraft = "";
    private double temperature = 0.4;
    private boolean canRescan, indexing;
    private int indexPollTicks, rescanTicks, rescanRevision;
    private EditBox structureInput;
    private String structureQuery = "", structureStatus = "", pendingStructure = "";
    private final List<String> structureIds = new ArrayList<>();
    private int structurePage, structurePages=1, structureLayer, materialPage, structureWaitingTicks;
    private boolean showMaterials;
    private Blueprint blueprint;
    private List<ItemStack> structureItems = List.of();
    private List<java.util.Map.Entry<String,Integer>> materials = List.of();
    private MultiLineEditBox composer;
    private MultiLineEditBox promptInput;
    private EditBox modelInput, temperatureInput;
    private SecretBox keyInput;
    private Button sendButton, cancelButton, historyButton;

    private TabletScreen(JsonObject opened, Consumer<String> sender) {
        super(Component.literal("AI Advisor Tablet: Fan Edition"));
        this.sender = sender;
        this.session = str(opened, "session", "");
        this.ru = Minecraft.getInstance().getLanguageManager().getSelected().startsWith("ru");
        Minecraft minecraft = Minecraft.getInstance();
        personal = bool(opened, "personalLan", false) && bool(opened, "owner", false)
            && !bool(opened, "borrowed", false) && minecraft.player != null
            ? new PersonalLanAi(minecraft.gameDirectory.toPath(), minecraft.player.getUUID()) : null;
        if (personal == null) applySettings(opened);
        else owner = true;
        applyIndex(opened);
    }

    /** Called by the client network adapter on the Minecraft client main thread. */
    public static void receive(String json, Consumer<String> sender) {
        if (json == null || json.length() > 131072) return;
        try {
            JsonObject data = JsonParser.parseString(json).getAsJsonObject();
            Minecraft mc = Minecraft.getInstance();
            String op = str(data, "op", "");
            if ("fanMusicState".equals(op)) { FanSoundtrack.request(str(data,"fanMusic","")); return; }
            if ("fanWelcome".equals(op)) { FanWelcomeScreen.request(bool(data,"worldOption",false)); return; }
            if ("opened".equals(op)) {
                TabletScreen screen = new TabletScreen(data, sender);
                if (screen.session.isBlank()) return;
                mc.setScreen(screen);
                if (screen.personal == null) screen.askForHistory(0);
                else screen.startPersonal();
                screen.send("index", o -> {});
            } else if (mc.screen instanceof TabletScreen screen) {
                String responseSession = str(data, "session", "");
                if (screen.personal == null) {
                    if (responseSession.isEmpty() || screen.session.equals(responseSession)) screen.onPacket(op, data);
                } else if (screen.session.equals(responseSession)) {
                    screen.personalPacket(op, data);
                }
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
                boolean savedKey = keyPending;
                keyPending = false;
                applySettings(data);
                toast(str(data, "message", savedKey ? tr("API key saved.", "API-ключ сохранён.")
                    : tr("Settings updated.", "Настройки сохранены.")), false);
                if (savedKey && hasKey) {
                    afterSettingsTab = -1;
                    providerModels.clear();
                    modelStatus = "";
                    modelPage = 0;
                    manualModel = false;
                    tab = MODELS;
                    // Local LAN discovery stays on this client. In the legacy flow the server starts it.
                    modelLoadTicks = personal == null ? MODEL_LOAD_TIMEOUT : 0;
                    arrangeWidgets();
                    if (personal != null) refreshModels();
                } else if (afterSettingsTab >= 0) {
                    int next = afterSettingsTab;
                    afterSettingsTab = -1;
                    tab = next;
                    arrangeWidgets();
                    if (next == MODELS && providerModels.isEmpty() && mayLoadModels()) refreshModels();
                } else if (tab != CHAT) arrangeWidgets();
            }
            case "models" -> acceptModels(data);
            case "structures", "blueprint" -> acceptStructure(op, data);
            case "fanNotice" -> acceptFanNotice(data);
            case "history" -> {
                int page = num(data, "page", 0);
                if (page != historyPage) return;
                List<Entry> received = new ArrayList<>();
                for (JsonElement one : list(data, "messages")) {
                    if (!one.isJsonObject() || received.size() == MAX_TIMELINE) break;
                    JsonObject message = one.getAsJsonObject();
                    if ("assistant".equals(str(message,"role","")) && message.has("mood") && page==0)
                        fanMood=FanDialogue.Mood.parse(str(message,"mood","calm"));
                    received.add(new Entry(str(message, "role", "assistant"), limited(str(message, "text", ""), 12000), recipeList(message), FanDialogue.ids(message.get("structures"))));
                }
                if(page==0 && data.has("emotions")){
                    emotions.clear();
                    emotions.addAll(FanEmotions.decode(data.get("emotions")));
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
                if (!answer.isBlank()) append(new Entry("assistant", limited(answer, 12000), recipeList(data),
                    FanDialogue.ids(data.get("structures"))));
                if(data.has("mood")){
                    FanEmotions.append(emotions,FanEmotions.parse(data));
                    fanMood=FanDialogue.Mood.parse(str(data,"mood","calm"));
                    FanPortrait.react(fanMood);
                }
                acceptFanNotice(data);
            }
            case "error" -> {
                generating = false;
                afterSettingsTab = -1;
                if (keyPending || modelLoadTicks > 0) {
                    keyPending = false;
                    modelLoadTicks = 0;
                    if (tab == CREDENTIALS || tab == MODELS) arrangeWidgets();
                }
                if (tab == CONTEXT && rescanTicks > 0) {
                    rescanTicks = 0;
                    arrangeWidgets();
                }
                toast(str(data, "message", tr("Request failed.", "Запрос не выполнен.")), true);
            }
            case "revoked" -> {
                closePersonal();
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
        canEdit = bool(data, "canEdit", owner);
        canUse = bool(data, "canUse", canUse);
        canSaveKey = bool(data, "canSaveKey", canSaveKey);
        hasKey = bool(data, "hasKey", hasKey);
        borrowed = bool(data, "borrowed", borrowed);
        guestAllowed = bool(data, "guestAllowed", guestAllowed);
        shareContext = bool(data, "shareContext", shareContext);
        shareInventory = bool(data, "shareInventory", shareInventory);
        String nextProvider = str(data, "provider", provider).toLowerCase(Locale.ROOT);
        if (!nextProvider.equals(provider)) {
            providerModels.clear();
            modelPage = 0;
            modelLoadTicks = 0;
            manualModel = false;
            modelStatus = "";
        }
        provider = nextProvider;
        model = str(data, "model", model);
        systemPrompt = str(data, "systemPrompt", systemPrompt);
        temperature = decimal(data, "temperature", temperature);
        draftGuest = guestAllowed;
        draftContext = shareContext;
        draftInventory = shareInventory;
        draftProvider = provider;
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
        if (tab == MODELS && manualModel && modelInput != null) manualModelDraft = modelInput.getValue();
        arrangeWidgets();
    }

    private void arrangeWidgets() {
        clearWidgets();
        structureInput = null; composer = null; promptInput = null; modelInput = null; temperatureInput = null;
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

        int tabWidth = Math.max(22, (bodyR - bodyL - 16) / 5);
        addButton(bodyL, top + 27, tabWidth, 18, tr("Chat", "Чат"), () -> changeTab(CHAT)).active = tab != CHAT;
        addButton(bodyL + tabWidth + 4, top + 27, tabWidth, 18, tr("AI settings", "Настройки ИИ"),
            () -> changeTab(SETTINGS)).active = tab != SETTINGS && tab != CREDENTIALS && tab != MODELS && tab != GEMINI_HELP;
        addButton(bodyL + 2 * (tabWidth + 4), top + 27, tabWidth, 18, tr("Context", "Контекст"),
            () -> changeTab(CONTEXT)).active = tab != CONTEXT;
        addButton(bodyL + 3 * (tabWidth + 4), top + 27, tabWidth, 18, tr("Structures", "Схемы"),
            () -> changeTab(STRUCTURES)).active = tab != STRUCTURES;

        addButton(bodyL + 4 * (tabWidth + 4), top + 27, tabWidth, 18, tr("Rika", "Рика"),
            () -> changeTab(EMOTIONS)).active = tab != EMOTIONS;

        if (tab == CHAT) buildChat();
        else if (tab == SETTINGS) buildSettings();
        else if (tab == CREDENTIALS) buildCredentials();
        else if (tab == MODELS) buildModels();
        else if (tab == GEMINI_HELP) buildGeminiHelp();
        else if (tab == STRUCTURES) buildStructures();
        else if (tab != EMOTIONS) buildContext();
        updateButtons();
    }

    private void changeTab(int which) {
        if (tab == CHAT && composer != null) draftMessage = composer.getValue();
        if (tab == SETTINGS) keepSettingsDraft();
        if (tab == MODELS && manualModel && modelInput != null) manualModelDraft = modelInput.getValue();
        tab = which;
        arrangeWidgets();
        if (which == CONTEXT) send("index", o -> {});
        if (which == STRUCTURES && blueprint == null) requestStructures(structurePage);
    }

    private void keepSettingsDraft() {
        if (temperatureInput == null || promptInput == null) return;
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
        addButton(bodyL, first, col, fieldHeight, providerLabel(draftProvider) + "  ›", this::cycleProvider)
            .active = profileEditable();
        String modelLabel = draftModel.isBlank() ? tr("Choose a model", "Выбрать модель") : draftModel + "  ›";
        addButton(bodyL, second, col, fieldHeight, modelLabel, () -> goAfterSettings(MODELS)).active = profileEditable();
        temperatureInput = edit(x2, second, col, fieldHeight, tr("Temperature", "Температура"), draftTemperature, 8, profileEditable());
        int promptY = second + fieldHeight + 13;
        int promptHeight = Math.max(13, footer - promptY - 5);
        promptInput = new MultiLineEditBox(font, bodyL, promptY, total, promptHeight,
            Component.literal(tr("System instructions…", "Инструкции для ИИ…")),
            Component.literal(tr("System prompt", "Системный промпт")));
        promptInput.setCharacterLimit(1024);
        promptInput.setValue(draftPrompt);
        if (profileEditable()) addRenderableWidget(promptInput);
        int third = Math.max(33, (total - 8) / 3);
        addButton(bodyL, footer, third, 19, tr("Save", "Сохранить"), this::saveSettings).active = profileEditable();
        addButton(bodyL + third + 4, footer, third, 19, tr("Test connection", "Проверить связь"),
            () -> send("test", o -> {})).active = profileEditable() && !model.isBlank()
                && provider.equals(draftProvider) && model.equals(draftModel);
        addButton(bodyL + 2 * (third + 4), footer, third, 19, tr("API key", "API-ключ"),
            () -> goAfterSettings(CREDENTIALS));
    }

    private void buildCredentials() {
        int total = bodyR - bodyL;
        int editY = bodyT + 42;
        if (localKeyAllowed()) {
            keyInput = new SecretBox(bodyL, editY, total, 20);
            keyInput.setMaxLength(2048);
            keyInput.active = !keyPending;
            addRenderableWidget(keyInput);
        }
        int footer = bodyB - 19;
        int b = Math.max(44, (total - 8) / 3);
        addButton(bodyL, footer, b, 19, tr("Back", "Назад"), () -> changeTab(SETTINGS));
        addButton(bodyL + b + 4, footer, b, 19, tr("Save key", "Сохранить ключ"), this::saveKey)
            .active = localKeyAllowed() && !keyPending;
        addButton(bodyL + 2 * (b + 4), footer, b, 19, tr("Remove key", "Удалить ключ"),
            () -> {
                if (keyInput != null) keyInput.setValue("");
                send("settings", data -> data.addProperty("clearKey", true));
            }).active = localKeyAllowed() && hasKey && !keyPending;
        if ("gemini".equals(provider) && profileEditable()) {
            int w = Math.min(122, Math.max(68, total / 3));
            addButton(bodyR - w, bodyT, w, 15, tr("Get Gemini key", "Где взять ключ?"), () -> changeTab(GEMINI_HELP));
        }
    }

    private void buildGeminiHelp() {
        int total = bodyR - bodyL;
        int half = (total - 5) / 2;
        addButton(bodyL, bodyB - 19, half, 19, tr("Back to key", "Назад к ключу"), () -> changeTab(CREDENTIALS));
        addButton(bodyR - half, bodyB - 19, half, 19, tr("Copy AI Studio link", "Скопировать ссылку"), () -> {
            Minecraft.getInstance().keyboardHandler.setClipboard(GEMINI_KEYS);
            toast(tr("AI Studio link copied. Open it in your browser.", "Ссылка AI Studio скопирована. Открой её в браузере."), false);
        });
    }

    private int modelsPerPage() { return Math.max(1, Math.min(12, (bodyB - bodyT - 61) / 17)); }

    private void buildModels() {
        int total = bodyR - bodyL;
        int third = Math.max(32, (total - 8) / 3);
        int footer = bodyB - 19;
        addButton(bodyL, footer, third, 19, tr("Back", "Назад"), () -> changeTab(SETTINGS));
        addButton(bodyL + third + 4, footer, third, 19, tr("Refresh models", "Обновить модели"), this::refreshModels)
            .active = profileEditable() && modelLoadTicks == 0;
        addButton(bodyL + 2 * (third + 4), footer, third, 19,
            manualModel ? tr("Use list", "К списку") : tr("Enter ID", "Ввести ID"), () -> {
                if (manualModel && modelInput != null) manualModelDraft = modelInput.getValue();
                else manualModelDraft = draftModel;
                manualModel = !manualModel;
                arrangeWidgets();
            }).active = profileEditable();
        if (manualModel) {
            int actionW = Math.min(90, total / 3);
            modelInput = edit(bodyL, bodyT + 27, total - actionW - 5, 19, tr("Exact model ID", "Точный ID модели"),
                manualModelDraft, 120, profileEditable());
            addButton(bodyR - actionW, bodyT + 27, actionW, 19, tr("Select", "Выбрать"),
                () -> selectModel(modelInput.getValue().trim())).active = profileEditable();
            return;
        }
        int pageSize = modelsPerPage();
        int pages = Math.max(1, (providerModels.size() + pageSize - 1) / pageSize);
        modelPage = clamp(modelPage, 0, pages - 1);
        int topRows = bodyT + 22;
        for (int i = 0; i < pageSize && modelPage * pageSize + i < providerModels.size(); i++) {
            ModelChoice model = providerModels.get(modelPage * pageSize + i);
            String caption = (model.id.equals(draftModel) ? "✓ " : "") + model.label;
            if (!model.label.equals(model.id)) caption += "  ·  " + model.id;
            addButton(bodyL, topRows + i * 17, total, 16, caption, () -> selectModel(model.id)).active = profileEditable();
        }
        int nav = footer - 17;
        int navW = Math.min(75, total / 4);
        addButton(bodyL, nav, navW, 15, "‹", () -> { modelPage--; arrangeWidgets(); }).active = modelPage > 0;
        addButton(bodyR - navW, nav, navW, 15, "›", () -> { modelPage++; arrangeWidgets(); }).active = modelPage + 1 < pages;
    }

    private void acceptModels(JsonObject data) {
        if (!provider.equals(str(data, "provider", provider))) return;
        modelLoadTicks = 0;
        modelStatus = str(data, "message", "");
        providerModels.clear();
        for (JsonElement item : list(data, "models")) {
            if (providerModels.size() >= 240) break;
            if (!item.isJsonObject()) continue;
            JsonObject candidate = item.getAsJsonObject();
            String id = str(candidate, "id", "").strip();
            if (!validModelId(id) || providerModels.stream().anyMatch(m -> m.id.equals(id))) continue;
            String label = limited(str(candidate, "label", id).strip(), 160);
            providerModels.add(new ModelChoice(id, label.isBlank() ? id : label));
        }
        if (tab == MODELS) {
            if (manualModel && modelInput != null) manualModelDraft = modelInput.getValue();
            arrangeWidgets();
        }
    }

    private boolean mayLoadModels() {
        return profileEditable() && (hasKey || "ollama".equals(provider) || "lmstudio".equals(provider));
    }

    private void refreshModels() {
        if (!profileEditable() || modelLoadTicks > 0) return;
        if (!mayLoadModels()) {
            modelStatus = tr("Save your API key first.", "Сначала сохрани API-ключ.");
            if (tab == MODELS) arrangeWidgets();
            return;
        }
        if (manualModel && modelInput != null) manualModelDraft = modelInput.getValue();
        modelLoadTicks = MODEL_LOAD_TIMEOUT;
        modelStatus = "";
        send("models", data -> {});
        if (tab == MODELS) arrangeWidgets();
    }

    private static boolean validModelId(String id) {
        return !id.isBlank() && id.length() <= 120 && id.chars().allMatch(c ->
            c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
            || c == '_' || c == '.' || c == ':' || c == '/' || c == '-' || c == '@' || c == '+');
    }

    private void selectModel(String id) {
        if (!profileEditable() || !validModelId(id)) {
            toast(tr("Enter a valid model ID.", "Введи точный ID модели."), true);
            return;
        }
        draftModel = id;
        afterSettingsTab = SETTINGS;
        if (!sendSettings()) afterSettingsTab = -1;
    }

    private boolean profileEditable() { return owner && canEdit && !borrowed; }

    private void goAfterSettings(int next) {
        if (!profileEditable()) { changeTab(next); return; }
        keepSettingsDraft();
        boolean changed = !provider.equals(draftProvider) || !model.equals(draftModel)
            || !systemPrompt.equals(draftPrompt) || !Double.toString(temperature).equals(draftTemperature);
        if (!changed) {
            changeTab(next);
            if (next == MODELS && providerModels.isEmpty() && mayLoadModels()) refreshModels();
            return;
        }
        afterSettingsTab = next;
        if (!sendSettings()) afterSettingsTab = -1;
    }

    private void requestStructures(int page) {
        if (structureInput != null) structureQuery = structureInput.getValue();
        pendingStructure = UUID.randomUUID().toString();
        structureWaitingTicks = 120;
        structureStatus = tr("Searching…", "Поиск…");
        send("structures", o -> {
            o.addProperty("page", page);
            o.addProperty("query", structureQuery);
            o.addProperty("request", pendingStructure);
        });
    }

    private void requestBlueprint(String id) {
        pendingStructure = UUID.randomUUID().toString();
        structureWaitingTicks = 120;
        structureStatus = tr("Opening blueprint…", "Загрузка схемы…");
        send("blueprint", o -> { o.addProperty("id", id); o.addProperty("request", pendingStructure); });
    }

    private void acceptStructure(String op, JsonObject data) {
        if (pendingStructure.isEmpty() || !pendingStructure.equals(str(data, "request", ""))) return;
        pendingStructure = "";
        structureWaitingTicks = 0;
        structureStatus = "";
        if ("structures".equals(op)) {
            structurePage = num(data, "page", 0);
            structurePages = Math.max(1, num(data, "pages", 1));
            structureIds.clear();
            for (var id : list(data, "ids")) {
                if (structureIds.size() >= 4) break;
                if (id.isJsonPrimitive() && id.getAsJsonPrimitive().isString()) structureIds.add(limited(id.getAsString(), 166));
            }
            if (structureIds.isEmpty()) structureStatus = bool(data, "loading", false)
                ? tr("Indexing structures. Search again in a moment.", "Схемы ещё индексируются. Повтори поиск чуть позже.")
                : tr("No matching blueprints.", "Подходящих схем нет.");
        } else {
            if (bool(data, "oversized", false)) {
                structureStatus = tr("This blueprint is too large for the tablet.", "Эта схема слишком большая для планшета.");
            } else if (bool(data, "missing", false)) {
                structureStatus = tr("The blueprint is no longer available.", "Схема больше недоступна.");
            } else {
                try {
                    blueprint = Blueprint.decode(data.getAsJsonObject("blueprint"));
                    structureItems = blueprint.palette().stream().map(this::structureItem).toList();
                    materials = new ArrayList<>(blueprint.materials().entrySet());
                    structureLayer = 0;
                    materialPage = 0;
                    showMaterials = false;
                } catch (RuntimeException unsupported) {
                    blueprint = null;
                    structureStatus = tr("Invalid blueprint data.", "Сервер прислал некорректную схему.");
                }
            }
        }
        if (tab == STRUCTURES) arrangeWidgets();
    }

    private ItemStack structureItem(String state) {
        ResourceLocation key = ResourceLocation.tryParse(Blueprint.blockId(state));
        return key == null ? ItemStack.EMPTY : BuiltInRegistries.BLOCK.getOptional(key)
            .map(block -> new ItemStack(block.asItem())).orElse(ItemStack.EMPTY);
    }

    private void buildStructures() {
        int span = bodyR - bodyL;
        if (blueprint == null) {
            int searchWidth = Math.min(86, span / 3);
            structureInput = edit(bodyL, bodyT, span - searchWidth - 4, 18,
                tr("Blueprint name or ID", "Название или ID схемы"), structureQuery, 166, true);
            structureInput.setHint(Component.literal(tr("e.g. blast_furnace", "например, blast_furnace")));
            final EditBox input = structureInput;
            input.setResponder(value -> structureQuery = value);
            addButton(bodyR - searchWidth, bodyT, searchWidth, 18, tr("Search", "Найти"), () -> requestStructures(0));
            for (int i = 0; i < structureIds.size(); i++) {
                String id = structureIds.get(i);
                addButton(bodyL, bodyT + 23 + i * 17, span, 16, shorten(id, span - 10), () -> requestBlueprint(id));
            }
            addButton(bodyL, bodyB - 18, 31, 18, "‹", () -> requestStructures(structurePage - 1)).active = structurePage > 0;
            addButton(bodyR - 31, bodyB - 18, 31, 18, "›", () -> requestStructures(structurePage + 1))
                .active = structurePage + 1 < structurePages;
            return;
        }
        int third = (span - 8) / 3;
        addButton(bodyL, bodyT, third, 18, tr("‹ List", "‹ Список"), () -> { blueprint = null; arrangeWidgets(); });
        addButton(bodyL + third + 4, bodyT, third, 18,
            showMaterials ? tr("Layers", "Слои") : tr("Materials", "Материалы"),
            () -> { showMaterials = !showMaterials; arrangeWidgets(); });
        addButton(bodyR - third, bodyT, third, 18, tr("Project", "Проекция"), () -> {
            BlueprintProjection.start(blueprint);
            onClose();
        });
        if (showMaterials) {
            int perPage = structureMaterialRows();
            addButton(bodyL, bodyB - 18, 31, 18, "‹", () -> { materialPage--; arrangeWidgets(); }).active = materialPage > 0;
            addButton(bodyR - 31, bodyB - 18, 31, 18, "›", () -> { materialPage++; arrangeWidgets(); })
                .active = (materialPage + 1) * perPage < materials.size();
        } else {
            addButton(bodyL, bodyB - 18, 31, 18, "−", () -> { structureLayer--; arrangeWidgets(); }).active = structureLayer > 0;
            addButton(bodyR - 31, bodyB - 18, 31, 18, "+", () -> { structureLayer++; arrangeWidgets(); })
                .active = structureLayer + 1 < blueprint.height();
        }
    }

    private int structureMaterialRows() { return Math.max(1,(bodyB - bodyT - 53) / 19); }

    private void structureFooter(GuiGraphics g, String label) {
        g.drawCenteredString(font, shorten(label, bodyR - bodyL - 68), (bodyL + bodyR) / 2, bodyB - 13, ACCENT);
    }

    private void renderStructures(GuiGraphics g, int mx, int my) {
        if (blueprint == null) {
            if (!structureStatus.isEmpty())
                g.drawString(font, shorten(structureStatus, bodyR - bodyL), bodyL,
                    Math.min(bodyB - 31, bodyT + 25 + 17 * structureIds.size()), MUTED, false);
            structureFooter(g, (structurePage + 1) + " / " + structurePages);
            return;
        }
        String dims = blueprint.width() + "×" + blueprint.height() + "×" + blueprint.depth();
        g.drawString(font, shorten(blueprint.id() + "   ·   " + dims, bodyR - bodyL), bodyL, bodyT + 22, TEXT, false);
        if (showMaterials) {
            int perPage = structureMaterialRows();
            int first = materialPage * perPage;
            for (int i = first; i < Math.min(first + perPage, materials.size()); i++) {
                var material = materials.get(i);
                int y = bodyT + 33 + (i-first)*19;
                ItemStack item = structureItem(material.getKey());
                if (!item.isEmpty()) g.renderItem(item, bodyL + 1, y);
                String name = item.isEmpty() ? material.getKey() : item.getHoverName().getString();
                g.drawString(font, shorten("×" + material.getValue() + "  " + name, bodyR - bodyL - 23),
                    bodyL + 21, y+4, TEXT, false);
                if (mx >= bodyL && mx < bodyR && my >= y && my < y + 17)
                    previewTooltip = new PreviewTooltip(ItemStack.EMPTY, Component.literal(material.getKey()));
            }
            structureFooter(g, (materialPage + 1) + " / " + Math.max(1, (materials.size()+perPage-1)/perPage));
            return;
        }
        structureFooter(g, tr("Layer ", "Слой ") + (structureLayer + 1) + " / " + blueprint.height()
            + tr(" · top view", " · вид сверху"));
        int yBase = bodyT + 33, innerH = Math.max(1, bodyB - 22 - yBase), innerW = bodyR - bodyL;
        float cell = Math.min(20f, Math.min((float)innerW / blueprint.width(), (float)innerH / blueprint.depth()));
        int xBase = bodyL + (int)(innerW-cell*blueprint.width())/2;
        int zBase = yBase + (int)(innerH-cell*blueprint.depth())/2;
        g.fill(xBase, zBase, xBase + (int)(cell*blueprint.width()), zBase + (int)(cell*blueprint.depth()), SLOT_BG);
        if (cell >= 4) {
            for (int i = 0; i <= blueprint.width(); i++) {
                int x = xBase + (int)(i*cell);
                g.fill(x,zBase,x+1,zBase+(int)(cell*blueprint.depth()),LINE);
            }
            for (int i = 0; i <= blueprint.depth(); i++) {
                int z = zBase + (int)(i*cell);
                g.fill(xBase,z,xBase+(int)(cell*blueprint.width()),z+1,LINE);
            }
        }
        for (var point : blueprint.cells()) {
            if (point.y() != structureLayer) continue;
            int x = xBase+(int)(point.x()*cell), z = zBase+(int)(point.z()*cell);
            int nextX = xBase+(int)((point.x()+1)*cell), nextZ = zBase+(int)((point.z()+1)*cell);
            boolean hovered = mx>=x && mx<nextX && my>=z && my<nextZ;
            ItemStack item = structureItems.get(point.state());
            int color = cell >= 8 ? CARD : 0xff507b89 + (point.state()*0x00132331 & 0x007f7f7f);
            g.fill(x,z,nextX,nextZ,hovered ? ACCENT : color);
            if (cell >= 8 && !item.isEmpty()) {
                float scale = Math.min(1f, (cell-2f)/16f);
                g.pose().pushPose();
                g.pose().translate(x + (cell-16*scale)/2, z + (cell-16*scale)/2, 0);
                g.pose().scale(scale,scale,1f);
                g.renderItem(item,0,0);
                g.pose().popPose();
            } else if (cell >= 12 && item.isEmpty()) g.drawString(font,"?",x+4,z+2,TEXT,false);
            if (hovered) previewTooltip = new PreviewTooltip(ItemStack.EMPTY, Component.literal(
                "X" + point.x() + " Y" + point.y() + " Z" + point.z() + "  "
                    + shorten(blueprint.palette().get(point.state()), Math.max(40,width-75))));
        }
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
            () -> { draftGuest = !draftGuest; savePrivacy(); arrangeWidgets(); }).active = personal == null && profileEditable();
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
        draftModel = "";
        arrangeWidgets();
    }

    private static int providerIndex(String name) {
        for (int i = 0; i < PROVIDERS.length; i++) if (PROVIDERS[i].equals(name)) return i;
        return 0;
    }

    private static String providerLabel(String value) { return PROVIDER_LABELS[providerIndex(value)]; }

    private void saveSettings() { sendSettings(); }

    private boolean sendSettings() {
        keepSettingsDraft();
        double next = temperature;
        if (profileEditable()) {
            try {
                next = Double.parseDouble(draftTemperature.replace(',', '.'));
                if (!Double.isFinite(next) || next < 0 || next > 1) throw new NumberFormatException();
            } catch (NumberFormatException bad) {
                toast(tr("Temperature must be 0–1.", "Температура должна быть от 0 до 1."), true);
                return false;
            }
        }
        double amount = next;
        send("settings", data -> {
            if (profileEditable()) {
                data.addProperty("provider", draftProvider);
                data.addProperty("model", draftModel.trim());
                data.addProperty("temperature", amount);
                data.addProperty("systemPrompt", draftPrompt);
                data.addProperty("guestAllowed", draftGuest);
            }
            data.addProperty("shareContext", draftContext);
            data.addProperty("shareInventory", draftInventory);
        });
        return true;
    }

    private void savePrivacy() {
        send("settings", data -> {
            if (profileEditable()) data.addProperty("guestAllowed", draftGuest);
            data.addProperty("shareContext", draftContext);
            data.addProperty("shareInventory", draftInventory);
        });
    }

    private boolean localKeyAllowed() {
        return profileEditable() && canSaveKey && (personal != null || Minecraft.getInstance().getSingleplayerServer() != null);
    }

    private void saveKey() {
        if (keyInput == null || keyPending || !localKeyAllowed()) return;
        String value = keyInput.getValue().trim();
        keyInput.setValue("");
        if (value.isEmpty() || value.length() > 2048 || value.chars().anyMatch(c -> c < 33 || c > 126)) {
            toast(tr("Enter a valid API key.", "Введи действующий API-ключ."), true);
            return;
        }
        if (personal != null) {
            if (personalModels != null) {
                personalModels.cancel(true);
                personalModels = null;
            }
            cancelPersonalChat();
            keyPending = true;
            arrangeWidgets();
            personal.putKey(value).whenComplete((data, failure) -> runPersonal(() -> {
                if (failure == null) onPacket("settings", data);
                else failPersonal(failure);
            }));
            return;
        }
        try {
            AdvisorRuntime.stageLocalKey(UUID.fromString(session), value);
            keyPending = true;
            send("settings", data -> data.addProperty("applyStagedKey", true));
            arrangeWidgets();
        } catch (RuntimeException refused) {
            keyPending = false;
            toast(tr("The local key could not be stored.", "Не удалось сохранить локальный ключ."), true);
        }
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
        if (personal == null) sender.accept(json.toString());
        else sendPersonal(op, json);
    }


    private void startPersonal() {
        canUse = false;
        personal.loadSettings().whenComplete((data, failure) -> runPersonal(() -> {
            if (failure != null) {
                canUse = true; // Local lookup commands are still available.
                toast(personalMessage(failure), true);
                arrangeWidgets();
                return;
            }
            applySettings(data);
            arrangeWidgets();
            askForHistory(0);
        }));
    }

    private void runPersonal(Runnable work) {
        Minecraft.getInstance().execute(() -> {
            if (!released && Minecraft.getInstance().screen == this) work.run();
        });
    }

    private void personalPacket(String op, JsonObject data) {
        switch (op) {
            case "personalContext" -> acceptPersonalContext(data);
            case "index", "revoked", "structures", "blueprint", "fanNotice" -> onPacket(op, data);
            case "result" -> {
                if (personalLookupTicks > 0) {
                    personalLookupTicks = 0;
                    onPacket(op, data);
                }
            }
            case "error" -> {
                if (personalContextTicks > 0 || personalLookupTicks > 0) {
                    cancelPersonalChat();
                    onPacket(op, data);
                }
            }
            default -> { }
        }
    }

    private void sendPersonal(String op, JsonObject data) {
        switch (op) {
            case "close", "index", "rescan", "structures", "blueprint", "fanCosmetic" -> sender.accept(data.toString());
            case "cancel" -> {
                cancelPersonalChat();
                onPacket("status", new JsonObject());
            }
            case "settings" -> {
                if (keyPending) return;
                if (generating && (bool(data, "clearKey", false)
                        || !provider.equals(str(data, "provider", provider))
                        || !model.equals(str(data, "model", model)))) {
                    cancelPersonalChat();
                    updateButtons();
                }
                if (personalModels != null && (bool(data, "clearKey", false)
                        || !provider.equals(str(data, "provider", provider)))) {
                    personalModels.cancel(true);
                    personalModels = null;
                    modelLoadTicks = 0;
                }
                personal.changeSettings(data).whenComplete((settings, failure) -> runPersonal(() -> {
                    if (failure == null) onPacket("settings", settings);
                    else failPersonal(failure);
                }));
            }
            case "models" -> fetchPersonalModels();
            case "history" -> personal.historyPage(num(data, "page", 0)).whenComplete((page, failure) ->
                runPersonal(() -> {
                    if (failure == null) onPacket("history", page);
                    else toast(personalMessage(failure), true);
                }));
            case "test" -> {
                if (generating) return;
                generating = true;
                updateButtons();
                var pending = personal.test();
                personalChat = pending;
                pending.whenComplete((unused, fail) -> runPersonal(() -> {
                    if (personalChat != pending) return;
                    personalChat = null;
                    generating = false;
                    if (fail == null) toast(tr("Connection works.", "Соединение работает."), false);
                    else toast(personalMessage(fail), true);
                    updateButtons();
                }));
            }
            case "chat" -> sendPersonalChat(data);
            default -> { }
        }
    }

    private void sendPersonalChat(JsonObject data) {
        String text = str(data, "text", "");
        boolean lookup = text.equals("/mods") || text.startsWith("/mods ") || text.startsWith("/recipe ");
        var prepare = lookup ? personal.prepareLookup(text) : personal.prepareQuestion(text);
        personalChat = prepare;
        prepare.whenComplete((question, failure) -> runPersonal(() -> {
            if (personalChat != prepare) return;
            personalChat = null;
            if (failure != null) { failPersonal(failure); return; }
            data.addProperty("text", question);
            if (lookup) {
                personalLookupTicks = 200;
                sender.accept(data.toString());
                return;
            }
            personalQuestion = question;
            personalRequestId = str(data, "requestId", "");
            personalContextTicks = 200;
            data.addProperty("op", "personalContext");
            data.addProperty("shareContext", shareContext);
            data.addProperty("shareInventory", shareContext && shareInventory);
            sender.accept(data.toString());
        }));
    }

    private void acceptPersonalContext(JsonObject data) {
        if (personalContextTicks <= 0 || personalRequestId.isEmpty()
                || !personalRequestId.equals(str(data, "requestId", ""))) return;
        String question = personalQuestion;
        personalRequestId = personalQuestion = "";
        personalContextTicks = 0;
        JsonArray cards = list(data, "recipes");
        var call = personal.ask(question, limited(str(data, "context", ""), 12000));
        personalChat = call;
        call.whenComplete((answer, failure) -> runPersonal(() -> {
            if (personalChat != call) return;
            personalChat = null;
            if (failure != null) { failPersonal(failure); return; }
            FanDialogue.Turn turn = FanDialogue.parse(answer);
            JsonArray selected = FanDialogue.selectCards(cards, turn, question);
            JsonArray known = list(data, "structures");
            JsonArray structures = new JsonArray();
            List<String> candidates = new ArrayList<>();
            for (JsonElement id : known) if(id.isJsonPrimitive() && id.getAsJsonPrimitive().isString() && candidates.size()<10)
                candidates.add(id.getAsString());
            FanDialogue.selectStructures(turn,candidates).forEach(structures::add);
            JsonObject result = new JsonObject();
            result.addProperty("text", turn.text().isBlank() ? "…" : turn.text());
            result.add("recipes", selected);
            result.add("structures", structures);
            result.addProperty("mood",turn.mood().key());
            if(turn.relationship()!=null)result.addProperty("relationship",turn.relationship().key());
            onPacket("result", result);
            personal.remember(question, turn.text(), selected, structures, turn.mood().key(),turn.relationship());
            boolean cosmetic = turn.action()!=null && java.util.Set.of("title","scene").contains(turn.action().kind());
            send("fanCosmetic", o -> {
                o.addProperty("mood",turn.mood().key());
                if(cosmetic)o.add("action",turn.action().wire());
                if(!turn.music().isEmpty())o.addProperty("music",turn.music());
            });
        }));
    }

    private void cancelPersonalChat() {
        var request = personalChat;
        personalChat = null;
        personalRequestId = personalQuestion = "";
        personalContextTicks = personalLookupTicks = 0;
        generating = false;
        if (request != null) request.cancel(true);
    }

    private void fetchPersonalModels() {
        if (personalModels != null) return;
        String selectedProvider = provider;
        var request = personal.models();
        personalModels = request;
        request.whenComplete((entries, failure) -> runPersonal(() -> {
            if (personalModels != request) return;
            personalModels = null;
            JsonObject data = new JsonObject();
            data.addProperty("provider", selectedProvider);
            JsonArray rows = new JsonArray();
            if (failure == null) for (AiClient.Model entry : entries) {
                JsonObject row = new JsonObject();
                row.addProperty("id", entry.id());
                row.addProperty("label", entry.label());
                rows.add(row);
            }
            data.add("models", rows);
            data.addProperty("message", failure != null ? personalMessage(failure)
                : rows.size() == 0 ? tr("No compatible models returned.", "Нет подходящих моделей.")
                : tr("Select a model below.", "Выбери модель из списка."));
            acceptModels(data);
        }));
    }

    private void failPersonal(Throwable failure) {
        JsonObject result = new JsonObject();
        result.addProperty("message", personalMessage(failure));
        onPacket("error", result);
    }

    private String personalMessage(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        String code = cause instanceof AiClient.Failure error ? error.code() : "";
        return switch (code) {
            case "MODEL_REQUIRED" -> tr("Select an AI model first.", "Сначала выбери модель ИИ.");
            case "NO_KEY" -> tr("Save this provider's API key first.", "Сохрани API-ключ провайдера.");
            case "AUTH" -> tr("API key or access denied.", "Провайдер отклонил ключ или доступ.");
            case "RATE_LIMIT" -> tr("Provider rate limit or quota reached.", "Проверь квоту или повтори позже.");
            case "NETWORK" -> tr("Could not reach the provider.", "Нет связи с провайдером.");
            case "TIMEOUT" -> tr("The provider timed out.", "Провайдер не ответил вовремя.");
            case "MODEL_OR_ENDPOINT" -> tr("This model or operation is unavailable.", "Модель или операция недоступна.");
            case "LOCAL_STORAGE" -> tr("Could not open this computer's profile.", "Не удалось открыть локальный профиль.");
            case "BAD_CONFIGURATION" -> tr("Check the model ID and settings.", "Проверь ID модели и настройки.");
            case "CONTEXT_LIMIT" -> tr("The question and context are too long.", "Вопрос и контекст слишком длинные.");
            default -> tr("The provider request failed.", "Запрос к провайдеру не выполнен.");
        };
    }

    private void closePersonal() {
        if (personal == null) return;
        cancelPersonalChat();
        var request = personalModels;
        personalModels = null;
        if (request != null) request.cancel(true);
        personal.close();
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
            Component header = Component.literal(user ? tr("YOU", "ТЫ") : tr("RIKA", "РИКА"))
                .withStyle(ChatFormatting.BOLD);
            rows.add(new DrawRow(y, header.getVisualOrderText(), user ? ACCENT : 0xffb5c9ff, null));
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
                    rows.add(new DrawRow(y, piece, TEXT, null));
                    y += ROW;
                }
            }
            for (Recipe recipe : entry.recipes) {
                Card card = makeCard(recipe);
                rows.add(new DrawRow(y, null, 0, card));
                y += card.height() + 5;
            }
            for (String id : entry.structures) {
                rows.add(new DrawRow(y,null,0,null,id));
                y += 27;
            }
            y += 9;
        }
        contentHeight = y;
        scroll = toBottom ? maxScroll() : clamp(scroll, 0, maxScroll());
    }

    private static Card makeCard(Recipe recipe) {
        RecipePreview view = RecipePreview.from(recipe.type, recipe.name, recipe.ingredients);
        List<CardSlot> slots = view.slots().stream().map(slot -> new CardSlot(
            slot.options().stream().map(o -> itemStack(o.itemId(), o.count()))
                .filter(stack -> !stack.isEmpty()).toList(), slot.unknown() || !slot.options().isEmpty())).toList();
        return new Card(view, recipe.type, slots, itemStack(recipe.outputId, view.count()));
    }

    private static ItemStack itemStack(String key, int count) {
        ResourceLocation id = ResourceLocation.tryParse(key);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        return item == null ? ItemStack.EMPTY : new ItemStack(item, count);
    }

    private String recipeCaption(Card card) {
        return switch (card.preview.kind()) {
            case GRID -> tr("Crafting", "Верстак") + " · " + card.preview.columns() + "×" + card.preview.rows();
            case SHAPELESS -> tr("Shapeless crafting", "Крафт без формы");
            case FURNACE -> tr("Furnace", "Печь");
            case BLASTING -> tr("Blast furnace", "Плавильная печь");
            case SMOKING -> tr("Smoker", "Коптильня");
            case CAMPFIRE -> tr("Campfire", "Костёр");
            case STONECUTTING -> tr("Stonecutter", "Камнерез");
            case SMITHING -> tr("Smithing table", "Кузнечный стол");
            case STATION -> tr("Inputs · ", "Ингредиенты · ") + card.type;
        };
    }

    private void drawRecipeCard(GuiGraphics g, Card card, int x, int y, int w, int mouseX, int mouseY) {
        g.fill(x, y, x + w, y + card.height(), CARD);
        g.fill(x, y, x + 2, y + card.height(), ACCENT);
        String title = card.output.isEmpty() ? (card.preview.title().startsWith("[")
            ? tr("Dynamic or unknown result", "Результат не определён") : card.preview.title())
            : card.output.getHoverName().getString();
        g.drawString(font, shorten(title, w - 16), x + 8, y + 6, TEXT, false);
        g.drawString(font, shorten(recipeCaption(card), w - 16), x + 8, y + 17, MUTED, false);

        int cols = card.preview.columns(), lines = card.preview.rows(), grid = cols * INGREDIENT_SLOT;
        int left = x + Math.max(6, (w - grid - 52) / 2);
        int startY = y + 31, axis = startY + lines * INGREDIENT_SLOT / 2;
        long cycle = System.nanoTime() / 1_500_000_000L;
        for (int i = 0; i < card.slots.size(); i++) {
            CardSlot slot = card.slots.get(i);
            ItemStack stack = slot.options.isEmpty() ? ItemStack.EMPTY
                : slot.options.get(Math.floorMod(cycle, slot.options.size()));
            drawRecipeSlot(g, stack, slot.unknown, slot.options.size() > 1, left + i % cols * INGREDIENT_SLOT,
                startY + i / cols * INGREDIENT_SLOT, mouseX, mouseY, false);
        }
        if (card.slots.isEmpty()) {
            drawRecipeSlot(g, ItemStack.EMPTY, true, false, left, startY, mouseX, mouseY, false);
        }
        int arrow = left + grid + 7;
        g.fill(arrow, axis - 1, arrow + 13, axis + 1, ACCENT);
        for (int i = 0; i < 5; i++) {
            g.fill(arrow + 9 + i, axis - 5 + i, arrow + 10 + i, axis + 5 - i, ACCENT);
        }
        drawRecipeSlot(g, card.output, true, false, arrow + 20, axis - 9, mouseX, mouseY, true);
    }

    private void drawRecipeSlot(GuiGraphics g, ItemStack stack, boolean unknown, boolean multiple,
                                int x, int y, int mouseX, int mouseY, boolean output) {
        g.fill(x, y, x + 18, y + 18, output ? ACCENT : SLOT_EDGE);
        g.fill(x + 1, y + 1, x + 17, y + 17, SLOT_BG);
        if (!stack.isEmpty()) {
            g.renderItem(stack, x + 1, y + 1);
            g.renderItemDecorations(font, stack, x + 1, y + 1);
        } else if (unknown) {
            g.drawString(font, "?", x + 6, y + 5, MUTED, false);
        }
        if (multiple) g.fill(x + 2, y + 14, x + 5, y + 16, ACCENT);
        if (mouseX >= x && mouseX < x + 18 && mouseY >= y && mouseY < y + 18
                && mouseY >= chatTop && mouseY < chatBottom) {
            if (!stack.isEmpty()) previewTooltip = new PreviewTooltip(stack, null);
            else if (unknown) previewTooltip = new PreviewTooltip(ItemStack.EMPTY, Component.literal(
                output ? tr("Output unavailable", "Результат недоступен")
                    : tr("Ingredient unavailable", "Ингредиент недоступен")));
        }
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
        previewTooltip = null;
        g.fill(0, 0, width, height, 0xc4081019);
        g.fill(left - 2, top - 2, right + 2, bottom + 2, 0xff091422);
        g.fill(left, top, right, bottom, FRAME);
        g.fill(left + 2, top + 2, right - 2, bottom - 2, PANEL);
        g.fill(left + 2, top + 2, right - 2, top + 4, ACCENT);
        g.drawString(font, "RIKA   /   FAN EDITION", bodyL, top + 11, TEXT, false);
        g.fill(bodyL, top + 47, bodyR, top + 48, LINE);
        if (revoked.isEmpty()) {
            if (tab == CHAT) renderChat(g, mouseX, mouseY);
            else if (tab == SETTINGS) renderSettings(g);
            else if (tab == CREDENTIALS) renderCredentials(g);
            else if (tab == MODELS) renderModels(g);
            else if (tab == GEMINI_HELP) renderGeminiHelp(g);
            else if (tab == STRUCTURES) renderStructures(g, mouseX, mouseY);
            else if (tab == EMOTIONS) FanEmotionChart.draw(g,font,bodyL,bodyT,bodyR,bodyB,mouseX,mouseY,emotions);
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
        String status = !notice.isBlank() ? notice : (borrowed ? tr("LAN · host profile, read-only", "СЕТЬ · профиль хоста, только чтение")
            : owner ? tr("OWNER MODE", "РЕЖИМ ВЛАДЕЛЬЦА")
            : tr("GUEST MODE · owner's provider", "ГОСТЕВОЙ РЕЖИМ · провайдер владельца"));
        g.drawString(font, shorten(status, Math.max(0, bodyR - bodyL)), bodyL, bottom - 14, toastError ? ALERT : MUTED, false);
        super.render(g, mouseX, mouseY, tick);
        if (fanOverlayTicks > 0 && fanOverlay != null) {
            String line = shorten(fanOverlay.text(),bodyR-bodyL-18);
            int color = switch(fanOverlay.value()) {
                case "scold" -> 0xffff7c82; case "victory" -> 0xffffce73;
                case "quiet" -> 0xffbcc8d2; case "glitch" -> 0xffbd92ff; default -> ACCENT;
            };
            int middle=(bodyL+bodyR)/2, size=font.width(line)/2 + 7;
            g.fill(middle-size,top+5,middle+size,top+24,0xf02a172f);
            g.drawCenteredString(font,line,middle,top+10,color);
        }
        if (fanFakeTicks > 0) {
            boolean reveal=fanFakeTicks<=32;
            int center=width/2, baseline=height/2;
            g.fill(0,0,width,height,0xf60a0610);
            g.drawCenteredString(font,Component.translatable(reveal?"fan.ai_advisor_tablet.fake.reveal":"fan.ai_advisor_tablet.fake.start"),
                center,baseline-20,reveal?ACCENT:0xffff7b82);
            if(!reveal){
                int half=Math.min(85,width/3);
                g.fill(center-half,baseline,center+half,baseline+4,0xff473147);
                g.fill(center-half,baseline,center-half+(92-fanFakeTicks)*half*2/60,baseline+4,0xffdf4969);
            }
            return;
        }
        if (tab==CHAT && revoked.isEmpty())FanPortrait.render(g,bodyR,chatTop,chatBottom);
        if (previewTooltip != null) {
            if (!previewTooltip.stack.isEmpty()) g.renderTooltip(font, previewTooltip.stack, mouseX, mouseY);
            else g.renderTooltip(font, previewTooltip.message, mouseX, mouseY);
        }
    }

    private void renderChat(GuiGraphics g, int mouseX, int mouseY) {
        String header = generating
            ? tr("Rika is typing", "Рика печатает") + ".".repeat(1 + (int)(System.currentTimeMillis() / 350 % 3))
            : Component.translatable("fan.ai_advisor_tablet.mood."+fanMood.key()).getString();
        g.drawString(font, shorten(header, Math.max(20, bodyR - bodyL - 98)), bodyL, bodyT + 4,
            generating ? ACCENT : MUTED, false);
        if (chatBottom <= chatTop) return;
        g.fill(bodyL, chatTop, bodyR, chatBottom, SURFACE);
        g.enableScissor(bodyL, chatTop, bodyR, chatBottom);
        if (rows.isEmpty()) {
            String intro = canUse
                ? tr("Talk to Rika. She might even ask you to build something.", "Поговори с Рикой. Может, она сама попросит тебя что-нибудь построить.")
                : tr("This profile does not allow guest requests.", "Этот профиль не разрешает гостевые запросы.");
            for (int i = 0; i < Math.min(2, font.split(Component.literal(intro), bodyR - bodyL - 16).size()); i++) {
                g.drawString(font, font.split(Component.literal(intro), bodyR - bodyL - 16).get(i),
                    bodyL + 7, chatTop + 7 + i * ROW, MUTED, false);
            }
        }
        for (DrawRow row : rows) {
            int y = chatTop + 5 + row.y - scroll;
            if (y >= chatBottom) break;
            if (row.card != null) {
                if (y + row.card.height() > chatTop)
                    drawRecipeCard(g, row.card, bodyL + 4, y, bodyR - bodyL - 10, mouseX, mouseY);
            } else if (!row.blueprintId.isEmpty()) {
                if (y + 22 > chatTop) {
                    boolean hover = mouseX >= bodyL + 4 && mouseX < bodyR - 6 && mouseY >= y && mouseY < y + 22;
                    g.fill(bodyL+4,y,bodyR-6,y+22,hover ? 0xff493156 : CARD);
                    g.fill(bodyL+4,y,bodyL+6,y+22,ACCENT);
                    g.drawString(font,shorten(tr("Blueprint: ", "Схема: ") + row.blueprintId + "  ›",bodyR-bodyL-29),
                        bodyL+12,y+7,ACCENT,false);
                }
            } else if (y + ROW > chatTop) {
                g.drawString(font, row.content, bodyL + 7, y, row.color, false);
            }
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
        String connection = "ollama".equals(draftProvider) || "lmstudio".equals(draftProvider)
            ? tr("Local API · automatic", "Локальный API · автоматически")
            : tr("Official API · automatic", "Официальный API · автоматически");
        g.drawString(font, shorten(connection, col), bodyL + col + 5, first + 3, ACCENT, false);
        g.drawString(font, tr("Model", "Модель"), bodyL, second - 10, MUTED, false);
        g.drawString(font, tr("Temperature", "Температура"), bodyL + col + 5, second - 10, MUTED, false);
        g.drawString(font, profileEditable() ? tr("System prompt", "Системный промпт")
            : borrowed ? tr("Managed by the LAN host", "Настраивает хост мира") : tr("Owner-managed profile", "Профиль настраивает владелец"),
            bodyL, second + fieldH + 3, MUTED, false);
    }

    private void renderCredentials(GuiGraphics g) {
        int total = bodyR - bodyL;
        int labelWidth = "gemini".equals(provider) && profileEditable() ? total - Math.min(122, Math.max(68, total / 3)) - 6 : total;
        String status = hasKey ? tr("API KEY CONFIGURED", "API-КЛЮЧ НАСТРОЕН") : tr("NO API KEY", "КЛЮЧ НЕ ЗАДАН");
        g.drawString(font, shorten(status, labelWidth), bodyL, bodyT + 3, hasKey ? ACCENT : MUTED, false);
        String description;
        if (borrowed) description = tr("This LAN tablet uses the host's key. The key is not shared with guests.",
            "Планшет использует ключ хоста мира. Сам ключ гостям не передаётся.");
        else if (!owner) description = tr("Only the tablet owner can edit the key.", "Ключ меняет только владелец профиля.");
        else if (personal != null) description = tr("Keys and history stay here. Your question goes to the host for recipe search.",
            "Ключ и история хранятся у тебя. Вопрос отправляется хосту для поиска рецептов.");
        else if (localKeyAllowed()) description = tr("Paste your provider's API key. It stays on this computer.",
            "Вставь API-ключ провайдера. Ключ остаётся на этом компьютере.");
        else description = tr("On dedicated servers, the administrator manages keys. No key is sent from this screen.",
            "На выделенном сервере ключи настраивает администратор. Экран не отправляет ключ.");
        drawWrapped(g, description, bodyT + 18, localKeyAllowed() ? bodyT + 41 : bodyB - 22);
        if (localKeyAllowed() && bodyB - bodyT >= 105) {
            String next = tr("Save the key, then choose a model from the loaded list.", "Сохрани ключ, затем выбери модель из списка.");
            g.drawString(font, shorten(next, total), bodyL, bodyT + 67, MUTED, false);
        }
    }

    private void renderModels(GuiGraphics g) {
        int total = bodyR - bodyL;
        String title = providerLabel(provider) + "  /  " + tr("Models", "Модели");
        g.drawString(font, shorten(title, total), bodyL, bodyT + 1, ACCENT, false);
        if (manualModel) {
            g.drawString(font, shorten(tr("Exact API model ID", "Точный ID модели из API"), total), bodyL, bodyT + 16, MUTED, false);
            return;
        }
        String help = modelLoadTicks > 0 ? tr("Loading available models…", "Загружаю доступные модели…")
            : !modelStatus.isBlank() ? modelStatus
            : !providerModels.isEmpty() ? tr("Click a model to select it.", "Нажми на модель, чтобы выбрать её.")
            : mayLoadModels() ? tr("Refresh or enter an exact ID.", "Обнови список или введи ID.")
            : tr("Save your API key first.", "Сначала сохрани API-ключ.");
        g.drawString(font, shorten(help, total), bodyL, bodyT + 12, MUTED, false);
        int pages = Math.max(1, (providerModels.size() + modelsPerPage() - 1) / modelsPerPage());
        String page = (modelPage + 1) + " / " + pages;
        g.drawString(font, page, bodyL + (total - font.width(page)) / 2, bodyB - 32, MUTED, false);
    }

    private void renderGeminiHelp(GuiGraphics g) {
        String title = tr("Get a Gemini API key", "Как получить ключ Gemini");
        g.drawString(font, shorten(title, bodyR - bodyL), bodyL, bodyT + 2, ACCENT, false);
        String overview = tr("Open Google AI Studio and choose Create API key. Copy it, then paste it here.",
            "В Google AI Studio нажми Create API key, скопируй ключ и вставь его в планшет.")
            + "\n" + tr("Free-tier access depends on model and quota.", "Бесплатный доступ зависит от модели и квоты.");
        drawWrapped(g, overview, bodyT + 16, bodyB - 22);
    }

    private void drawWrapped(GuiGraphics g, String value, int first, int limit) {
        int y = first;
        for (FormattedCharSequence row : font.split(Component.literal(value), Math.max(35, bodyR - bodyL))) {
            if (y > limit) break;
            g.drawString(font, row, bodyL, y, MUTED, false);
            y += ROW;
        }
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
            String help = tr("World context: nearby players, mobs and food in hand.",
                "Контекст мира: игроки, мобы рядом и еда в руке.");
            g.drawString(font, shorten(help, total), bodyL, y + cardHeight + 21, MUTED, false);
        }
    }

    @Override public void tick() {
        super.tick();
        if (fanOverlayTicks > 0) --fanOverlayTicks;
        if (fanFakeTicks > 0) --fanFakeTicks;
        if (structureWaitingTicks > 0 && --structureWaitingTicks == 0) {
            pendingStructure = "";
            structureStatus = tr("The server did not return a blueprint response.", "Сервер не ответил на запрос схемы.");
        }
        if (!released && personal != null
                && ((personalContextTicks > 0 && --personalContextTicks == 0)
                    || (personalLookupTicks > 0 && --personalLookupTicks == 0))) {
            cancelPersonalChat();
            toast(tr("The world host did not return context.", "Хост мира не вернул контекст."), true);
            updateButtons();
        }
        if (!released && canUse) itemHints.tick();
        if (modelLoadTicks > 0 && --modelLoadTicks == 0 && !released) {
            modelStatus = tr("Model list not received. Try refreshing or enter an ID.", "Список не получен. Обнови его или введи ID.");
            if (tab == MODELS) arrangeWidgets();
        }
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

    @Override public boolean mouseClicked(double x,double y,int button) {
        if(fanFakeTicks>0)return true;
        if (button == 0 && tab == CHAT && x >= bodyL+4 && x < bodyR-6 && y >= chatTop && y < chatBottom) {
            for (DrawRow row : rows) {
                int y0 = chatTop + 5 + row.y - scroll;
                if (!row.blueprintId.isEmpty() && y >= y0 && y < y0 + 22) {
                    changeTab(STRUCTURES);
                    blueprint = null;
                    requestBlueprint(row.blueprintId);
                    arrangeWidgets();
                    return true;
                }
            }
        }
        return super.mouseClicked(x,y,button);
    }

    private void acceptFanNotice(JsonObject data) {
        if(data.has("fanMusic"))FanSoundtrack.request(str(data,"fanMusic",""));
        if(bool(data,"fanFake",false))fanFakeTicks=92;
        FanDialogue.Action overlay=FanDialogue.action(data.get("fanOverlay"));
        String scene=str(data,"fanScene","");
        String style=FanPrankPulse.style(scene);
        String event=str(data,"fanEvent","");
        if(overlay==null && !style.isEmpty())
            overlay=new FanDialogue.Action("title",style,
                Component.translatable("fan.ai_advisor_tablet.scene."+scene).getString(),0);
        style=FanPrankPulse.worldFeedbackStyle(event);
        if(overlay==null && !style.isEmpty())
            overlay=new FanDialogue.Action("title",style,
                Component.translatable("fan.ai_advisor_tablet.event."+event).getString(),0);
        if(overlay!=null && overlay.kind().equals("title") && !overlay.text().isBlank()){
            fanOverlay=overlay;
            fanOverlayTicks=65;
        }
    }

    private boolean scrollChat(double delta) {
        int movement = (int) Math.round(delta * 28);
        scroll = clamp(scroll - movement, 0, maxScroll());
        return true;
    }

    @Override public boolean keyPressed(int key, int scan, int mods) {
        if(fanFakeTicks>0){if(key==GLFW.GLFW_KEY_ESCAPE)fanFakeTicks=0;return true;}
        if (tab == STRUCTURES && structureInput != null && structureInput.isFocused()
                && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)) {
            requestStructures(0);
            return true;
        }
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
        closePersonal();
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

    private record ModelChoice(String id, String label) {}
    private record Entry(String role, String text, List<Recipe> recipes, List<String> structures) {
        Entry(String role,String text,List<Recipe> recipes) { this(role,text,recipes,List.of()); }
    }
    private record Recipe(String id, String type, String outputId, String name, List<String> ingredients) {}
    private record DrawRow(int y, FormattedCharSequence content, int color, Card card, String blueprintId) {
        DrawRow(int y,FormattedCharSequence content,int color,Card card) { this(y,content,color,card,""); }
    }
    private record CardSlot(List<ItemStack> options, boolean unknown) {}
    private record Card(RecipePreview preview, String type, List<CardSlot> slots, ItemStack output) {
        int height() { return 37 + preview.rows() * INGREDIENT_SLOT; }
    }
    private record PreviewTooltip(ItemStack stack, Component message) {}
}
