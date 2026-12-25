package net.nestworld.inspector;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.*;
import net.nestworld.inspector.model.*;
import org.junit.jupiter.api.Test;

class InspectorV2Test {
    private final List<CompoundTag> sent = new ArrayList<>();
    private final InspectorModel m = new InspectorModel((type,b)->sent.add(b));
    private void connect(int op) throws Exception {
        m.onFrame("welcome",1,TagParser.parseTag("{protocol:2,op:"+op+",canView:1b,canWrite:1b,capabilities:['settings.list','settings.validate','settings.apply','settings.reset','pinPos'],writes:['settings.apply','settings.reset','pinPos']}"),1);
    }
    @Test void protocolAndPermissionGates() throws Exception {
        assertFalse(m.listSettings());
        connect(2);
        assertTrue(m.listSettings());
        assertFalse(m.may("settings.apply"));
        assertFalse(m.pinPosition("overworld",1,2,3,"ae2:drive",false));
        m.onLeave();
        assertFalse(m.supports("settings.list"));
    }
    @Test void changesCarryRevisionAndScope() throws Exception {
        connect(4);
        assertTrue(m.listSettings());
        var reply=TagParser.parseTag("{what:'settings.list',d:{revision:8L,keys:[{key:'autoPin',rev:4L,modes:['session']}]}}");
        reply.putInt("rid",sent.get(0).getInt("rid"));
        m.onFrame("data",1,reply,3);
        var key=m.settings().getList("keys",10).getCompound(0);
        assertFalse(m.change("apply",key,"true","persistent",8));
        assertFalse(m.change("apply",key,"true","session",7));
        assertTrue(m.change("apply",key,"true","session",8));
        var b=sent.get(1);
        assertEquals(8,b.getLong("expectedRevision"));
        assertEquals(4,b.getList("changes",10).getCompound(0).getLong("rev"));
        assertTrue(m.change("reset",key,"","session",8));
        assertFalse(sent.get(2).getList("changes",10).getCompound(0).contains("value"));
        assertNotEquals(b.getString("requestId"),sent.get(2).getString("requestId"));
    }
    @Test void staleSnapshotAndStoppedClockAreDifferent() throws Exception {
        connect(4);
        var good=TagParser.parseTag("{what:overview,d:{t:12L,tps:20f}}");
        m.onFrame("data",1,good,100);
        m.onFrame("data",1,good,4000);
        assertTrue(m.interrupted(4000));
        assertEquals(0,m.zeroAge(4000));
        for(int i=0;i<=4;i++)m.onFrame("data",1,TagParser.parseTag("{what:overview,d:{t:"+(14+i)+"L,tps:0f}}"),5000+1000*i);
        assertTrue(m.interrupted(9000));
        assertEquals(0,m.overviewAgeMs(9000));
        assertEquals(4000,m.zeroAge(9000));
        m.onFrame("data",1,good,10000);
        assertFalse(m.interrupted(10000));
    }
    @Test void windowFits() {
        for(int w:new int[]{320,400,520,725,960,1920}) {
            var win=Layout.window(w,240);
            assertTrue(win.body().w()>=250);
            assertTrue(win.body().x()>win.rail().right());
            assertTrue(win.body().bottom()<win.status().y());
            assertTrue(win.step()*9<=win.rail().h());
        }
    }
}
