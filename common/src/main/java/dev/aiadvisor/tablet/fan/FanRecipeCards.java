package dev.aiadvisor.tablet.fan;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Recipe cards are authorized by the visible dialogue, not by model metadata alone. */
final class FanRecipeCards {
    private static final String LEFT = "(?<![\\p{L}\\p{N}_])";
    private static final String RIGHT = "(?![\\p{L}\\p{N}_])";
    private static final String CRAFT_RU =
        "(?:скрафтить|крафтить|скрафтиться|сделать|создать|изготовить|собрать|выплавить|испечь|сварить)";
    private static final String CRAFT_EN = "(?:craft|make|smelt|brew|bake)";
    private static final Pattern PLAYER = words(
        "как\\s+(?:(?:мне|нам|можно)\\s+)?" + CRAFT_RU
        + "|как\\s+(?:(?:мне|нам|он|она|это)\\s+)?(?:крафтится|делается|выплавляется)"
        + "|(?:покажи(?:те)?|дай(?:те)?|подскажи(?:те)?|напиши(?:те)?|скинь(?:те)?|нужен|хочу|можно|какой|знаешь)\\s+"
        + "(?:(?:мне|нам|пожалуйста)\\s+)?(?:рецепт[уы]?|крафт)"
        + "|как(?:ой|ие)\\s+ингредиент[а-я]*\\s+нужн[а-я]*"
        + "|how\\s+(?:to\\s+|(?:do|can|should)\\s+(?:i|we)\\s+)" + CRAFT_EN
        + "|(?:(?:show|give|send|tell)\\s+(?:me\\s+)?(?:the\\s+|a\\s+)?|(?:i\\s+)?(?:want|need)\\s+(?:the\\s+|a\\s+)?|what(?:'s| is)\\s+(?:the\\s+|a\\s+)?)recipe");
    private static final Pattern RIKA = words(
        "скрафти(?:те)?|скрафтим|крафти|сделай(?:те)?|сделаем|собери(?:те)?|изготовь(?:те)?|создай(?:те)?|"
        + "выплави(?:те)?|испеки(?:те)?|свари(?:те)?"
        + "|(?:можешь|можете|попробуй|попробуйте|давай|давайте|тебе\\s+нужно|тебе\\s+надо)\\s+"
        + "(?:мне\\s+)?" + CRAFT_RU
        + "|(?:please\\s+|let's\\s+|can you\\s+|could you\\s+|you (?:should|need to)\\s+)"
        + CRAFT_EN + "|craft|make|smelt|brew|bake");
    private static final Pattern IMPERATIVE_PREFIX = Pattern.compile(
        "^(?:(?:эй|ну(?: же)?|пожалуйста|давай|давайте|ладно|так|тогда|сначала|теперь|слушай|"
        + "окей|hey|well|then|first|now|okay|ok)\\b[\\s,–—:!…-]*)*$",
        Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern BARE_RECIPE = Pattern.compile("^(?:рецепт|крафт|recipe)\\s+(.+?)[?.!]*$");
    private static final Pattern RIKA_TARGET_END = words(
        "для|ради|чтобы|потому что|из|for|with|using|because|so that");
    private static final Pattern WRONG_TARGET = Pattern.compile(
        "^(?:не|not|вид|видимость|что|sure|sense|is|was|can|has|will|time|up|room)(?![\\p{L}])");
    private static final Pattern NON_REQUEST = words(
        "не|никогда|неужели|раньше|уже|зачем|почему|don't|do not|never|why|used to|already");
    private static final Pattern CLAUSE = Pattern.compile(
        "(?:[.!?…](?=\\s|$)|[;\\r\\n]+|,\\s+(?=а\\s|но\\s|but\\s))");
    private static final Map<String, Pattern> RU_NAMES = Map.ofEntries(
        Map.entry("minecraft:torch", words("факел(?:а|ы|ов|ами|ом|у|ах)?")),
        Map.entry("minecraft:bread", words("хлеб(?:а|ом|у|е)?")),
        Map.entry("minecraft:campfire", words("кост[её]р|костр(?:а|у|ом|ы|ов)")),
        Map.entry("minecraft:cookie", words("печень(?:е|я|ем|ю|и|ек)")),
        Map.entry("minecraft:flower_pot", words("цветочн[а-я]+\\s+горш(?:ок|ка|ки|ков|ком)")),
        Map.entry("minecraft:lantern", words("фонар(?:ь|я|и|ей|ём|ем|ю)")),
        Map.entry("minecraft:compass", words("компас(?:а|ом|ы|ов|у|е)?")),
        Map.entry("ai_advisor_tablet:tablet", words("планшет(?:а|ом|ы|ов|у|е)?")));

    private FanRecipeCards() {}

    static JsonArray select(JsonArray candidates, FanDialogue.Turn turn, String question) {
        var requested = clauses(question, PLAYER, false);
        var assigned = clauses(turn.text(), RIKA, true);
        var result = new JsonArray();
        var bareQuery = BARE_RECIPE.matcher(normalize(question).strip());
        String bareItem = bareQuery.matches() ? bareQuery.group(1).strip() : "";
        if (requested.isEmpty() && assigned.isEmpty() && bareItem.isEmpty()) return result;

        var eligible = new ArrayList<JsonObject>();
        boolean matchedPlayerItem = false;
        for (JsonElement value : candidates) {
            if (!value.isJsonObject()) continue;
            var card = value.getAsJsonObject();
            if (str(card, "id").isBlank()) continue;
            eligible.add(card);
            matchedPlayerItem |= matches(card, requested) || exactItem(card, bareItem);
        }
        // Prefer the model's choice between matching recipes for the same output. If the player
        // explicitly asked but their localized name is unknown, let the model resolve the catalog ID.
        for (boolean selected : new boolean[]{true, false}) {
            for (JsonObject card : eligible) {
                if (result.size() == 2) return result;
                if (turn.recipes().contains(str(card, "id")) != selected) continue;
                if (matches(card, requested) || exactItem(card, bareItem) || matches(card, assigned)
                        || selected && !requested.isEmpty() && !matchedPlayerItem
                            && matches(card, List.of(normalize(turn.text())))) {
                    result.add(card);
                }
            }
        }
        return result;
    }

    private static List<String> clauses(String text, Pattern intent, boolean instruction) {
        var result = new ArrayList<String>();
        for (String raw : CLAUSE.split(normalize(text))) {
            String clause = raw.strip().replaceFirst("^(?:[-–—]\\s+|[>*]+\\s*)+", "");
            var match = intent.matcher(clause);
            while (match.find()) {
                String before = clause.substring(0, match.start()).strip();
                if (NON_REQUEST.matcher(before).find()) continue;
                if (instruction && !IMPERATIVE_PREFIX.matcher(before).matches()) continue;
                String target = clause.substring(match.end()).strip();
                if (WRONG_TARGET.matcher(target).find()) continue;
                if (instruction) {
                    var modifier = RIKA_TARGET_END.matcher(target);
                    if (modifier.find()) target = target.substring(0, modifier.start());
                    if (!target.isBlank()) result.add(target);
                } else {
                    result.add(clause);
                }
                break;
            }
        }
        return result;
    }

    private static boolean exactItem(JsonObject card, String target) {
        if (target.isEmpty()) return false;
        String output = str(card, "outputId");
        String path = output.substring(output.lastIndexOf(':') + 1);
        Pattern ru = RU_NAMES.get(output);
        return target.equals(str(card, "id")) || target.equals(output) || target.equals(path)
            || target.equals(path.replace('_', ' ')) || target.equals(normalize(str(card, "outputName")))
            || ru != null && ru.matcher(target).matches();
    }

    private static boolean matches(JsonObject card, List<String> clauses) {
        String id = str(card, "id"), output = str(card, "outputId"), name = str(card, "outputName");
        Pattern ru = RU_NAMES.get(output);
        String path = output.substring(output.lastIndexOf(':') + 1);
        for (String clause : clauses) {
            if (has(clause, id) || has(clause, output)
                    || !name.startsWith("[") && has(clause, name)
                    || has(clause, path) || has(clause, path.replace('_', ' '))
                    || ru != null && ru.matcher(clause).find()) return true;
        }
        return false;
    }

    private static boolean has(String text, String literal) {
        return literal.length() >= 3 && words(Pattern.quote(normalize(literal))).matcher(text).find();
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replace('’', '\'').replace("**", "").replace("`", "");
    }

    private static Pattern words(String expression) {
        return Pattern.compile(LEFT + "(?:" + expression + ")" + RIGHT);
    }

    private static String str(JsonObject obj, String field) {
        var value = obj.get(field);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            ? value.getAsString() : "";
    }
}
