package net.nestworld.inspect;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;

/**
 * INSPECTOR-001 deterministic tests of the server-side logic that does not need a running server: frame codec
 * (golden vector shared with the client mod's tests, caps, malformed input), protocol negotiation, token bucket,
 * history tiers, alert rules, audit sanitising. Standalone:
 * {@code java -cp <core classes>:<libs> net.nestworld.inspect.InspectorTests}; also {@code /nestworld inspector selftest}.
 * Every test that guards against a failure mode has a negative control (the faulty input is shown to be detected).
 */
public final class InspectorTests {
    private InspectorTests() {}

    /** frame("hello", schema 1, {protocol:1}) — the same hex is asserted by the client mod's WireTest. */
    static final String GOLDEN_HELLO = "0100000568656c6c6f000000010a000003000870726f746f636f6c0000000100";

    /** Standalone run only: the vanilla negative control builds a CrashReport (SystemReport may run lshw for seconds),
     *  which must never happen on a running server's MAIN thread. */
    static boolean standalone;

    public static void main(String[] args) {
        standalone = true;
        List<String> out = runAll();
        out.forEach(System.out::println);
        if (!out.get(out.size() - 1).endsWith("PASS")) System.exit(1);
    }

    public static List<String> runAll() {
        List<String> out = new ArrayList<>();
        boolean all = true;
        Object[][] tests = {
                {"wire golden vector + round trip", (Check) InspectorTests::wireGolden},
                {"wire gzip for large body + caps", (Check) InspectorTests::wireLarge},
                {"wire malformed input rejected (fuzz 2000)", (Check) InspectorTests::wireMalformed},
                {"protocol negotiation", (Check) InspectorTests::negotiation},
                {"token bucket", (Check) InspectorTests::bucket},
                {"history tiers", (Check) InspectorTests::history},
                {"alerts lowTps/dimSlow hysteresis", (Check) InspectorTests::alertsTps},
                {"alerts heap growth, events, counters", (Check) InspectorTests::alertsOther},
                {"audit sanitising", (Check) InspectorTests::audit},
        };
        for (Object[] t : tests) {
            String r;
            try {
                r = ((Check) t[1]).run();
            } catch (Throwable e) {
                r = "FAIL exception " + e;
            }
            boolean pass = r.startsWith("PASS");
            all &= pass;
            out.add(r.split(" ", 2)[0] + " " + t[0] + " — " + (r.contains(" ") ? r.split(" ", 2)[1] : ""));
        }
        out.add("INSPECTOR TESTS: " + (all ? "PASS" : "FAIL"));
        return out;
    }

    interface Check { String run() throws Exception; }

    static String wireGolden() throws IOException {
        CompoundTag b = new CompoundTag();
        b.putInt("protocol", 1);
        byte[] f = InspectorWire.encode("hello", 1, b, 1024);
        String hex = HexFormat.of().formatHex(f);
        InspectorWire.Frame d = InspectorWire.decode(f, 4096);
        boolean ok = hex.equals(GOLDEN_HELLO) && d.type().equals("hello") && d.schema() == 1 && d.body().equals(b);
        // unknown fields are carried and ignored: a reader that knows only "protocol" still reads it
        CompoundTag nb = b.copy();
        nb.putString("futureField", "x");
        InspectorWire.Frame d2 = InspectorWire.decode(InspectorWire.encode("hello", 7, nb, 1024), 4096);
        ok &= d2.body().getInt("protocol") == 1 && d2.schema() == 7;
        return (ok ? "PASS " : "FAIL ") + "hex=" + hex;
    }

    static String wireLarge() throws IOException {
        CompoundTag b = new CompoundTag();
        int[] series = new int[20000];
        for (int i = 0; i < series.length; i++) series[i] = i % 97;
        b.put("s", new IntArrayTag(series));
        byte[] f = InspectorWire.encode("data", 1, b, InspectorProtocol.MAX_S2C_BYTES);
        boolean gz = (f[1] & InspectorWire.FLAG_GZIP) != 0;
        boolean back = InspectorWire.decode(f, InspectorProtocol.MAX_S2C_NBT).body().equals(b);
        // negative controls: S2C cap and the reader's NBT accounting limit
        boolean capped = false, limited = false;
        Random rnd = new Random(1);
        CompoundTag big = new CompoundTag();
        int[] noise = new int[300_000];
        for (int i = 0; i < noise.length; i++) noise[i] = rnd.nextInt();
        big.put("n", new IntArrayTag(noise));
        try { InspectorWire.encode("data", 1, big, InspectorProtocol.MAX_S2C_BYTES); } catch (InspectorWire.TooLargeException e) { capped = true; }
        try { InspectorWire.decode(f, 1024); } catch (IOException e) { limited = true; }
        boolean ok = gz && back && capped && limited && f.length < 20000;
        return (ok ? "PASS " : "FAIL ") + "gzip=" + gz + " bytes=" + f.length + " roundTrip=" + back + " s2cCapHit=" + capped
                + " nbtLimitHit=" + limited;
    }

