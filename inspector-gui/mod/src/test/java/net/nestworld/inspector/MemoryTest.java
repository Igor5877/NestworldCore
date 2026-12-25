package net.nestworld.inspector;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.nestworld.inspector.model.Fmt;
import net.nestworld.inspector.model.GraphMath;
import net.nestworld.inspector.model.Views;
import org.junit.jupiter.api.Test;

class MemoryTest {
    private final CompoundTag heap = new CompoundTag();

    private Views.Heap read() {
        CompoundTag frame = new CompoundTag();
        frame.put("heap", heap);
        return Views.overview(frame).heap();
    }

    @Test
    void legacyCorePoolSumNeverBecomesHeapEvenWhenSmallerThanUsed() {
        heap.putInt("maxMb",4096);
        heap.putInt("usedMb",1886);
        heap.putInt("afterGcMb",2314);
        assertFalse(read().afterGcHeapOnly());
        assertEquals(2314,read().legacyPoolSumMb());
        assertEquals(-1,read().afterGcMb());
        assertEquals("46.0%",Fmt.pct(read().fraction()));
        heap.putInt("usedMb",2800);
        assertEquals(-1,read().afterGcMb());
    }

    @Test
    void fixedCoreMayHaveNoFirstGcAndZeroIsAValidMeasurement() {
        heap.putBoolean("afterGcHeapOnly",true);
        heap.putLong("afterGcAgeMs",12345L);
        assertTrue(read().afterGcHeapOnly());
        assertEquals(-1,read().afterGcMb());
        assertEquals(-1,read().afterGcAgeMs());
        heap.putInt("afterGcMb",0);
        assertEquals(0,read().afterGcMb());
        assertEquals(12345L,read().afterGcAgeMs());
        assertEquals(-1,read().legacyPoolSumMb());
    }

    @Test
    void fixedSnapshotSeparatesResidentMemoryAndContainer() {
        heap.putBoolean("afterGcHeapOnly",true);
        heap.putInt("afterGcMb",1841);
        heap.putInt("nonHeapUsedMb",476);
        heap.putInt("rssMb",6321);
        heap.putInt("containerUsedMb",6820);
        heap.putInt("containerLimitMb",7168);
        heap.putInt("containerInactiveFileMb",376);
        var h=read();
        assertEquals(1841,h.afterGcMb());
        assertEquals(476,h.nonHeapUsedMb());
        assertEquals(6321,h.rssMb());
        assertEquals(6820,h.containerUsedMb());
        assertEquals(7168,h.containerLimitMb());
        assertEquals(376,h.containerInactiveFileMb());
        assertEquals(6444,h.workingSetEstimateMb());
        assertEquals("6820 / 7168 MiB",Fmt.memory(h.containerUsedMb(),h.containerLimitMb()));
    }

    @Test
    void unavailableAndUnlimitedValuesDoNotProduceFalseZeroes() {
        heap.putLong("containerLimitMb",Long.MAX_VALUE);
        heap.putString("rssMb","?");
        heap.putFloat("maxMb",Float.NaN);
        heap.putInt("containerUsedMb",6500);
        assertTrue(Float.isNaN(read().fraction()));
        assertEquals(-1,read().usedMb());
        assertEquals(-1,read().rssMb());
        assertEquals(-1,read().containerLimitMb());
        assertEquals("6500 MiB",Fmt.memory(6500,read().containerLimitMb()));
        assertEquals(-1,read().workingSetEstimateMb());
        heap.putInt("containerInactiveFileMb",7000);
        assertEquals(-1,read().workingSetEstimateMb());
        assertEquals("—",Fmt.memory(-1,4096));
    }

    @Test
    void translationsKeepTheAlertArgumentsAndDoNotAdviseARestart() throws Exception {
        for (String lang : new String[]{"uk_ua","en_us"}) {
            var path=java.nio.file.Path.of("src/main/resources/assets/nestworld_inspector/lang",lang+".json");
            var text=com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(path)).getAsJsonObject();
            for (var entry : java.util.Map.of("heapGrowth",1,"heapTrend",4,"containerPressure",2,"fullGc",1).entrySet()) {
                String value=text.get("nestworld_inspector.alert."+entry.getKey()).getAsString();
                assertEquals(entry.getValue().intValue(),value.split("%s",-1).length-1);
                assertFalse(value.toLowerCase(java.util.Locale.ROOT).matches(".*(рестарт|restart).*"));
            }
        }
    }

    @Test
    void occupancyColorsNeedARealLimit() {
        assertEquals(0xFF60E3B0,GraphMath.heapColor(1886,4096));
        assertEquals(0xFFFFBB68,GraphMath.heapColor(800,1000));
        assertEquals(0xFFFF6666,GraphMath.heapColor(900,1000));
        assertEquals(0xFFB5B5C0,GraphMath.heapColor(900,-1));
        assertEquals(0xFFB5B5C0,GraphMath.heapColor(Float.NaN,4096));
    }

    @Test
    void onlyOldGrowthIsTreatedAsAnUnconfirmedObservation() {
        CompoundTag frame = new CompoundTag();
        ListTag alerts = new ListTag();
        for (String key : new String[]{"heapGrowth","heapTrend","containerPressure","fullGc"}) {
            CompoundTag alert = new CompoundTag();
            alert.putString("key",key);
            ListTag args = new ListTag();
            args.add(StringTag.valueOf("2297"));
            args.add(StringTag.valueOf("4096"));
            alert.put("args",args);
            alerts.add(alert);
        }
        frame.put("alerts",alerts);
        var parsed=Views.overview(frame).alerts();
        assertEquals(4,parsed.size());
        assertTrue(parsed.get(0).legacyGrowth());
        assertEquals(1,parsed.stream().filter(Views.Alert::legacyGrowth).count());
    }
}
