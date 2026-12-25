package net.nestworld.inspector.client;

import net.nestworld.inspector.model.Views;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MachinesTest {
    @Test void noDomainIsNotAlwaysMain() {
        for (byte reason : new byte[]{8,9,10}) {
            var missing = new Views.Be(1,"ae2:drive",Views.NONE,reason,0);
            assertEquals("?",Machines.domain(missing));
            assertFalse(Machines.matches(missing,1,""));
            assertTrue(Machines.matches(missing,3,"drive"));
        }
    }

    @Test void regionZeroAndMainAreDistinct() {
        var main = new Views.Be(1,"ae2:drive",Views.NONE,(byte)4,0);
        var region = new Views.Be(2,"pipez:gas_pipe",0,(byte)0,0);
        assertTrue(Machines.matches(main,1,"ae2"));
        assertTrue(Machines.matches(region,2,"pipe"));
        assertFalse(Machines.matches(region,0,"ae2"));
        assertEquals("R#0",Machines.domain(region));
        assertEquals("MAIN",Machines.domain(main));
    }
}
