package net.nestworld.inspector.examples;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.demo.DemoScenario;
import net.nestworld.inspector.sdk.internal.Json;
import net.nestworld.inspector.sdk.world.MapCell;
import net.nestworld.inspector.sdk.world.MapCoordinates;
import net.nestworld.inspector.sdk.world.MapLayer;
import net.nestworld.inspector.sdk.world.MapPage;
import net.nestworld.inspector.sdk.world.MapQuery;
import net.nestworld.inspector.sdk.world.RegionOutline;

/**
 * Writes the INS-024 test set (coordinates incl. negative ones, chunk borders, two dimensions, and demo layer values
 * of a fixed area) to a JSON file a map GUI can overlay and compare against:
 * {@code ./gradlew :examples:mapTestSet} → docs/testdata/map-testset.json.
 */
public final class MapTestSet {
    private MapTestSet() {}

    public static void main(String[] args) throws IOException {
        Path out = Path.of(args.length > 0 ? args[0] : "map-testset.json");
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", 1);
        root.put("note", "Expected conversions (floor division). Demo layer values: DemoProvider seed 42, manual clock 1766400000000, "
                + "scenario REGION_OVERLOADED, profile ADMINISTRATOR. Regenerate with ./gradlew :examples:mapTestSet");
        List<Object> points = new ArrayList<>();
        int[][] pts = {{0, 0}, {15, 15}, {16, 16}, {-1, -1}, {-16, -16}, {-17, -17}, {-1, 0}, {0, -1}, {127, -330}, {128, -330},
                {-1025, 1024}, {29_999_983, -29_999_984}};
        for (String dim : new String[] {"minecraft:overworld", "minecraft:the_nether"}) {
            for (int[] p : pts) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("dimension", dim);
                m.put("blockX", p[0]);
                m.put("blockZ", p[1]);
                m.put("chunkX", MapCoordinates.blockToChunk(p[0]));
                m.put("chunkZ", MapCoordinates.blockToChunk(p[1]));
                for (int z = 0; z <= 3; z++) {
                    m.put("cellX_zoom" + z, MapCoordinates.blockToCell(p[0], z));
                    m.put("cellZ_zoom" + z, MapCoordinates.blockToCell(p[1], z));
                }
                points.add(m);
            }
        }
        root.put("points", points);
        DemoProvider demo = new DemoProvider();
        demo.controls().scenario(DemoScenario.REGION_OVERLOADED);
        try (Inspector in = Inspector.create(demo, Runnable::run)) {
            List<Object> layers = new ArrayList<>();
            for (MapLayer layer : new MapLayer[] {MapLayer.CPU_TIME, MapLayer.MACHINES, MapLayer.ENTITIES}) {
                MapQuery q = new MapQuery("minecraft:overworld", 512, -256, 767, 15, 0, layer, 10, -1, null, 4096);
                MapPage p = in.world().map(q).join().value();
                Map<String, Object> l = new LinkedHashMap<>();
                l.put("layer", layer.name());
                l.put("unit", p.unit());
                l.put("area", List.of(512, -256, 767, 15));
                l.put("revision", p.revision());
                List<Object> cells = new ArrayList<>();
                for (MapCell c : p.cells()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("cx", c.cellX());
                    m.put("cz", c.cellZ());
                    m.put("status", c.status().name());
                    m.put("region", c.regionId());
                    m.put("value", c.value().isKnown() ? (Object) c.value().value() : null);
                    cells.add(m);
                }
                l.put("cells", cells);
                List<Object> regions = new ArrayList<>();
                for (RegionOutline r : p.regions()) regions.add(Map.of("id", r.regionId(), "chunks", List.of(r.minChunkX(), r.minChunkZ(), r.maxChunkX(), r.maxChunkZ()),
                        "msptMs", r.mspt().value(), "unattributedMs", r.unattributedMs().value()));
                l.put("regions", regions);
                layers.add(l);
            }
            root.put("demoLayers", layers);
        }
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.writeString(out, Json.write(root, 1));
        System.out.println("written " + out);
    }
}
