package net.nestworld.inspector.sdk.commands;

import java.util.List;

/**
 * Form description for one node of the tree (INS-021): what the user has typed so far (path), whether it can run as
 * is, the next possible tokens, and the fields for the next arguments.
 *
 * @param path        tokens of the path so far
 * @param executable  the current node can be executed
 * @param nextLiterals literal continuations
 * @param nextFields  argument continuations as form fields
 * @param documented  true when documentation metadata exists for this path
 */
public record CommandForm(List<String> path, boolean executable, List<String> nextLiterals, List<FormField> nextFields,
                          boolean documented, String notice) {
    public CommandForm {
        path = List.copyOf(path);
        nextLiterals = List.copyOf(nextLiterals);
        nextFields = List.copyOf(nextFields);
    }

    /** Notice shown for commands without metadata. */
    public static final String NO_DOCUMENTATION = "documentation not provided by the developer";
}
