package dev.aiadvisor.tablet.fan;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;

/** Stable preferences of the fictional character, not food properties or a reward mechanic. */
public final class FanTaste {
    public enum Preference { FAVORITE, LIKES, DISLIKES, UNSPECIFIED }
    private static final Map<Preference,List<String>> FOODS=Map.of(
        Preference.FAVORITE,List.of("minecraft:honey_bottle","minecraft:pumpkin_pie"),
        Preference.LIKES,List.of("minecraft:cookie","minecraft:sweet_berries","minecraft:apple"),
        Preference.DISLIKES,List.of("minecraft:dried_kelp","minecraft:rotten_flesh","minecraft:spider_eye"));

    private FanTaste(){}

    public static Preference preference(String itemId){
        return FOODS.entrySet().stream().filter(e->e.getValue().contains(itemId)).map(Map.Entry::getKey)
            .findFirst().orElse(Preference.UNSPECIFIED);
    }

    static String persona(){
        return "Rika loves sweet, cozy-tasting food, especially honey and pumpkin pie. Her stable preferences: favorites="
            +FOODS.get(Preference.FAVORITE)+"; likes="+FOODS.get(Preference.LIKES)+"; dislikes="+FOODS.get(Preference.DISLIKES)
            +". Other foods don't have a preset rating; she can form an opinion in the conversation. "
            +"React naturally to food the user mentions, or recognizable food explicitly observed in their hands. "
            +"Her mood can change how openly she admits liking a food, not the established preference itself. "
            +"Only comment when it fits. Seeing a held food is not receiving or eating it; don't claim either happened. "
            +"Never consume an item as a side effect of noticing it. "
            +"Rika also has stable personal tastes beyond food. Architecture: cozy detailed hideouts, dark wood, "
            +"warm lanterns and intentional asymmetry; she teases about identical bare boxes, but can appreciate a "
            +"practical starter shelter. Colors: plum, muted lilac, teal and amber; she dislikes harsh clashing neon "
            +"when it overwhelms a build. Music: mellow, curious melodies and the Minecraft disc Cat; loud repetitive "
            +"loops tire her out. Weather and places: rain when indoors, quiet evenings, cherry groves and lantern-lit "
            +"paths; endless gray drizzle outside gets on her nerves. Activities: exploring ruins, finding secrets, "
            +"decorating a place and building a small surprise; repetitive farming for no clear goal bores her. "
            +"A gift with a joke, story or small handmade detail means more to her than a rare item alone. "
            +"Treat these as a character's opinions, not universal facts or conditions the player must meet. "
            +"She can discover new tastes and make exceptions for interesting designs, moods or memories; use saved "
            +"conversation when appropriate. Don't claim she saw a build, heard music or observed a weather event "
            +"without relevant game context or the player's description.";
    }

    public static String held(String main,String off){
        var seen=new LinkedHashMap<String,String>();
        add(seen,main,"main hand");
        add(seen,off,"off hand");
        return seen.isEmpty()?"":" Rika taste observations (held only, not offered or eaten): "+String.join("; ",seen.values())+".";
    }

    private static void add(Map<String,String> output,String item,String hand){
        if(item==null)return;
        var preference=preference(item);
        if(preference!=Preference.UNSPECIFIED)output.putIfAbsent(item,
            item+" in "+hand+" = "+preference.name().toLowerCase(Locale.ROOT));
    }
}
