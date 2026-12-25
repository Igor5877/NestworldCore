package net.nestworld.inspector.sdk.demo;

import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.nestworld.inspector.sdk.model.OwnershipScope;
import net.nestworld.inspector.sdk.spi.OwnershipProvider;

/**
 * Demo ownership: players alex, sam, kim; team "builders" = {alex, sam} (shared machines); every 17th machine has no
 * owner (undefined → private data hidden). Two claims in the SAME simulation region (overworld #7) belong to different
 * players — the region never decides ownership.
 */
public final class DemoOwnership implements OwnershipProvider {
    private final Map<String, Set<String>> teams = new ConcurrentHashMap<>();
    private final AtomicLong revision = new AtomicLong(1);

    DemoOwnership() {
        teams.put("builders", new HashSet<>(Set.of(DemoWorld.ALEX, DemoWorld.SAM)));
    }

    @Override
    public String id() { return "demo"; }

    @Override
    public Set<OwnershipScope> scopes() {
        return Set.of(OwnershipScope.SELF, OwnershipScope.OWNED_BLOCKS, OwnershipScope.OWNED_CLAIMS, OwnershipScope.TEAM);
    }

    /** Claims: x &lt; 128 in overworld #7 → alex's claim; x ≥ 128 → sam's claim; elsewhere undefined. */
    @Override
    public Optional<Owner> ownerAt(String dimension, int x, int y, int z) {
        if (!"minecraft:overworld".equals(dimension) || z > -300 || z < -360) return Optional.empty();
        return Optional.of(player(x < 128 ? DemoWorld.ALEX : DemoWorld.SAM));
    }

    @Override
    public Set<String> groupsOf(String playerId) {
        Set<String> g = new HashSet<>();
        teams.forEach((t, m) -> { synchronized (m) { if (m.contains(playerId)) g.add(t); } });
        return g;
    }

    @Override
    public long revision() { return revision.get(); }

    Owner player(String id) { return new Owner("PLAYER", id, DemoWorld.NAMES.getOrDefault(id, id), Set.of(id)); }

    Owner team(String id) {
        Set<String> m = teams.getOrDefault(id, Set.of());
        synchronized (m) { return new Owner("TEAM", id, "Team " + id, Set.copyOf(m)); }
    }

    /** Membership change (bumps the revision; open subscriptions re-check). */
    void setMember(String team, String player, boolean member) {
        Set<String> m = teams.computeIfAbsent(team, k -> new HashSet<>());
        synchronized (m) {
            if (member ? m.add(player) : m.remove(player)) revision.incrementAndGet();
        }
    }
}
