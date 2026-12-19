package dev.aiadvisor.tablet.recipe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/** Adapts the loaded server snapshot to a renderable recipe card, including older saved messages. */
public record RecipePreview(Kind kind, int columns, int rows, List<Slot> slots, String title, int count) {
    public enum Kind { GRID, SHAPELESS, FURNACE, BLASTING, SMOKING, CAMPFIRE, STONECUTTING, SMITHING, STATION }
    public record Option(String itemId, int count) {}
    public record Slot(List<Option> options, boolean unknown) {
        private static final Slot EMPTY = new Slot(List.of(), false);
        private static final Slot UNKNOWN = new Slot(List.of(), true);
    }
    private static final Pattern GRID = Pattern.compile("^Grid ([1-3])x([1-3])(?: \\(row,column\\))?$");
    private static final Pattern CELL = Pattern.compile("^\\(([0-9]+),([0-9]+)\\) (.*)$");
    private static final Pattern MODERN_CELL = Pattern.compile("^r([0-9]+)c([0-9]+): (.*)$");
    private static final Pattern OPTION = Pattern.compile("^([a-z0-9_.-]+:[a-z0-9_./-]+)(?: ×([0-9]{1,5}))?$");
    private static final Pattern AMOUNT = Pattern.compile("^(.+?) ×([0-9]{1,5})$");

    public static RecipePreview from(String type, String outputName, List<String> ingredients) {
        String title = outputName;
        int count = 1;
        var countMatch = AMOUNT.matcher(outputName);
        if (countMatch.matches()) {
            title = countMatch.group(1);
            count = Math.max(1, Integer.parseInt(countMatch.group(2)));
        }
        if (!ingredients.isEmpty()) {
            var match = GRID.matcher(ingredients.get(0));
            if (match.matches()) {
                int w = Integer.parseInt(match.group(1)), h = Integer.parseInt(match.group(2));
                Slot[] slots = new Slot[w * h];
                for (String line : ingredients.subList(1, ingredients.size())) {
                    var cell = cellPosition(line);
                    if (cell == null || cell.group(1).length() != 1 || cell.group(2).length() != 1) continue;
                    int y = Integer.parseInt(cell.group(1)) - 1, x = Integer.parseInt(cell.group(2)) - 1;
                    if (y >= 0 && y < h && x >= 0 && x < w) slots[y * w + x] = parse(cell.group(3));
                }
                if (Arrays.stream(slots).noneMatch(java.util.Objects::isNull)) {
                    return new RecipePreview(Kind.GRID, w, h, List.of(slots), title, count);
                }
            }
        }

        boolean incompleteGrid = !ingredients.isEmpty() && ingredients.get(0).startsWith("Grid ");
        var slots = new ArrayList<Slot>();
        for (String line : ingredients) {
            if (line.startsWith("Grid ") || line.equals("Shapeless")) continue;
            var cell = cellPosition(line);
            Slot slot = parse(cell != null ? cell.group(3) : line);
            if (slot != Slot.EMPTY) slots.add(slot);
            if (slots.size() == 12) break;
        }
        Kind kind = incompleteGrid ? Kind.STATION : switch (type) {
            case "minecraft:crafting" -> ingredients.contains("Shapeless") ? Kind.SHAPELESS : Kind.STATION;
            case "minecraft:smelting" -> Kind.FURNACE;
            case "minecraft:blasting" -> Kind.BLASTING;
            case "minecraft:smoking" -> Kind.SMOKING;
            case "minecraft:campfire_cooking" -> Kind.CAMPFIRE;
            case "minecraft:stonecutting" -> Kind.STONECUTTING;
            case "minecraft:smithing" -> Kind.SMITHING;
            default -> Kind.STATION;
        };
        int columns = Math.max(1, Math.min(kind == Kind.SHAPELESS ? 3 : 4, slots.size()));
        int rows = Math.max(1, (slots.size() + columns - 1) / columns);
        return new RecipePreview(kind, columns, rows, List.copyOf(slots), title, count);
    }

    private static java.util.regex.Matcher cellPosition(String line) {
        var old = CELL.matcher(line);
        if (old.matches()) return old;
        var modern = MODERN_CELL.matcher(line);
        return modern.matches() ? modern : null;
    }

    private static Slot parse(String value) {
        if (value.strip().equals("[empty]")) return Slot.EMPTY;
        var options = new ArrayList<Option>();
        for (String part : value.split("\\s*\\|\\s*")) {
            var match = OPTION.matcher(part.strip());
            if (!match.matches()) continue;
            int count = match.group(2) == null ? 1 : Math.max(1, Integer.parseInt(match.group(2)));
            Option option = new Option(match.group(1), count);
            if (!options.contains(option)) options.add(option);
            if (options.size() == 8) break;
        }
        return options.isEmpty() ? Slot.UNKNOWN : new Slot(List.copyOf(options), false);
    }
}
