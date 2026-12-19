package dev.aiadvisor.tablet.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.*;
import java.util.regex.Pattern;

/** The same bounded representation is used by the index, tablet and local projection. */
public record Blueprint(String id, int width, int height, int depth, List<String> palette, List<Cell> cells) {
    public static final int AXIS = 64, MAX_BLOCKS = 4096, MAX_PALETTE = 128;
    private static final String ID = "[a-z0-9_.-]{1,60}:[a-z0-9_./-]{1,105}";
    private static final Pattern ID_PATTERN = Pattern.compile(ID);
    private static final Pattern STATE = Pattern.compile(ID + "(?:\\[[a-z0-9_]+=[a-z0-9_-]+(?:,[a-z0-9_]+=[a-z0-9_-]+)*\\])?");
    public record Cell(int x, int y, int z, int state) {
        public Cell rotate(int turns, int width, int depth) {
            return switch (Math.floorMod(turns, 4)) {
                case 1 -> new Cell(depth - 1 - z, y, x, state);
                case 2 -> new Cell(width - 1 - x, y, depth - 1 - z, state);
                case 3 -> new Cell(z, y, width - 1 - x, state);
                default -> this;
            };
        }
    }

    public Blueprint {
        if (!ID_PATTERN.matcher(id).matches() || width < 1 || width > AXIS ||
            height < 1 || height > AXIS || depth < 1 || depth > AXIS)
            throw new IllegalArgumentException("Blueprint dimensions or id");
        if (palette.isEmpty() || palette.size() > MAX_PALETTE || cells.isEmpty() || cells.size() > MAX_BLOCKS)
            throw new IllegalArgumentException("Blueprint size");
        for (String state : palette)
            if (state.length() > 180 || !STATE.matcher(state).matches()) throw new IllegalArgumentException("Invalid block state");
        palette = List.copyOf(palette);
        cells = List.copyOf(cells);
        Set<Integer> used = new HashSet<>();
        for (Cell cell : cells) {
            if (cell.x < 0 || cell.x >= width || cell.y < 0 || cell.y >= height || cell.z < 0 || cell.z >= depth ||
                cell.state < 0 || cell.state >= palette.size() || !used.add(cell.x + AXIS * (cell.z + AXIS * cell.y)))
                throw new IllegalArgumentException("Invalid or duplicate blueprint position");
        }
    }

    public static String blockId(String state) {
        int bracket = state.indexOf('[');
        return bracket < 0 ? state : state.substring(0, bracket);
    }

    public Map<String, Integer> materials() {
        Map<String,Integer> totals = new TreeMap<>();
        for (Cell cell : cells) totals.merge(blockId(palette.get(cell.state)), 1, Integer::sum);
        return Collections.unmodifiableMap(totals);
    }

    public JsonObject encode() {
        var result = new JsonObject();
        result.addProperty("id", id);
        result.addProperty("w", width);
        result.addProperty("h", height);
        result.addProperty("d", depth);
        var states = new JsonArray();
        palette.forEach(states::add);
        result.add("palette", states);
        byte[] packed = new byte[4 * cells.size()];
        int offset = 0;
        for (Cell c : cells) {
            packed[offset++] = (byte)c.x;
            packed[offset++] = (byte)c.y;
            packed[offset++] = (byte)c.z;
            packed[offset++] = (byte)c.state;
        }
        result.addProperty("cells", Base64.getEncoder().encodeToString(packed));
        return result;
    }

    public static Blueprint decode(JsonObject data) {
        var states = data.getAsJsonArray("palette");
        if (states.size() > MAX_PALETTE) throw new IllegalArgumentException("Palette size");
        var palette = new ArrayList<String>(states.size());
        states.forEach(s -> palette.add(s.getAsString()));
        String encoded = data.get("cells").getAsString();
        if (encoded.length() > 4 * ((4 * MAX_BLOCKS + 2) / 3)) throw new IllegalArgumentException("Blueprint payload size");
        byte[] bytes = Base64.getDecoder().decode(encoded);
        if (bytes.length % 4 != 0 || bytes.length > 4 * MAX_BLOCKS) throw new IllegalArgumentException("Blueprint payload");
        var cells = new ArrayList<Cell>(bytes.length / 4);
        for (int p = 0; p < bytes.length; p += 4)
            cells.add(new Cell(bytes[p] & 255, bytes[p+1] & 255, bytes[p+2] & 255, bytes[p+3] & 255));
        return new Blueprint(data.get("id").getAsString(), data.get("w").getAsInt(),
            data.get("h").getAsInt(), data.get("d").getAsInt(), palette, cells);
    }
}
