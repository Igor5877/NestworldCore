package net.nestworld.module;

import java.util.UUID;

/** Answer to a client clock probe: the module's timeline boot id, current tick and its monotonic times (ns). */
public record ReportClock(UUID boot, long tick, long received, long sent) {}
