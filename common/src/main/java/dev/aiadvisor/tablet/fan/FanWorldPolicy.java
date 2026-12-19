package dev.aiadvisor.tablet.fan;

import java.util.Set;

/** Server-side action gate, irrespective of anything a model says. */
public final class FanWorldPolicy {
    private static final Set<String> WORLD = Set.of("give","spawn","effect","clear","kill");
    private FanWorldPolicy() {}

    public static boolean permitsWorldAction(boolean sandbox,boolean optedIn,boolean ownerServerResponse,
                                             boolean hardcore,FanDialogue.Action action) {
        return sandbox && optedIn && ownerServerResponse && action!=null && WORLD.contains(action.kind())
            && (!hardcore || !"kill".equals(action.kind()));
    }

    public static boolean permitsGlobal(boolean sandbox,boolean optedIn,boolean ownerServerResponse,
            boolean privateSolo,boolean worldOptIn,FanDialogue.Action action) {
        if(!sandbox||!optedIn||!ownerServerResponse||!privateSolo||!worldOptIn||action==null)return false;
        return "command".equals(action.kind())&&FanDialogue.COMMANDS.contains(action.value())
            || "gamerule".equals(action.kind())&&FanDialogue.RULES.contains(action.value());
    }

    public static long cooldown(FanDialogue.Action action) {
        return switch(action.kind()){
            case "clear","kill","command","gamerule" -> 1800L;
            case "effect" -> "darkness".equals(action.value()) ? 900L : 600L;
            default -> 600L;
        };
    }
}
