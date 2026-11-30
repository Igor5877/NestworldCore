package net.nestworld.module;

import java.util.UUID;

/**
 * A player report received by Core on the {@code nestworld_integrity:reports} channel (SPI 1.2, capability
 * {@code playerReports}). Core has already checked the text limits and the category; {@code player} and
 * {@code playerName} come from the server-side session, never from the packet.
 *
 * @param clientTimeline gzip JSONL of the client tick timeline sent just before the report, or null
 * @param clientFreezes gzip JSON (client-freezes.json, schema 1) sent just before the report, or null
 * @param clientAcceptsGrant true when the client can receive an attachment-upload grant for this report
 */
public record PlayerReport(UUID player, String playerName, UUID attempt, UUID reportId, String category,
                           String title, String steps, String expected, String actual,
                           byte[] clientTimeline, byte[] clientFreezes, boolean clientAcceptsGrant) {}
