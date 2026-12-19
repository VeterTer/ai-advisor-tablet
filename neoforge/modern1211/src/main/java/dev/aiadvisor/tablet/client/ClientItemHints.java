package dev.aiadvisor.tablet.client;

import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Small, optional client locale index. Only known registry IDs are returned, never localized text
 * or the contents of the registry. The server independently validates all recipe matches.
 */
final class ClientItemHints {
    private static final int MAX_ITEMS = 42_000;
    private static final int MAX_KEYS = 85_000;
    private static final int MAX_MATCHES_PER_PHRASE = 16;
    private static final int MAX_ALIAS_WORDS = 6;
    private static final int MAX_RESULTS = 8;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern ID = Pattern.compile("(?<![a-z0-9_.:/-])[a-z0-9_.-]{1,45}:[a-z0-9/._-]{1,132}(?![a-z0-9_.:/-])");
    private static final Set<String> STOP = Set.of("как","что","где","для","можно","сделать","крафт","рецепт","мод","или",
        "the","how","what","where","for","make","recipe","craft","mod","and","get");
    private static final List<String> RU_ENDINGS = List.of("иями","ями","ами","ыми","ими","ого","его","ому","ему","ую","юю",
        "ая","яя","ый","ий","ой","ые","ие","ые","ых","их","ым","им","ам","ям","ах","ях","ов","ев","ей","ом","ем",
        "ою","ею","а","я","о","е","у","ю","ы","и","ь");
    private final Map<String,List<String>> phraseIds = new HashMap<>();
    private Iterator<Item> items;
    private boolean done;
    private int processed;

    void tick() {
        if (done) return;
        if (items == null) items = BuiltInRegistries.ITEM.iterator();
        long until = System.nanoTime() + 1_500_000L;
        for (int count = 0; count < 320; count++) {
            if (processed >= MAX_ITEMS || phraseIds.size() >= MAX_KEYS || !items.hasNext()) {
                done = true;
                items = null;
                return;
            }
            Item item = items.next();
            processed++;
            ResourceLocation rid = BuiltInRegistries.ITEM.getKey(item);
            if (rid == null || rid.getPath().equals("air")) continue;
            String id = rid.toString();
            if (id.length() <= 180) {
                addAlias(id, rid.getPath());
                String key = item.getDescriptionId();
                if (key != null && !key.isBlank() && I18n.exists(key)) addAlias(id, I18n.get(key));
            }
            if ((count & 7) == 7 && System.nanoTime() >= until) return;
        }
    }

    private void addAlias(String id, String input) {
        if (input.isBlank() || input.length() > 180) return;
        List<String> literal = words(input, MAX_ALIAS_WORDS + 1);
        if (literal.isEmpty() || literal.size() > MAX_ALIAS_WORDS) return;
        if (literal.size() == 1 && (literal.get(0).length() < 3 || STOP.contains(literal.get(0)))) return;
        add("=" + String.join(" ", literal), id);
        add("~" + String.join(" ", stems(literal)), id);
    }

    private void add(String phrase, String id) {
        List<String> ids = phraseIds.get(phrase);
        if (ids == null) {
            if (phraseIds.size() >= MAX_KEYS) return;
            ids = new ArrayList<>(2);
            phraseIds.put(phrase, ids);
        }
        if (ids.size() < MAX_MATCHES_PER_PHRASE && !ids.contains(id)) ids.add(id);
    }

    List<String> find(String query) {
        Map<String,Integer> scores = new HashMap<>();
        var explicit = ID.matcher(query.toLowerCase(Locale.ROOT));
        int exactIds = 0;
        while (explicit.find() && exactIds < MAX_RESULTS) {
            ResourceLocation id = ResourceLocation.tryParse(explicit.group());
            if (id != null && BuiltInRegistries.ITEM.containsKey(id)) {
                scores.merge(id.toString(), 5000 - exactIds, Math::max);
                exactIds++;
            }
        }
        List<String> literal = words(query, 48);
        List<String> similar = stems(literal);
        for (int start = 0; start < literal.size(); start++) {
            StringBuilder exact = new StringBuilder("=");
            StringBuilder near = new StringBuilder("~");
            for (int length = 1; length <= MAX_ALIAS_WORDS && start + length <= literal.size(); length++) {
                int position = start + length - 1;
                if (length > 1) {
                    exact.append(' ');
                    near.append(' ');
                }
                exact.append(literal.get(position));
                near.append(similar.get(position));
                int strength = length * 180 - start * 2;
                score(scores, exact.toString(), strength + 40);
                score(scores, near.toString(), strength);
            }
        }
        return scores.entrySet().stream()
            .sorted(Map.Entry.<String,Integer>comparingByValue(Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()))
            .limit(MAX_RESULTS)
            .map(Map.Entry::getKey)
            .toList();
    }

    private void score(Map<String,Integer> scores, String phrase, int strength) {
        List<String> ids = phraseIds.get(phrase);
        if (ids == null) return;
        for (String id : ids) scores.merge(id, strength, Math::max);
    }

    private static List<String> words(String input, int max) {
        String normalized = Normalizer.normalize(input, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replace('ё', 'е');
        var matcher = WORD.matcher(normalized);
        List<String> words = new ArrayList<>();
        while (words.size() < max && matcher.find()) {
            String token = matcher.group();
            if (token.length() <= 42) words.add(token);
        }
        return words;
    }

    private static List<String> stems(List<String> literal) {
        return literal.stream().map(ClientItemHints::stem).toList();
    }

    private static String stem(String word) {
        if (word.length() < 5) return word;
        int first = word.codePointAt(0);
        if (Character.UnicodeScript.of(first) == Character.UnicodeScript.CYRILLIC) {
            for (String ending : RU_ENDINGS) {
                if (word.length() - ending.length() >= 4 && word.endsWith(ending)) {
                    return word.substring(0, word.length() - ending.length());
                }
            }
        } else if (word.endsWith("ies") && word.length() > 5) {
            return word.substring(0, word.length() - 3) + "y";
        } else if (word.endsWith("ches") || word.endsWith("shes") || word.endsWith("sses") || word.endsWith("xes")) {
            return word.substring(0, word.length() - 2);
        } else if (word.endsWith("s") && !word.endsWith("ss")) {
            return word.substring(0, word.length() - 1);
        }
        return word;
    }
}