    static String wireMalformed() throws IOException {
        CompoundTag b = new CompoundTag();
        b.putString("q", "mods");
        byte[] good = InspectorWire.encode("get", 1, b, 1024);
        int rejected = 0, accepted = 0;
        Random rnd = new Random(42);
        for (int i = 0; i < 2000; i++) {
            byte[] f = good.clone();
            int mode = i % 4;
            if (mode == 0) f = java.util.Arrays.copyOf(f, rnd.nextInt(f.length));          // truncated
            else if (mode == 1) f[rnd.nextInt(f.length)] ^= (byte) (1 + rnd.nextInt(255)); // bit flip
            else if (mode == 2) { byte[] g = new byte[8 + rnd.nextInt(64)]; rnd.nextBytes(g); f = g; } // garbage
            else f[0] = 2;                                                                    // future frame version
            try {
                InspectorWire.decode(f, InspectorProtocol.MAX_C2S_NBT);
                accepted++;   // a flipped byte inside a string value can still be a valid frame
            } catch (IOException e) {
                rejected++;
            }
        }
        // negative control for the strict reader: vanilla NbtIo.read on the same kind of input builds a CrashReport
        // (ReportedException) instead of an IOException — the reason InspectorNbt exists
        Boolean vanillaReports = null;
        if (standalone) try {
            byte[] body = java.util.Arrays.copyOfRange(good, 2 + 2 + 3 + 4, good.length - 2);   // compound cut short
            net.minecraft.nbt.NbtIo.read(new java.io.DataInputStream(new java.io.ByteArrayInputStream(body)),
                    new net.minecraft.nbt.NbtAccounter(1 << 16));
            vanillaReports = false;
        } catch (IOException e) {
            vanillaReports = false;   // a plain IOException would make the strict reader unnecessary
        } catch (Throwable e) {
            vanillaReports = true;    // CrashReport path: ReportedException on a server; "Game version not set" standalone
        }
        boolean longType = false;
        try { InspectorWire.encode("x".repeat(33), 1, b, 1024); } catch (IOException e) { longType = true; }
        long t0 = System.nanoTime();
        boolean ok = rejected + accepted == 2000 && rejected > 1000 && longType;
        // huge declared lengths must not allocate: int[] of 2^30 in a tiny frame
        byte[] evil = HexFormat.of().parseHex("01000003676574000000010a00000b000178400000000000");
        boolean noAlloc = false;
        try { InspectorWire.decode(evil, InspectorProtocol.MAX_C2S_NBT); } catch (IOException e) { noAlloc = e.getMessage().contains("larger"); }
        ok &= noAlloc;
        return (ok ? "PASS " : "FAIL ") + "rejected=" + rejected + " acceptedValidLooking=" + accepted
                + " (no other exception type escaped) longTypeRejected=" + longType + " hugeArrayRefused=" + noAlloc
                + " negativeControl(vanilla NbtIo goes through CrashReport, not IOException)=" + (vanillaReports == null ? "skipped in-server" : vanillaReports);
    }

    static String negotiation() {
        boolean ok = InspectorServer.negotiate(1, 1, 1, 1) == 1
                && InspectorServer.negotiate(1, 3, 1, 1) == 1      // newer client, older server
                && InspectorServer.negotiate(1, 1, 1, 2) == 1      // older client, newer server
                && InspectorServer.negotiate(2, 3, 1, 1) == 0      // client too new
                && InspectorServer.negotiate(1, 1, 2, 3) == 0      // server dropped protocol 1
                && InspectorServer.negotiate(99, 99, 1, 1) == 0;
        return (ok ? "PASS " : "FAIL ") + "ranges overlap -> highest common; disjoint -> incompatible";
    }

