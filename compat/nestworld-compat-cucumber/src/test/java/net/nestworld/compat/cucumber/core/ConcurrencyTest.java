package net.nestworld.compat.cucumber.core;

import static net.nestworld.compat.cucumber.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;

/**
 * §4 row 2: 1/2/8/32 threads × 100 repetitions, deterministic barriers before resolution and before publication,
 * repeated and distinct keys, and a parallel reader that strictly validates every version it can see.
 */
class ConcurrencyTest {
    @TempDir Path dir;

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 8, 32})
    void concurrentResolutionAndPublication(int threads) throws Exception {
        long versionsChecked = 0;
        for (int rep = 0; rep < 100; rep++) {
            Path f = write(dir.resolve("c" + threads + "-" + rep + ".json"), VALID_181);
            TagConfigStore st = new TagConfigStore(f, TagConfigStore.NO_FAULTS, m -> {});
            st.load();
            Env env = new Env();
            Map<String, List<String>> tags = new HashMap<>();
            for (int i = 0; i < threads; i++) tags.put("forge:t/" + i, List.of("mod:item" + i));
            tags.put("forge:shared", List.of("other:a", "thermal:b"));
            GenerationRegistry<String> reg = new GenerationRegistry<>(2, env);
            reg.begin(st.current(), tags(tags));
            CyclicBarrier beforeResolve = new CyclicBarrier(threads), beforePublish = new CyclicBarrier(threads);
            AtomicBoolean stop = new AtomicBoolean();
            AtomicLong invalid = new AtomicLong(), seen = new AtomicLong();
            Thread reader = new Thread(() -> {
                while (!stop.get()) {
                    try {
                        TagConfig.parse(Files.readAllBytes(f));
                        seen.incrementAndGet();
                    } catch (Exception e) {
                        invalid.incrementAndGet();
                    }
                }
            });
            reader.start();
            ExecutorService ex = Executors.newFixedThreadPool(threads);
            List<Future<String>> fs = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int k = i;
                fs.add(ex.submit(() -> {
                    beforeResolve.await();
                    String own = reg.resolve(1, "forge:t/" + k).item();      // distinct key
                    String shared = reg.resolve(1, "forge:shared").item();   // repeated key
                    beforePublish.await();
                    synchronized (reg) {
                        if (reg.preparing() != null) reg.publish();
                    }
                    Map<String, TagConfig.Decision> d = reg.drainForSave();
                    TagConfigStore.SaveResult r = st.save(d);
                    if (r != TagConfigStore.SaveResult.WRITTEN && r != TagConfigStore.SaveResult.UNCHANGED) reg.returnUnsaved(d);
                    return own + "|" + shared;
                }));
            }
            for (int i = 0; i < threads; i++) assertEquals("mod:item" + i + "|other:a", fs.get(i).get());
            ex.shutdown();
            stop.set(true);
            reader.join();
            TagConfig cfg = TagConfig.parse(Files.readAllBytes(f));
            for (int i = 0; i < threads; i++) assertEquals("mod:item" + i, cfg.rawString("forge:t/" + i), "no lost key");
            assertEquals("other:a", cfg.rawString("forge:shared"), "original quirk: an unprioritised FIRST member wins");
            assertEquals(4 + threads + 1, cfg.size());
            assertEquals(0, invalid.get(), "a partial / invalid JSON version was visible");
            assertEquals(1, st.maxWriters.get(), "more than one writer");
            assertEquals(0, reg.pendingCount());
            versionsChecked += seen.get();
        }
        System.out.println("threads=" + threads + " versionsCheckedByReader=" + versionsChecked);
    }
}
