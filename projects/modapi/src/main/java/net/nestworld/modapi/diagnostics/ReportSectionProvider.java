package net.nestworld.modapi.diagnostics;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;

/**
 * A read-only diagnostic section (see {@link NestWorldReports}). Called on the server MAIN thread; must return within
 * the section budget without blocking (tryLock with a deadline, never wait); must not mutate game state, load chunks or
 * send packets; bounds its own output. When it cannot read safely it returns what it can plus an {@code "error"} string.
 */
@FunctionalInterface
public interface ReportSectionProvider {
    /**
     * @param args a fresh copy per call: {@code {player: UUID, dim: String, x, y, z: int, radius: int}} — dim/x/y/z
     *             only when the reporting player is online.
     * @return the section's data (null = empty)
     */
    CompoundTag provide(MinecraftServer server, CompoundTag args);
}
