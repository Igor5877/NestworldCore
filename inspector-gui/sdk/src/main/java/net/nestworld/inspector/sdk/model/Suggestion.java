package net.nestworld.inspector.sdk.model;

/**
 * One completion.
 *
 * @param start   index in the input where the replacement starts
 * @param text    replacement text
 * @param tooltip optional tooltip, null when none
 */
public record Suggestion(int start, String text, String tooltip) {}
