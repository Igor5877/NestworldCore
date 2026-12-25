package net.nestworld.inspector.sdk.model;

import java.util.List;

/**
 * An alert raised by the server's rules (Core InspectorAlerts) or by the demo.
 *
 * @param id        stable id (e.g. {@code lowTps}, {@code dimSlow:minecraft:overworld})
 * @param key       translation key suffix ({@code nestworld_inspector.alert.<key>})
 * @param args      translation arguments (decimal strings)
 * @param text      English fallback text
 * @param sinceMillis epoch ms when raised
 * @param event     true for one-shot events (cleared after a while), false for states
 */
public record AlertInfo(String id, String key, List<String> args, String text, long sinceMillis, boolean event, Health level) {
    public AlertInfo {
        args = List.copyOf(args);
    }
}
