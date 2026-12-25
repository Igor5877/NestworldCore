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
    void serverWithoutChannelGetsOnlyHelloAndEndsAsNoServerChannel() {
        // the announced-channel flag is only a hint (a proxy backend switch keeps the first backend's list):
        // the hello is still sent, nothing else is, and silence means "no inspector on this server"
        m.onJoin(false, 0);
        assertEquals(State.WAITING, m.state());
        assertEquals(1, sent.size());
        assertEquals("hello", sent.get(0)[0]);
        m.ensureSubscribed(Set.of("overview"));
        assertFalse(m.request("mods", null));
        assertEquals(1, sent.size(), "only the hello may be sent before a welcome");
        m.tick(InspectorModel.HELLO_TIMEOUT_MS + 1);
        assertEquals(State.NO_SERVER_CHANNEL, m.state());
    }

    @Test
    void twoJoinSignalsForOneConnectionSendOneHello() {
        m.onJoin(true, 1000);
        m.onJoin(true, 1100);                  // login event + local player entity
        assertEquals(1, sent.size());
        m.onFrame("welcome", 1, welcome(4, true, true), 1200);
        assertEquals(State.READY, m.state());
        m.onJoin(true, 60_000);                // new local player later (backend switch / respawn): ask again
        assertEquals(State.WAITING, m.state());
        assertEquals(2, sent.size());
    }

    @Test
    void notAnnouncedButServerAnswersBecomesReady() {
        // warm proxy switch: handshake list says "absent", the backend has the inspector and answers
        m.onJoin(false, 0);
        m.onFrame("welcome", 1, welcome(4, true, true), 10);
        assertEquals(State.READY, m.state());
    }

    @Test
    void silenceIsRetriedAFewTimesThenOnlyOnDemand() {
        m.onJoin(true, 0);
        long t = InspectorModel.HELLO_TIMEOUT_MS + 1;
        m.tick(t);
        assertEquals(State.NO_ANSWER, m.state());
        for (int i = 1; i <= InspectorModel.AUTO_RETRIES; i++) {
            t += InspectorModel.AUTO_RETRY_MS + 1;
            m.tick(t);
            assertEquals(State.WAITING, m.state());
            assertEquals(1 + i, sent.size());
            t += InspectorModel.HELLO_TIMEOUT_MS + 1;
            m.tick(t);
            assertEquals(State.NO_ANSWER, m.state());
        }
        t += 10 * InspectorModel.AUTO_RETRY_MS;
        m.tick(t);
        assertEquals(State.NO_ANSWER, m.state(), "no automatic retry after the limit");
        int before = sent.size();
        m.retryHello(t);                       // the player opens the screen
        assertEquals(State.WAITING, m.state());
        assertEquals(before + 1, sent.size());
        m.onFrame("welcome", 1, welcome(2, true, false), t + 5);
        assertEquals(State.READY, m.state());
        m.retryHello(t + 10);                  // no second hello while a session exists
        assertEquals(before + 1, sent.size());
    }

    @Test
    void helloCarriesProtocolRange() {
        m.onJoin(true, 0);
        assertEquals(State.WAITING, m.state());
        CompoundTag h = (CompoundTag) sent.get(0)[1];
        assertEquals("hello", sent.get(0)[0]);
        assertEquals(2, h.getInt("protocol"));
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
