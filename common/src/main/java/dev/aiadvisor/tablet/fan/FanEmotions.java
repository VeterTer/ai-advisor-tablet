package dev.aiadvisor.tablet.fan;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Only the mood and optional relationship the model reports for a completed assistant turn. */
public final class FanEmotions {
    public static final int LIMIT = 20;
    public enum Relationship {
        GUARDED, NEUTRAL, WARMING, TRUSTING, CLOSE;
        public String key() { return name().toLowerCase(Locale.ROOT); }
    }
    public record Point(FanDialogue.Mood mood, Relationship relationship) {}
    private FanEmotions() {}

    public static Optional<Relationship> relationship(String raw) {
        if (raw == null) return Optional.empty();
        try { return Optional.of(Relationship.valueOf(raw.strip().toUpperCase(Locale.ROOT))); }
        catch (IllegalArgumentException bad) { return Optional.empty(); }
    }

    public static Point parse(JsonObject obj) {
        String mood = string(obj, "mood");
        var relation = relationship(string(obj, "relationship")).orElse(null);
        if (mood.isEmpty() && relation == null) return null;
        for (var known : FanDialogue.Mood.values()) {
            if (known.key().equals(mood)) return new Point(known,relation);
        }
        return relation == null ? null : new Point(null,relation);
    }

    public static JsonArray summarize(JsonArray history) {
        List<Point> points = new ArrayList<>();
        for (JsonElement value : history) {
            if (!value.isJsonObject()) continue;
            JsonObject row = value.getAsJsonObject();
            if ("assistant".equals(string(row, "role"))) append(points, parse(row));
        }
        return encode(points);
    }

    public static List<Point> decode(JsonElement wire) {
        var result = new ArrayList<Point>();
        if (wire != null && wire.isJsonArray()) {
            var array=wire.getAsJsonArray();
            for (int i=Math.max(0,array.size()-LIMIT);i<array.size();i++) {
                var value=array.get(i);
                if (value.isJsonObject()) append(result,parse(value.getAsJsonObject()));
            }
        }
        return result;
    }

    public static void append(List<Point> points, Point point) {
        if (point == null) return;
        points.add(point);
        while (points.size() > LIMIT) points.remove(0);
    }

    public static JsonArray encode(List<Point> points) {
        var result = new JsonArray();
        for (int i=Math.max(0,points.size()-LIMIT);i<points.size();i++) {
            var row = new JsonObject();
            var point=points.get(i);
            if (point.mood()!=null) row.addProperty("mood",point.mood().key());
            if (point.relationship()!=null) row.addProperty("relationship",point.relationship().key());
            result.add(row);
        }
        return result;
    }

    private static String string(JsonObject obj,String key) {
        var e=obj.get(key);
        return e!=null&&e.isJsonPrimitive()&&e.getAsJsonPrimitive().isString()?e.getAsString():"";
    }
}
