package dev.aiadvisor.tablet.fan;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class FanEmotionsTest {
    @Test void moodDoesNotDetermineRelationshipOrViceVersa() {
        var turn=FanDialogue.parse("""
            Не смейся, я сама справлюсь.
            [[FAN]]{"mood":"annoyed","relationship":"trusting","action":{"kind":"give","value":"minecraft:bread","count":1}}
            """);
        assertEquals(FanDialogue.Mood.ANNOYED,turn.mood());
        assertEquals(FanEmotions.Relationship.TRUSTING,turn.relationship());
        assertEquals("give",turn.action().kind());
        assertNull(FanDialogue.parse("Хм.\n[[FAN]]{\"mood\":\"ecstatic\"}").relationship());
        assertNull(FanDialogue.parse("Нет.\n[[FAN]]{\"relationship\":\"overpowered\"}").relationship());
        assertNull(FanDialogue.parse("Ладно.\n[[FAN]]{\"relationship\":100}").relationship());
    }

    @Test void historyIsPrivateShapeChronologicalAndCapsAtTwentyTurns() {
        var history=new JsonArray();
        for(int i=0;i<24;i++){
            var user=new JsonObject();user.addProperty("role","user");user.addProperty("mood","eerie");
            user.addProperty("relationship","close");history.add(user);
            var assistant=new JsonObject();assistant.addProperty("role","assistant");
            assistant.addProperty("mood",i==4?"annoyed":"calm");assistant.addProperty("text","not in the summary");
            if(i==23)assistant.addProperty("relationship","warming");history.add(assistant);
        }
        var wire=FanEmotions.summarize(history);
        var points=FanEmotions.decode(wire);
        assertEquals(20,points.size());
        assertEquals(FanDialogue.Mood.ANNOYED,points.get(0).mood());
        assertNull(points.get(0).relationship());
        assertEquals(FanEmotions.Relationship.WARMING,points.get(points.size()-1).relationship());
        assertFalse(wire.toString().contains("text"));
        assertFalse(wire.toString().contains("close"));
        assertEquals(0,FanEmotions.decode(FanEmotions.summarize(new JsonArray())).size());
    }
}
