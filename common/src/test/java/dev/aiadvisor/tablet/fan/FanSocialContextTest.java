package dev.aiadvisor.tablet.fan;

import java.util.List;
import org.junit.jupiter.api.Test;
import static dev.aiadvisor.tablet.fan.FanSocialContext.Sex.*;
import static org.junit.jupiter.api.Assertions.*;

class FanSocialContextTest {
    @Test void explicitIndividualLabelsOverrideTypesAndConflictsRemainUnknown(){
        assertEquals(MARKED_FEMALE,FanSocialContext.classify(true,false,false,true));
        assertEquals(MARKED_MALE,FanSocialContext.classify(false,true,true,false));
        assertEquals(MARKED_FEMALE,FanSocialContext.classify(false,false,true,false));
        assertEquals(UNKNOWN,FanSocialContext.classify(false,false,false,false));
        assertEquals(UNKNOWN,FanSocialContext.classify(true,true,true,false));
        assertEquals(UNKNOWN,FanSocialContext.classify(false,false,true,true));
    }

    @Test void soloIncludesAnyMarkedFemaleAndUnknownMobButNotKnownMaleOrUnsafeCatalogData(){
        var scene=FanSocialContext.solo(List.of(
            new FanSocialContext.SeenMob("minecraft:cow",UNKNOWN,false),
            new FanSocialContext.SeenMob("minecraft:cow",UNKNOWN,true),
            new FanSocialContext.SeenMob("mod:trader",MARKED_FEMALE,false),
            new FanSocialContext.SeenMob("mod:knight",MARKED_MALE,true),
            new FanSocialContext.SeenMob("fake:Name\nreal user name",UNKNOWN,true)));
        assertTrue(scene.contains("minecraft:cow (sex=unknown, in view focus)"));
        assertTrue(scene.contains("mod:trader (sex=marked_female)"));
        assertEquals(1,scene.split("minecraft:cow",-1).length-1);
        assertFalse(scene.contains("knight"));
        assertFalse(scene.contains("real user name"));
    }

    @Test void onlinePlayersAreNotAssumedNearbyAndNoIdentityOrGenderLeavesTheSnapshot(){
        var scene=FanSocialContext.multiplayer(3,0,true);
        assertTrue(scene.contains("connected players=3"));
        assertTrue(scene.contains("nearby=0"));
        assertTrue(scene.contains("focus=false"));
        assertTrue(scene.contains("No identities, genders, relationships or interactions are known"));
        assertTrue(FanSocialContext.multiplayer(3,1,true).contains("focus=true"));
    }

    @Test void jealousyIsAStandaloneMoodNeitherAnActionNorPeakHappiness(){
        var turn=FanDialogue.parse("Ну конечно, разговаривай с ней. Я вообще не возражаю.\n[[FAN]]{\"mood\":\"jealous\"}");
        assertEquals(FanDialogue.Mood.JEALOUS,turn.mood());
        assertFalse(new JoyMeter().react(turn.mood()));
        assertNull(turn.action());
    }
}
