package net.nestworld.inspector;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.nestworld.inspector.model.InspectorModel;
import net.nestworld.inspector.model.InspectorModel.State;
import org.junit.jupiter.api.Test;

class ModelTest {
    final List<Object[]> sent = new ArrayList<>();
    final InspectorModel m = new InspectorModel((type, body) -> sent.add(new Object[] {type, body}));

    CompoundTag welcome(int op, boolean view, boolean write) {
        CompoundTag w = new CompoundTag();
        w.putInt("rid", 1);
        w.putInt("protocol", 1);
        w.putInt("op", op);
        w.putBoolean("canView", view);
        w.putBoolean("canWrite", write);
        w.putString("core", "47.4.700");
        ListTag writes = new ListTag();
        if (write) writes.add(StringTag.valueOf("pinSession"));
        w.put("writes", writes);
        return w;
    }

    List<String> types() {
        List<String> t = new ArrayList<>();
        for (Object[] o : sent) t.add((String) o[0]);
        return t;
    }

    @Test
    void serverWithoutChannelSendsNothing() {
        m.onJoin(false, 0);
        assertEquals(State.NO_SERVER_CHANNEL, m.state());
        m.ensureSubscribed(Set.of("overview"));
        assertFalse(m.request("mods", null));
        assertTrue(sent.isEmpty(), "nothing may be sent to a server without the channel");
    }

    @Test
    void helloCarriesProtocolRange() {
        m.onJoin(true, 0);
        assertEquals(State.WAITING, m.state());
        CompoundTag h = (CompoundTag) sent.get(0)[1];
        assertEquals("hello", sent.get(0)[0]);
        assertEquals(1, h.getInt("protocol"));
        assertEquals(1, h.getInt("minProtocol"));
    }

    @Test
    void nonOpGetsNoPermissionAndRequestsNothing() {
        m.onJoin(true, 0);
        m.onFrame("welcome", 1, welcome(0, false, false), 10);
        assertEquals(State.NO_PERMISSION, m.state());
        sent.clear();
        m.ensureSubscribed(Set.of("overview", "regions"));
        assertTrue(sent.isEmpty());
    }

    @Test
    void op2ViewsButCannotWrite() {
        m.onJoin(true, 0);
        m.onFrame("welcome", 1, welcome(2, true, false), 10);
        assertEquals(State.READY, m.state());
        sent.clear();
        m.ensureSubscribed(Set.of("overview", "regions"));
        assertEquals(List.of("sub", "sub"), types());
        m.ensureSubscribed(Set.of("overview", "regions"));
        assertEquals(2, sent.size(), "no duplicate subscribe");
        m.ensureSubscribed(Set.of());
        assertEquals(List.of("sub", "sub", "unsub", "unsub"), types());
        assertFalse(m.canWrite());
        assertFalse(m.pinSession("botania", true), "write must not be sent without op 4");
    }

    @Test
    void op4WriteSentAndResultRefreshesPins() {
        m.onJoin(true, 0);
        m.onFrame("welcome", 1, welcome(4, true, true), 10);
        assertTrue(m.canWrite());
        sent.clear();
        assertTrue(m.pinSession("botania", true));
        CompoundTag b = (CompoundTag) sent.get(0)[1];
        assertEquals("pinSession", sent.get(0)[0]);
        assertEquals("botania", b.getString("ns"));
        assertEquals("add", b.getString("op"));
        CompoundTag r = new CompoundTag();
        r.putInt("rid", b.getInt("rid"));
        r.putString("action", "pinSession.add");
        r.putString("target", "botania");
        r.putBoolean("ok", true);
        r.putString("reason", "ok");
        r.putString("old", "none");
        r.putString("new", "session");
        m.onFrame("result", 1, r, 20);
        assertTrue(m.lastResultOk());
        assertTrue(m.lastResult().contains("none -> session"));
        assertEquals("get", sent.get(sent.size() - 1)[0], "pins are re-read after a change");
    }

    @Test
    void incompatibleProtocolAndTimeout() {
        m.onJoin(true, 0);
        CompoundTag e = new CompoundTag();
        e.putString("error", "incompatible");
        e.putInt("serverMin", 2);
        e.putInt("serverMax", 3);
        m.onFrame("error", 1, e, 5);
        assertEquals(State.INCOMPATIBLE, m.state());
        assertEquals(3, m.serverMax());
        InspectorModel m2 = new InspectorModel((t, b) -> true);
        m2.onJoin(true, 0);
        m2.tick(9_000);
        assertEquals(State.WAITING, m2.state());
        m2.tick(10_001);
        assertEquals(State.NO_ANSWER, m2.state(), "an older Core without the inspector answer path = no answer");
    }

    @Test
    void lostOpThenRegained() {
        m.onJoin(true, 0);
        m.onFrame("welcome", 1, welcome(2, true, false), 10);
        m.ensureSubscribed(Set.of("overview"));
        CompoundTag e = new CompoundTag();
        e.putInt("rid", -1);
        e.putString("error", "permission");
        e.putInt("need", 2);
        e.putInt("have", 0);
        m.onFrame("error", 1, e, 20);
        assertEquals(State.NO_PERMISSION, m.state());
        assertTrue(m.subscribed().isEmpty());
        CompoundTag w = welcome(2, true, false);
        w.putBoolean("levelChanged", true);
        m.onFrame("welcome", 1, w, 30);
        assertEquals(State.READY, m.state());
        sent.clear();
        m.ensureSubscribed(Set.of("overview"));
        assertEquals(List.of("sub"), types(), "subscriptions are re-sent after regaining op");
    }

    @Test
    void unknownTypesAndFieldsAreIgnored() {
        m.onJoin(true, 0);
        m.onFrame("welcome", 1, welcome(2, true, false), 10);
        CompoundTag x = new CompoundTag();
        x.putString("whatever", "x");
        m.onFrame("futureMessage", 9, x, 11);
        CompoundTag d = new CompoundTag();
        d.putString("what", "overview");
        CompoundTag o = new CompoundTag();
        o.putFloat("tps", 19.5f);
        o.putString("futureField", "y");
        d.put("d", o);
        m.onFrame("data", 3, d, 12);
        assertEquals(State.READY, m.state());
        assertEquals(19.5f, m.overview().tps());
        assertTrue(Float.isNaN(m.overview().mspt()), "missing number = unknown, not 0");
    }

    @Test
    void leaveClearsEverything() {
        m.onJoin(true, 0);
        m.onFrame("welcome", 1, welcome(4, true, true), 10);
        m.onLeave();
        assertEquals(State.DISCONNECTED, m.state());
        assertFalse(m.canWrite());
        assertNull(m.overview());
    }
}
