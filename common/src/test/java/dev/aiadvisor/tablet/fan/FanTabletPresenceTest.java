package dev.aiadvisor.tablet.fan;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static dev.aiadvisor.tablet.fan.FanTabletPresence.Event.*;
import static dev.aiadvisor.tablet.fan.FanTabletPresence.Location.*;
import static org.junit.jupiter.api.Assertions.*;

class FanTabletPresenceTest {
    private final FanTabletPresence states = new FanTabletPresence();
    private final UUID tablet = UUID.randomUUID();

    @Test void tossIsExplicitAndPickingUpCompletesItOnce() {
        assertNull(states.observe(tablet, CARRIED));
        assertNull(states.observe(null, UNKNOWN));
        assertEquals(DROPPED, states.observe(tablet, ON_GROUND));
        assertNull(states.observe(tablet, ON_GROUND));
        assertEquals(PICKED_UP, states.observe(tablet, CARRIED));
        assertNull(states.observe(tablet, CARRIED));
    }

    @Test void puttingAwayAndTakingBackWorkThroughCursorAndClosedMenu() {
        assertNull(states.observe(tablet, CARRIED));
        assertNull(states.observe(tablet, CURSOR));
        assertEquals(STORED, states.observe(tablet, STORAGE));
        assertNull(states.observe(tablet, STORAGE));
        assertNull(states.observe(null, UNKNOWN));
        assertNull(states.observe(tablet, CURSOR));
        assertEquals(RETRIEVED, states.observe(tablet, CARRIED));
        assertNull(states.observe(tablet, CARRIED));
    }

    @Test void storageBaselineAndNewTabletDoNotFabricateAStowOrPickup() {
        assertNull(states.observe(tablet, STORAGE));
        assertEquals(RETRIEVED, states.observe(tablet, CARRIED));
        assertEquals(DROPPED, states.observe(tablet, ON_GROUND));
        assertNull(states.observe(UUID.randomUUID(), CARRIED));
    }
}
