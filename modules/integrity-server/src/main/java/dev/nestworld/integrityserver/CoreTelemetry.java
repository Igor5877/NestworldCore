package dev.nestworld.integrityserver;

import org.slf4j.LoggerFactory;
import net.minecraft.server.MinecraftServer;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class CoreTelemetry {
    private final MinecraftServer server;
    private final Method active, dimensions, regions, id, average, entities;
    private final ModCounters modCounters;
    private boolean enabled = true;

    private CoreTelemetry(MinecraftServer server) throws ReflectiveOperationException {
        this.server = server;
        Class<?> api = Class.forName("net.nestworld.api.NestworldApi");
        Class<?> region = Class.forName("net.nestworld.api.RegionSnapshot");
        active = api.getMethod("isActive");
        dimensions = api.getMethod("dimensionKeys", MinecraftServer.class);
        regions = api.getMethod("regions", MinecraftServer.class, String.class);
        id = region.getMethod("id");
        average = region.getMethod("avgTickMs");
        entities = region.getMethod("entityCount");
        modCounters = ModCounters.detect(api);
    }

    static CoreTelemetry detect(MinecraftServer server) {
        try {
            return new CoreTelemetry(server);
        } catch (ClassNotFoundException absent) {
            return null;
        } catch (ReflectiveOperationException | LinkageError error) {
            LoggerFactory.getLogger("NestWorld Integrity").warn("NestWorld Core telemetry API is incompatible; using Forge tick data", error);
            return null;
        }
    }

    void sample(long tick) {
        if (!enabled) return;
        try {
            if (!(boolean) active.invoke(null)) return;
            int available = 24;
            for (Object item : (List<?>) dimensions.invoke(null, server)) {
                String dimension = (String) item;
                for (Object region : (List<?>) regions.invoke(null, server, dimension)) {
                    double millis = (double) average.invoke(region);
                    if (Double.isFinite(millis) && millis >= 0) {
                        DiagnosticEvents.regionAverage(dimension + "." + id.invoke(region), tick,
                                (long) (millis * 1_000_000), (int) entities.invoke(region));
                    }
                    if (--available == 0) return;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            enabled = false;
            LoggerFactory.getLogger("NestWorld Integrity").warn("NestWorld Core telemetry failed; continuing with Forge tick data", error);
        }
    }

    Map<ModKey, ModCost> modCounters() {
        return modCounters == null ? Map.of() : modCounters.read();
    }

    record ModKey(String mod, String kind) {}
    record ModCost(double ms, long count) {}

    private record ModCounters(Method load, Method id, Method total, Method count) {
        static ModCounters detect(Class<?> api) {
            try {
                Class<?> cost = Class.forName("net.nestworld.api.ModTickCost");
                return new ModCounters(api.getMethod("modLoad", String.class, int.class),
                        cost.getMethod("modId"), cost.getMethod("totalMs"), cost.getMethod("count"));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        Map<ModKey, ModCost> read() {
            var counters = new HashMap<ModKey, ModCost>();
            try {
                for (String kind : List.of("entity", "blockentity")) {
                    for (Object row : (List<?>) load.invoke(null, kind, 1024)) {
                        counters.put(new ModKey((String) id.invoke(row), kind),
                                new ModCost((double) total.invoke(row), (long) count.invoke(row)));
                    }
                }
                return counters;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                LoggerFactory.getLogger("NestWorld Integrity").warn("Could not read NestworldCore mod tick counters", failure);
                return Map.of();
            }
        }
    }
}
