package net.nestworld.modapi.domain;

import java.lang.ref.WeakReference;
import java.util.Set;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/** Ordinary-Forge peer of {@link KeyedDomainHandle}: nothing is ever queued, claims and coupling are no-ops. */
final class InlineKeyedDomainHandle implements KeyedDomainHandle {
    private final String name;

    InlineKeyedDomainHandle(String name) {
        this.name = name;
    }

    private record InlineKey(String handleName, WeakReference<Object> ref) implements DomainKey {
        @Override public Object identity() { return ref.get(); }
        @Override public boolean demoted() { return false; }
    }

    @Override public DomainKey key(Object identity) { return new InlineKey(name, new WeakReference<>(identity)); }
    @Override public boolean submit(DomainKey key, Set<ResourceKey<Level>> touchedLevels, Runnable job) { return false; }
    @Override public void claim(DomainKey key, ResourceKey<Level> level, long[] positions, String[] beTypeIds) {}
    @Override public void release(DomainKey key, ResourceKey<Level> level, long[] positions) {}
    @Override public boolean owns(DomainKey key, ResourceKey<Level> level, long pos) { return false; }
    @Override public void couple(DomainKey key, ResourceKey<Level> level, long pos) {}
    @Override public void uncouple(DomainKey key, ResourceKey<Level> level, long pos) {}
    @Override public DomainKey currentKey() { return null; }
    @Override public boolean isDomainThread() { return false; }
    @Override public void awaitAll() {}
    @Override public void awaitLevel(ResourceKey<Level> level) {}
    @Override public void awaitKey(DomainKey key) {}
    @Override public void onJobStart(DomainKey key, Runnable hook) {}
    @Override public String stats() { return "keyed domain '" + name + "'=INLINE (no NestWorld Core backend)"; }
}
