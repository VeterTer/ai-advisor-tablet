package dev.aiadvisor.tablet.fan;

/** Rika selects her own peak. Show the portrait when her stated mood enters that peak. */
public final class JoyMeter {
    private FanDialogue.Mood previous=FanDialogue.Mood.CALM;
    public boolean react(FanDialogue.Mood mood){
        boolean peak=mood==FanDialogue.Mood.ECSTATIC&&previous!=FanDialogue.Mood.ECSTATIC;
        previous=mood;
        return peak;
    }
}
