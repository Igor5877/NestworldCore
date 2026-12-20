package net.nestworld.compat.cucumber.core;

import static net.nestworld.compat.cucumber.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** §4 row 4: generations — before/after readiness, A→B, empty↔item, failed reload, an old task after B is published. */
class GenerationTest {
    final Env env = new Env();
    final TagConfig cfg = TagConfig.empty();

    @Test
    void sameObjectBeforeAndAfterReadiness() {
        AtomicReference<Map<String, List<String>>> loaded = new AtomicReference<>();
        GenerationRegistry<String> reg = new GenerationRegistry<>(2, env);
        Generation<String> g = reg.begin(cfg, loaded::get);
        int recipeGen = reg.genForNew();
        assertNull(reg.resolve(recipeGen, "forge:x"), "PENDING before the tags of this load exist");
        assertEquals(0, g.cachedCount(), "PENDING is never cached");
        assertTrue(g.decisions.isEmpty(), "PENDING never decides (no \"null\" written)");
        assertEquals(1, g.pending.get());
        loaded.set(Map.of("forge:x", List.of("thermal:x")));
        // tags() is latched only when non-null
        assertEquals("thermal:x", reg.resolve(recipeGen, "forge:x").item());
        assertEquals("thermal:x", g.decisions.get("forge:x").value());
    }

    @Test
    void aToBAndOldRecipesKeepTheirGeneration() {
        GenerationRegistry<String> reg = new GenerationRegistry<>(2, env);
        reg.begin(cfg, tags(Map.of("forge:x", List.of("thermal:a"), "forge:e", List.of(), "forge:i", List.of("thermal:i"))));
        int a = reg.genForNew();
        assertEquals("thermal:a", reg.resolve(a, "forge:x").item());
        assertEquals(AIR, reg.resolve(a, "forge:e").item());
        assertEquals("thermal:i", reg.resolve(a, "forge:i").item());
        reg.publish();
        reg.begin(cfg, tags(Map.of("forge:x", List.of("thermal:b"), "forge:e", List.of("thermal:e"), "forge:i", List.of(),
                "forge:only-b", List.of("thermal:ob"))));
        int b = reg.genForNew();
        // Netty encoding an old packet during the reload: old object, old answer
        assertEquals("thermal:a", reg.resolve(a, "forge:x").item());
        assertEquals("thermal:b", reg.resolve(b, "forge:x").item());
        assertEquals("thermal:e", reg.resolve(b, "forge:e").item(), "empty → item");
        assertEquals(AIR, reg.resolve(b, "forge:i").item(), "item → empty");
        reg.publish();
        // after B is published A is released but still answers from its cache; a miss goes to B
        assertEquals("thermal:a", reg.resolve(a, "forge:x").item());
        assertEquals(Generation.State.DISCARDED, reg.get(a).state);
        assertEquals("thermal:ob", reg.resolve(a, "forge:only-b").item(), "a discarded generation's miss resolves in the published one");
        assertEquals(1, reg.staleFallbacks.get());
    }

    @Test
    void failedReloadKeepsAAndNeverPublishesTheFailedGeneration() {
        GenerationRegistry<String> reg = new GenerationRegistry<>(2, env);
        Generation<String> a = reg.begin(cfg, tags(Map.of("forge:x", List.of("thermal:a"))));
        reg.resolve(a.id, "forge:x");
        reg.publish();
        Generation<String> failed = reg.begin(cfg, tags(Map.of("forge:x", List.of("thermal:broken"))));
        reg.resolve(failed.id, "forge:x");
        reg.abort();
        assertSame(a, reg.published());
        assertNull(reg.preparing());
        assertEquals(Generation.State.DISCARDED, failed.state);
        Map<String, TagConfig.Decision> d = reg.drainForSave();
        assertEquals("thermal:a", d.get("forge:x").value());
        assertFalse(d.containsValue(TagConfig.Decision.fill("thermal:broken")), "decisions of an unpublished generation are never written");
        // implicit failure: a new begin() over a never-published one
        reg.begin(cfg, tags(Map.of()));
        Generation<String> c = reg.begin(cfg, tags(Map.of()));
        assertEquals(2, reg.discardedUnpublished.get());
        assertSame(c, reg.preparing());
    }

    @Test
    void lateTaskOfOldGenerationCannotOverwriteNewerDecision() {
        GenerationRegistry<String> reg = new GenerationRegistry<>(2, env);
        reg.begin(cfg, tags(Map.of("forge:x", List.of("thermal:a"))));
        int a = reg.genForNew();
        reg.publish();
        reg.begin(cfg, tags(Map.of("forge:x", List.of("thermal:b"))));
        int b = reg.genForNew();
        reg.publish();
        // the old task runs only now (after B is published); A was never asked for forge:x before
        assertEquals("thermal:b", reg.resolve(a, "forge:x").item(), "served by B, not by A's dropped tags");
        Map<String, TagConfig.Decision> d = reg.drainForSave();
        assertEquals("thermal:b", d.get("forge:x").value());
        assertEquals(1, reg.staleFallbacks.get(), "counted as a stale fallback");
        assertTrue(b > a);
    }

    @Test
    void boundedRetention() {
        GenerationRegistry<String> reg = new GenerationRegistry<>(2, env);
        for (int i = 0; i < 10; i++) {
            reg.begin(cfg, tags(new HashMap<>()));
            reg.publish();
        }
        assertTrue(reg.all().size() <= 3, "old generations are dropped: " + reg.all().keySet());
    }
}
