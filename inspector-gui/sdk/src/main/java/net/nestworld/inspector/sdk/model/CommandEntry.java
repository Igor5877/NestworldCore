package net.nestworld.inspector.sdk.model;

import net.nestworld.inspector.sdk.commands.CommandDoc;

/**
 * A search hit in the command catalog: an executable path of the synced tree, with documentation when any exists.
 *
 * @param syntax     canonical syntax ({@code nestworld status <dimension> full})
 * @param rootCommand the root literal (nestworld, tp, …)
 * @param doc        documentation or null ("documentation not provided by the developer")
 * @param risk       from the documentation; UNKNOWN when undocumented (requires review before running)
 */
public record CommandEntry(String syntax, String rootCommand, CommandDoc doc, RiskClass risk) {}