    static String bucket() {
        InspectorServer.TokenBucket b = new InspectorServer.TokenBucket(InspectorProtocol.REQ_BURST, InspectorProtocol.REQ_PER_SECOND, 0);
        int taken = 0;
        for (int i = 0; i < 100; i++) if (b.tryTake(0)) taken++;
        boolean refill = !b.tryTake(50) && b.tryTake(100) && !b.tryTake(100);
        int perSecond = 0;
        for (int ms = 1000; ms <= 11_000; ms += 10) if (b.tryTake(ms)) perSecond++;
        boolean ok = taken == InspectorProtocol.REQ_BURST && refill && perSecond >= 100 && perSecond <= 100 + InspectorProtocol.REQ_BURST;
        return (ok ? "PASS " : "FAIL ") + "burst=" + taken + " refillAt100ms=" + refill + " in10s=" + perSecond;
    }

    static String history() {
        InspectorHistory h = new InspectorHistory();
        long t0 = 1_800_000_000L;   // multiple of 60
        for (int s = 0; s < 700; s++) {
            float[] v = new float[InspectorHistory.SERIES];
            v[InspectorHistory.TPS] = 20;
            v[InspectorHistory.MSPT] = s % 10;              // mean per 10 s = 4.5
            v[InspectorHistory.MSPT_MAX] = s % 10 == 3 ? 80 : 10;
            v[InspectorHistory.GC_PAUSE_MS] = 1;            // sum per 10 s = 10
            v[InspectorHistory.SERIAL_MS] = Float.NaN;      // KPI off: stays NaN
            v[InspectorHistory.HEAP_AFTER_GC_MB] = s;       // last of period
            v[InspectorHistory.PLAYERS] = s % 10 == 0 ? 5 : 1;
            h.add(t0 + s, v);
        }
        float[] m1 = h.series(1, InspectorHistory.MSPT);
        boolean ok = h.size(0) == 600 && h.size(1) == 69 && h.size(2) == 11
                && Math.abs(m1[0] - 4.5f) < 1e-4 && h.series(1, InspectorHistory.MSPT_MAX)[5] == 80
                && h.series(1, InspectorHistory.GC_PAUSE_MS)[3] == 10 && Float.isNaN(h.series(1, InspectorHistory.SERIAL_MS)[0])
                && h.series(1, InspectorHistory.HEAP_AFTER_GC_MB)[0] == 9 && h.series(1, InspectorHistory.PLAYERS)[2] == 5
                && h.series(2, InspectorHistory.GC_PAUSE_MS)[0] == 60 && h.series(0, InspectorHistory.MSPT)[599] == 9
                && h.newestEpoch(0) == t0 + 699;
        CompoundTag n = h.toNbt(0, 100);
        int[] tps = n.getCompound("s").getIntArray("tps");
        int[] ser = n.getCompound("s").getIntArray("serialMs");
        ok &= tps.length == 100 && tps[0] == 2000 && ser[0] == Integer.MIN_VALUE && n.getInt("step") == 1;
        return (ok ? "PASS " : "FAIL ") + "sizes=" + h.size(0) + "/" + h.size(1) + "/" + h.size(2) + " mean/max/sum/last/NaN ok";
    }

    static String alertsTps() {
        InspectorAlerts.Engine e = new InspectorAlerts.Engine(0, new java.util.HashMap<>(), new java.util.concurrent.ConcurrentLinkedQueue<>());
        int raisedAt = -1, clearedAt = -1;
        for (int s = 0; s < 200; s++) {
            InspectorAlerts.Inputs in = new InspectorAlerts.Inputs();
            in.nowMs = s * 1000L;
            in.tps = s < 100 ? 12f : 20f;
            in.dimMs.put("minecraft:overworld", s < 100 ? 70f : 20f);
            List<InspectorAlerts.Alert> r = e.evaluate(in);
            for (InspectorAlerts.Alert a : r) if (a.id().equals("lowTps") && raisedAt < 0) raisedAt = s;
            if (raisedAt >= 0 && clearedAt < 0 && e.active().stream().noneMatch(a -> a.id().equals("lowTps"))) clearedAt = s;
        }
        // negative control: 59 bad seconds then good never raises
        InspectorAlerts.Engine e2 = new InspectorAlerts.Engine(0, new java.util.HashMap<>(), new java.util.concurrent.ConcurrentLinkedQueue<>());
        boolean neverRaised = true;
        for (int s = 0; s < 120; s++) {
            InspectorAlerts.Inputs in = new InspectorAlerts.Inputs();
            in.nowMs = s * 1000L;
            in.tps = (s % 60) < 59 ? 12f : 20f;
            if (!e2.evaluate(in).isEmpty()) neverRaised = false;
        }
        boolean dimRaised = new InspectorAlerts.Engine(0, new java.util.HashMap<>(), new java.util.concurrent.ConcurrentLinkedQueue<>()).active().isEmpty();
        InspectorAlerts.Engine e3 = new InspectorAlerts.Engine(0, new java.util.HashMap<>(), new java.util.concurrent.ConcurrentLinkedQueue<>());
        int dimAt = -1;
        for (int s = 0; s < 70; s++) {
            InspectorAlerts.Inputs in = new InspectorAlerts.Inputs();
            in.nowMs = s * 1000L;
            in.dimMs.put("jamd:mining", 51f);
            for (InspectorAlerts.Alert a : e3.evaluate(in)) if (a.id().equals("dimSlow:jamd:mining")) dimAt = s;
        }
        boolean ok = raisedAt == InspectorAlerts.RAISE_SECONDS - 1 && clearedAt == 100 + InspectorAlerts.CLEAR_SECONDS - 1
                && neverRaised && dimRaised && dimAt == InspectorAlerts.RAISE_SECONDS - 1;
        return (ok ? "PASS " : "FAIL ") + "lowTps raised at s=" + raisedAt + " cleared at s=" + clearedAt + " 59s-run raised="
                + !neverRaised + " dimSlow at s=" + dimAt;
    }

