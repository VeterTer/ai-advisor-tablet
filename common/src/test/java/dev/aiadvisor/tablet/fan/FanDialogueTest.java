package dev.aiadvisor.tablet.fan;

import com.google.gson.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FanDialogueTest {
    private static final JsonArray CANDIDATES=JsonParser.parseString("""
        [{"id":"minecraft:torch","outputId":"minecraft:torch","outputName":"Torch"},
         {"id":"minecraft:bread","outputId":"minecraft:bread","outputName":"Bread"}]
        """).getAsJsonArray();

    @Test void onlyDialogueWhenThereIsNoCraftOrBuild() {
        var turn=FanDialogue.parse("Не то чтобы я соскучилась.");
        assertEquals("Не то чтобы я соскучилась.",turn.text());
        assertTrue(FanDialogue.selectCards(CANDIDATES,turn,"Привет").isEmpty());
        assertTrue(FanDialogue.selectStructures(turn,List.of("mod:blast_furnace")).isEmpty());
        assertNull(turn.action());
    }

    @Test void charactersOwnRequestGetsARealRecipeWithoutPlayerAsking() {
        var turn=FanDialogue.parse("""
            Эй, скрафти мне факелы. Н-не чтобы я боялась темноты.
            [[FAN]]{"mood":"flustered","recipes":["minecraft:torch","fake:not_loaded"]}
            """);
        assertEquals(FanDialogue.Mood.FLUSTERED,turn.mood());
        assertFalse(turn.text().contains("[[FAN]]"));
        var chosen=FanDialogue.selectCards(CANDIDATES,turn,"Как дела?");
        assertEquals(1,chosen.size());
        assertEquals("minecraft:torch",chosen.get(0).getAsJsonObject().get("id").getAsString());
        var fallback=FanDialogue.parse("Ну же, скрафти факел.");
        assertEquals(1,FanDialogue.selectCards(CANDIDATES,fallback,"Ты чего?").size());
    }

    @Test void charactersOwnBuildRequestGetsAnIndexedBlueprint() {
        var turn=FanDialogue.parse("""
            Собери для меня доменную печь. Она нам пригодится.
            [[FAN]]{"mood":"caring","structures":["immersiveengineering:blast_furnace"]}
            """);
        var known=List.of("immersiveengineering:blast_furnace","ai_advisor_tablet:demo_arch");
        assertEquals(List.of(known.get(0)),FanDialogue.selectStructures(turn,known));
        assertTrue(FanDialogue.selectStructures(turn,known.subList(1,2)).isEmpty());
    }

    @Test void moodChoosesEffectAndUntrustedModelCannotRunCommands() {
        var scary=FanDialogue.parse("Обернись.\n[[FAN]]{\"mood\":\"eerie\",\"action\":{\"kind\":\"scene\",\"value\":\"auto\"}}");
        assertEquals("ominous",scary.action().value());
        var gentle=FanDialogue.parse("Тише.\n[[FAN]]{\"mood\":\"caring\",\"action\":{\"kind\":\"scene\",\"value\":\"auto\"}}");
        assertEquals("hearts",gentle.action().value());
        assertNull(FanDialogue.parse("Нет.\n[[FAN]]{\"mood\":\"eerie\",\"action\":{\"kind\":\"command\",\"value\":\"op @a\"}}").action());
        assertNotNull(FanDialogue.parse("Нет.\n[[FAN]]{\"mood\":\"eerie\",\"action\":{\"kind\":\"give\",\"value\":\"minecraft:bread\",\"count\":4}}").action());
        assertNull(FanDialogue.parse("Нет.\n[[FAN]]{\"mood\":\"caring\",\"action\":{\"kind\":\"give\",\"value\":\"minecraft:command_block\",\"count\":4}}").action());
        assertNull(FanDialogue.parse("Нет.\n[[FAN]]{\"mood\":\"caring\",\"action\":{\"kind\":\"give\",\"value\":\"minecraft:bread\",\"count\":999}}").action());
    }

    @Test void initialConsentGatesWorldActionsWithoutSecondaryConfirmation() {
        var death=new FanDialogue.Action("kill","","",0);
        var clear=new FanDialogue.Action("clear","","",0);
        assertTrue(FanWorldPolicy.permitsWorldAction(true,true,true,false,death));
        assertTrue(FanWorldPolicy.permitsWorldAction(true,true,true,false,clear));
        assertFalse(FanWorldPolicy.permitsWorldAction(true,true,true,true,death));
        assertFalse(FanWorldPolicy.permitsWorldAction(true,false,true,false,clear));
        assertFalse(FanWorldPolicy.permitsWorldAction(false,true,true,false,clear));
        assertFalse(FanWorldPolicy.permitsWorldAction(true,true,false,false,clear));
        assertEquals(1800,FanWorldPolicy.cooldown(clear));
        var potion=FanDialogue.parse("Блин, да отдышись уже.\n[[FAN]]{\"mood\":\"caring\",\"action\":{\"kind\":\"effect\",\"value\":\"auto\"}}").action();
        assertEquals("regeneration",potion.value());
    }

    @Test void globalPresetsRequireAnExtraWorldOptionAndNeverRunFreeFormCommands(){
        var day=FanDialogue.parse("Рассвет.\n[[FAN]]{\"mood\":\"delighted\",\"action\":{\"kind\":\"command\",\"value\":\"time_day\"}}").action();
        assertNotNull(day);
        assertTrue(FanWorldPolicy.permitsGlobal(true,true,true,true,true,day));
        assertFalse(FanWorldPolicy.permitsGlobal(true,true,true,false,true,day));
        assertFalse(FanWorldPolicy.permitsGlobal(true,true,true,true,false,day));
        assertFalse(FanWorldPolicy.permitsGlobal(true,false,true,true,true,day));
        assertFalse(FanWorldPolicy.permitsGlobal(true,true,true,true,true,new FanDialogue.Action("command","op @a","",0)));
        assertFalse(FanWorldPolicy.permitsWorldAction(true,true,true,false,day));
    }

    @Test void portraitAppearsOnlyWhenRikaSelectsPeakAndDoesNotRepeat(){
        var meter=new JoyMeter();
        assertFalse(meter.react(FanDialogue.Mood.DELIGHTED));
        assertTrue(meter.react(FanDialogue.Mood.ECSTATIC));
        assertFalse(meter.react(FanDialogue.Mood.ECSTATIC));
        assertFalse(meter.react(FanDialogue.Mood.ANNOYED));
        assertTrue(meter.react(FanDialogue.Mood.ECSTATIC));
    }
}
