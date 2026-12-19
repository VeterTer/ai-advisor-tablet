package dev.aiadvisor.tablet.fan;

import org.junit.jupiter.api.Test;

import static dev.aiadvisor.tablet.fan.FanDialogue.Mood.*;
import static org.junit.jupiter.api.Assertions.*;

class FanPrankPulseTest {
    @Test void strongMoodGetsAnImmediateVisibleFallbackEvenWhenModelOnlyChoosesMusic() {
        var turn = FanDialogue.parse("""
            Конечно, командуй тут ещё!
            [[FAN]]{"mood":"annoyed","music":"minecraft:music_disc.cat"}
            """);
        assertNull(turn.action());
        assertEquals("minecraft:music_disc.cat", turn.music());
        var pulse = new FanPrankPulse();
        assertEquals("sparks", pulse.next(turn.mood()).value());
        pulse.performed();
        assertNull(pulse.next(ANNOYED));
        assertEquals("sparks", pulse.next(ANNOYED).value());
    }

    @Test void coolDownCanDeferAFallbackWithoutConsumingIt() {
        var pulse = new FanPrankPulse();
        assertEquals("hearts", pulse.next(CARING).value());
        // No performed() call when the server cooldown or an action veto prevents the scene.
        assertEquals("hearts", pulse.next(CARING).value());
        pulse.performed();
        assertEquals("applause", pulse.next(ECSTATIC).value());
    }

    @Test void evenMissingMoodGetsAnOccasionalMildSceneButNeverAnAutomaticWorldAction() {
        var pulse = new FanPrankPulse();
        for (int n=0;n<3;n++) assertNull(pulse.next(CALM));
        var scene = pulse.next(CALM);
        assertEquals("scene", scene.kind());
        assertEquals("spotlight", scene.value());
        assertEquals("quiet", FanPrankPulse.style(scene.value()));
        pulse.performed();
        assertNull(pulse.next(CALM));
    }

    @Test void pulsesBelongToTheIndividualPlayer() {
        var first = new FanPrankPulse();
        var second = new FanPrankPulse();
        for (int n=0;n<3;n++) first.next(CALM);
        assertNotNull(first.next(CALM));
        assertNull(second.next(CALM));
    }

    @Test void overlaysAcceptOnlyKnownSceneAndEventStyles() {
        assertEquals("scold",FanPrankPulse.style("sparks"));
        assertEquals("",FanPrankPulse.style("fake_wipe"));
        assertEquals("rose",FanPrankPulse.worldFeedbackStyle("give"));
        assertEquals("",FanPrankPulse.worldFeedbackStyle("unknown"));
    }
    @Test void gameplayAccentIsSparseAndNeverDestructive() {
        assertNull(FanPrankPulse.sandboxAccent(FanDialogue.Mood.ANNOYED, 1));
        assertNull(FanPrankPulse.sandboxAccent(FanDialogue.Mood.CALM, 2));
        assertNull(FanPrankPulse.sandboxAccent(FanDialogue.Mood.EERIE, 2));
        var annoyed = FanPrankPulse.sandboxAccent(FanDialogue.Mood.ANNOYED, 2);
        assertEquals("effect", annoyed.kind());
        assertEquals("glowing", annoyed.value());
        assertFalse(FanWorldPolicy.permitsWorldAction(true, true, false, false, annoyed));
        assertFalse(FanWorldPolicy.permitsWorldAction(false, true, true, false, annoyed));
        assertTrue(FanWorldPolicy.permitsWorldAction(true, true, true, false, annoyed));
    }
}
