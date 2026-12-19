package dev.aiadvisor.tablet.fan;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** A small, anonymous observation, not a history of the player's activity. */
public final class FanSocialContext {
    private static final Pattern TYPE=Pattern.compile("[a-z0-9_.-]{1,60}:[a-z0-9_./-]{1,105}");
    public enum Sex { MARKED_FEMALE, MARKED_MALE, UNKNOWN }
    public record SeenMob(String type,Sex sex,boolean inFocus) {}
    private FanSocialContext(){}

    public static Sex classify(boolean individualFemale,boolean individualMale,boolean typeFemale,boolean typeMale){
        if(individualFemale||individualMale)
            return individualFemale==individualMale?Sex.UNKNOWN:individualFemale?Sex.MARKED_FEMALE:Sex.MARKED_MALE;
        return typeFemale==typeMale?Sex.UNKNOWN:typeFemale?Sex.MARKED_FEMALE:Sex.MARKED_MALE;
    }

    public static String multiplayer(int onlineOthers,int visibleOthers,boolean focused){
        int online=Math.max(0,onlineOthers);
        int visible=Math.max(0,Math.min(online,visibleOthers));
        return "Rika scene [multiplayer]: other connected players="+online
            +"; other visible players nearby="+visible+"; another player in view focus="+(visible>0&&focused)
            +". No identities, genders, relationships or interactions are known.";
    }

    public static String solo(List<SeenMob> ordered){
        var byType=new LinkedHashMap<String,SeenMob>();
        for(var mob:ordered){
            if(mob==null||mob.type()==null||!TYPE.matcher(mob.type()).matches()||mob.sex()==null||mob.sex()==Sex.MARKED_MALE)
                continue;
            String key=mob.type()+"/"+mob.sex().name();
            if(!byType.containsKey(key)&&byType.size()==3)continue;
            byType.merge(key,mob,(a,b)->b.inFocus()&&!a.inFocus()?b:a);
        }
        var labels=byType.values().stream()
            .map(mob->mob.type()+" (sex="+mob.sex().name().toLowerCase(Locale.ROOT)
                +(mob.inFocus()?", in view focus":"")+")")
            .collect(Collectors.joining(", "));
        return "Rika scene [solo]: visible mobs considered for attention: "+(labels.isEmpty()?"none":labels)
            +". Marked sex is an explicit game label, not a guess. Unknown means Minecraft supplied no unambiguous label.";
    }
}
