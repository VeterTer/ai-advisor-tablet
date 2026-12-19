package dev.aiadvisor.tablet.fan;

/** Cosmetic cadence for one consenting player's completed chat turns. Never authorizes world actions. */
public final class FanPrankPulse {
    private static final int CALM_INTERVAL = 4;
    private static final int EXPRESSIVE_INTERVAL = 2;
    private FanDialogue.Mood lastMood = FanDialogue.Mood.CALM;
    private int turnsSinceScene;

    /** Returns a suggestion, not an event: the caller must apply player consent and the visual cooldown. */
    public FanDialogue.Action next(FanDialogue.Mood mood) {
        boolean expressive = switch (mood) {
            case ANNOYED, EERIE, JEALOUS, ECSTATIC, DELIGHTED, CARING, FLUSTERED -> true;
            case CALM -> false;
        };
        boolean changed = mood != lastMood;
        lastMood = mood;
        turnsSinceScene = Math.min(CALM_INTERVAL, turnsSinceScene + 1);
        if (!(expressive && changed) && turnsSinceScene < (expressive ? EXPRESSIVE_INTERVAL : CALM_INTERVAL))
            return null;
        return new FanDialogue.Action("scene", mood.scene(), "", 0);
    }

    public void performed() { turnsSinceScene = 0; }

    /** Sparse, bounded gameplay feedback; the server must still verify owner, mode and cooldown. */
    public static FanDialogue.Action sandboxAccent(FanDialogue.Mood mood, int recentVisuals) {
        if (recentVisuals < 2) return null;
        String effect = switch (mood) {
            case ANNOYED, JEALOUS -> "glowing";
            case CARING -> "regeneration";
            case DELIGHTED, ECSTATIC -> "speed";
            case FLUSTERED -> "night_vision";
            case CALM, EERIE -> "";
        };
        return effect.isEmpty() ? null : new FanDialogue.Action("effect", effect, "", 0);
    }

    public static String style(String scene) {
        return switch (scene) {
            case "ominous" -> "glitch";
            case "sparks" -> "scold";
            case "hearts" -> "rose";
            case "spotlight" -> "quiet";
            case "applause" -> "victory";
            default -> "";
        };
    }

    /** Only names of actions which the server has actually executed map to a tablet status. */
    public static String worldFeedbackStyle(String event) {
        return switch (event) {
            case "give", "spawn" -> "rose";
            case "effect", "command", "gamerule" -> "victory";
            case "clear", "kill" -> "scold";
            default -> "";
        };
    }
}
