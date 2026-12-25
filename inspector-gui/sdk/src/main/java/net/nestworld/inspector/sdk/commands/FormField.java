package net.nestworld.inspector.sdk.commands;

import java.util.List;

/**
 * One input of a command form, derived from an ARGUMENT node.
 *
 * @param name        argument name
 * @param kind        normalised kind (UNKNOWN → text input)
 * @param fieldHint   suggested widget (toggle, number, text, entity, coordinates, resource, duration, choice, uuid, range)
 * @param min         lower bound or null
 * @param max         upper bound or null
 * @param choices     fixed values when the type defines them (e.g. boolean), else empty — dynamic values come from
 *                    {@code commands().getSuggestions}
 * @param askServer   true when the game asks the server for suggestions of this argument
 * @param documentation argument description from metadata, or null ("documentation not provided by the developer")
 */
public record FormField(String name, ArgumentKind kind, String parser, String fieldHint, String min, String max, List<String> choices,
                        boolean askServer, String documentation) {
    public FormField {
        choices = List.copyOf(choices);
    }
}
