package dev.nestworld.integrityserver;

import jdk.jfr.Enabled;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

@Name(ProfileTick.NAME)
@Label("NestWorld Forge tick")
@StackTrace(false)
@Enabled(false)
final class ProfileTick extends Event {
    static final String NAME = "nestworld.integrity.ServerTick";
    @Label("Tick number")
    long tick;
}
