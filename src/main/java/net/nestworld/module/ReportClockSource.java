package net.nestworld.module;

import java.util.UUID;

/** Called on the server thread for a client clock probe (Core throttles probes to one per 4 s per connection). */
@FunctionalInterface
public interface ReportClockSource {
    /** @return the answer, or null to send none */
    ReportClock clock(UUID probe);
}
