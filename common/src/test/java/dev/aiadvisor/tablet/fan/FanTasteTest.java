package dev.aiadvisor.tablet.fan;

import org.junit.jupiter.api.Test;
import static dev.aiadvisor.tablet.fan.FanTaste.Preference.*;
import static org.junit.jupiter.api.Assertions.*;

class FanTasteTest {
    @Test void preferencesAreStableAndOnlyKnownHeldFoodIsIncluded(){
        assertEquals(FAVORITE,FanTaste.preference("minecraft:honey_bottle"));
        assertEquals(FAVORITE,FanTaste.preference("minecraft:pumpkin_pie"));
        assertEquals(LIKES,FanTaste.preference("minecraft:cookie"));
        assertEquals(DISLIKES,FanTaste.preference("minecraft:dried_kelp"));
        assertEquals(UNSPECIFIED,FanTaste.preference("minecraft:stone"));
        var observed=FanTaste.held("ai_advisor_tablet:tablet","minecraft:pumpkin_pie");
        assertTrue(observed.contains("minecraft:pumpkin_pie in off hand = favorite"));
        assertTrue(observed.contains("held only, not offered or eaten"));
        assertFalse(observed.contains("ai_advisor_tablet:tablet"));
        assertEquals("",FanTaste.held("minecraft:air","minecraft:stone"));
        var persona=FanDialogue.persona("");
        assertTrue(persona.contains("minecraft:pumpkin_pie"));
        for(String preference:java.util.List.of("Architecture:","Colors:","Music:","Weather and places:","Activities:")) 
            assertTrue(persona.contains(preference));
        assertTrue(persona.contains("She can discover new tastes"));
    }
}
