package dev.aiadvisor.tablet.fan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FanMusicTest {
    @Test void validLocalResourceAndVanillaResetAreAllowed(){
        assertEquals("minecraft:music_disc.cat",FanMusic.select("minecraft:music_disc.cat"));
        assertEquals("pack:music/quiet/rain",FanMusic.select("pack:music/quiet/rain"));
        assertEquals("vanilla",FanMusic.select("vanilla"));
    }

    @Test void arbitraryFilesUrlsAndNonMusicSoundsAreRejected(){
        for(String bad:new String[]{"https://example.org/track.ogg","../private.ogg","file:/tmp/a.ogg",
            "pack:music/../../private","minecraft:entity.creeper.primed","pack:music/","x".repeat(200)})
            assertEquals("",FanMusic.select(bad),bad);
    }

    @Test void rikaCanChooseMusicAlongsideOtherIndependentActions(){
        var turn=FanDialogue.parse("Включу кое-что.\n[[FAN]]{\"mood\":\"caring\",\"music\":\"minecraft:music_disc.cat\",\"action\":{\"kind\":\"scene\",\"value\":\"hearts\"}}");
        assertEquals("minecraft:music_disc.cat",turn.music());
        assertEquals("hearts",turn.action().value());
        assertEquals("Включу кое-что.",turn.text());
    }
}
