package dev.aiadvisor.tablet.fan;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class FanRecipeCardsTest {
    private static final JsonArray CATALOG = JsonParser.parseString("""
        [{"id":"minecraft:torch","outputId":"minecraft:torch","outputName":"Torch"},
         {"id":"minecraft:bread","outputId":"minecraft:bread","outputName":"Bread"},
         {"id":"minecraft:cookie","outputId":"minecraft:cookie","outputName":"Cookie"},
         {"id":"mod:press_from_iron","outputId":"mod:press","outputName":"Mechanical Press"}]
        """).getAsJsonArray();
    private static final String ALL_STARTERS =
        "\n[[FAN]]{\"recipes\":[\"minecraft:bread\",\"minecraft:torch\"]}";

    private static List<String> cards(String player, String reply) {
        return StreamSupport.stream(FanDialogue.selectCards(CATALOG, FanDialogue.parse(reply), player).spliterator(), false)
            .map(card -> card.getAsJsonObject().get("id").getAsString()).toList();
    }

    @Test void mereMentionsNeverAttachCardsEvenWhenTheModelSelectsThem() {
        assertEquals(List.of(), cards("Ты любишь хлеб?", "Обожаю хлеб!" + ALL_STARTERS));
        assertEquals(List.of(), cards("У меня в руке факел.", "Факелы красивые." + ALL_STARTERS));
        assertEquals(List.of(), cards("Я скрафтил факел.", "Хорошо, что ты его скрафтил." + ALL_STARTERS));
        assertEquals(List.of(), cards("Рецепт хлеба простой.", "Ага!" + ALL_STARTERS));
        assertEquals(List.of(), cards("Рецепты в этой сборке сложные.", "А рецепт хлеба простой." + ALL_STARTERS));
        assertEquals(List.of(), cards("What should I eat?", "I like bread. Craft is fun." + ALL_STARTERS));
    }

    @Test void observationsAboutCraftingAndNegativeRequestsDoNotAttachCards() {
        assertEquals(List.of(), cards("Рецепт хлеба не нужен.", "Не скрафти хлеб по ошибке." + ALL_STARTERS));
        assertEquals(List.of(), cards("Не показывай рецепт факела.", "Не надо крафтить факел." + ALL_STARTERS));
        assertEquals(List.of(), cards("Привет.", "Я знаю, как скрафтить факел." + ALL_STARTERS));
        assertEquals(List.of(), cards("Привет.", "Сделай вид, что у тебя есть факел." + ALL_STARTERS));
        assertEquals(List.of(), cards("Hi.", "Craft is fun when it's not just bread." + ALL_STARTERS));
    }

    @Test void directRequestSelectsOnlyTheAskedItemEvenIfTheModelIncludesAnother() {
        assertEquals(List.of("minecraft:torch"),
            cards("Рика, покажи рецепт факела, пожалуйста.", "Вот, держи." + ALL_STARTERS));
        assertEquals(List.of("minecraft:bread"),
            cards("Как скрафтить хлеб?", "Конечно! Факелы я люблю больше."));
        assertEquals(List.of("minecraft:torch"), cards("рецепт факела?", "Вот." + ALL_STARTERS));
        assertEquals(List.of("minecraft:bread"),
            cards("How do I make bread?", "Here you go." + ALL_STARTERS));
    }

    @Test void rikasVisibleInstructionAttachesOnlyItsTarget() {
        assertEquals(List.of("minecraft:torch"), cards("Как дела?",
            "Ну же, **скрафти** мне факел! А хлеб я уже нашла." + ALL_STARTERS));
        assertEquals(List.of("minecraft:torch"), cards("Привет.",
            "Скрафти факел для печенья. Хлеб я не хочу." + ALL_STARTERS));
        assertEquals(List.of("minecraft:torch"), cards("Hi.",
            "Could you craft me a torch? I brought bread." + ALL_STARTERS));
        assertEquals(List.of("mod:press_from_iron"), cards("Привет.", "Пожалуйста, сделай мне `mod:press`."));
    }

    @Test void exactCatalogSelectionCanResolveAnExplicitLocalizedRequestButNotBanter() {
        String body = "Вот рецепт пресса (`mod:press`).\n[[FAN]]{\"recipes\":[\"mod:press_from_iron\"]}";
        assertEquals(List.of("mod:press_from_iron"), cards("Подскажи рецепт механического пресса.", body));
        assertEquals(List.of(), cards("Я нашёл механический пресс.", body));
    }

    @Test void catalogueCannotBeBypassedByTheModel() {
        assertEquals(List.of(), cards("Привет.",
            "Скрафти несуществующий меч.\n[[FAN]]{\"recipes\":[\"fake:sword\",\"minecraft:bread\"]}"));
    }
}
