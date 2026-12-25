package net.nestworld.inspector;

import net.nestworld.inspector.model.Layout;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DashboardTest {
    @Test void fitsScreenshotAndSmallGuiScales() {
        for (int scale : new int[]{1,2,3,4,5}) {
            int width=1918/scale, height=1180/scale;
            var tabs=Layout.tabs(java.util.List.of("Огляд","Виміри й регіони","Моди","Пам’ять","Піни","Аддони","Чому просіло","Механізми"),
                    width, s -> s.length()*7);
            var area=Layout.content(tabs,width,height,11);
            var d=Layout.dashboard(area);
            assertEquals(4,d.cards().size());
            for (var r:d.cards()) {
                assertTrue(r.right()<=area.right());
                assertTrue(r.bottom()<d.plot().y());
                assertTrue(r.y()>=area.y()+16);
            }
            assertTrue(d.plot().right()<d.side().x());
            assertEquals(area.right(),d.side().right());
            assertEquals(area.bottom(),d.plot().bottom());
            assertTrue(d.plot().h()>=36);
        }
    }
}