    static String alertsOther() {
        boolean grow = InspectorAlerts.heapGrowing(new float[] {100, 4000, 4100, 4200, 4300, 4400, 4500}, 8000);
        boolean flat = InspectorAlerts.heapGrowing(new float[] {4000, 4100, 4100, 4300, 4400, 4500}, 8000);   // one block not rising
        boolean small = InspectorAlerts.heapGrowing(new float[] {100, 200, 300, 400, 500, 600}, 8000);        // < 50 % of max
        boolean short_ = InspectorAlerts.heapGrowing(new float[] {4000, 4100, 4200}, 8000);
        java.util.Map<String, Object[]> counters = new java.util.HashMap<>();
        java.util.concurrent.ConcurrentLinkedQueue<InspectorAlerts.Reported> queue = new java.util.concurrent.ConcurrentLinkedQueue<>();
        InspectorAlerts.Engine e = new InspectorAlerts.Engine(0, counters, queue);
        long[] counter = {5};
        InspectorAlerts.watchCounter(counters, "selftest", "self-test counter", () -> counter[0]);
        InspectorAlerts.Inputs in = new InspectorAlerts.Inputs();
        in.nowMs = 1000;
        e.evaluate(in);                        // baseline 5
        counter[0] = 7;
        InspectorAlerts.report(queue, "selftest", "self-test event");
        in.nowMs = 2000;
        in.newestAutoPinMs = 1500;
        in.newestAutoPinKey = "mod:testmod";
        List<InspectorAlerts.Alert> r = e.evaluate(in);
        boolean counterRaised = r.stream().anyMatch(a -> a.id().equals("counter:selftest") && a.args().get(1).equals("2"));
        boolean eventRaised = r.stream().anyMatch(a -> a.id().equals("event:selftest"));
        boolean autoPin = r.stream().anyMatch(a -> a.id().equals("autoPin:mod:testmod"));
        in.nowMs = 2000 + InspectorAlerts.EVENT_TTL_MS + 1;
        in.newestAutoPinMs = 1500;
        boolean noRepeat = e.evaluate(in).isEmpty();
        boolean expired = e.active().isEmpty();
        boolean ok = grow && !flat && !small && !short_ && counterRaised && eventRaised && autoPin && noRepeat && expired;
        return (ok ? "PASS " : "FAIL ") + "grow=" + grow + " flat=" + flat + " small=" + small + " short=" + short_
                + " counter=" + counterRaised + " event=" + eventRaised + " autoPin=" + autoPin + " noRepeat=" + noRepeat
                + " expired=" + expired;
    }

    static String audit() {
        String c = InspectorAudit.clean("a b\nc=d");
        boolean ok = c.equals("a_b_c_d") && InspectorAudit.clean(null).equals("-") && InspectorAudit.clean("x".repeat(500)).length() == 120;
        CompoundTag t = InspectorAlerts.toNbt(List.of(new InspectorAlerts.Alert("a", "k", List.of("1"), "t", 1, false)));
        ListTag l = t.getList("alerts", 10);
        ok &= l.size() == 1 && l.getCompound(0).getList("args", 8).get(0).equals(StringTag.valueOf("1"));
        return (ok ? "PASS " : "FAIL ") + "clean=" + c;
    }
}
