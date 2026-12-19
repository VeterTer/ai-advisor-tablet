package dev.aiadvisor.tablet.fan;

import java.util.Objects;
import java.util.UUID;

/** A verified physical transition, never inferred from chat or a missing item alone. */
public final class FanTabletPresence {
    public enum Location { CARRIED, CURSOR, STORAGE, ON_GROUND, UNKNOWN }
    public enum Event { DROPPED, STORED, PICKED_UP, RETRIEVED }

    private UUID tablet;
    private Location location = Location.UNKNOWN;

    public Event observe(UUID current, Location seen) {
        Objects.requireNonNull(seen);
        if (current == null || seen == Location.UNKNOWN) return null;
        if (!current.equals(tablet)) {
            tablet = current;
            location = Location.UNKNOWN;
        }
        var before = location;
        location = seen;
        return switch (seen) {
            case ON_GROUND -> before == Location.ON_GROUND ? null : Event.DROPPED;
            case STORAGE -> before == Location.CARRIED || before == Location.CURSOR ? Event.STORED : null;
            case CARRIED -> before == Location.STORAGE ? Event.RETRIEVED
                         : before == Location.ON_GROUND ? Event.PICKED_UP : null;
            // Moving an item through a cursor must not erase a confirmed storage/ground origin.
            case CURSOR -> {
                if (before == Location.STORAGE || before == Location.ON_GROUND) location = before;
                yield null;
            }
            case UNKNOWN -> null;
        };
    }
}
