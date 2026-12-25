package net.nestworld.inspector.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MarkerRangeTest {
    @Test void rangeFollowsSelector() {
        for (int r : new int[]{1,2,4,8}) assertEquals(r*16,MarkerRange.blocks(r));
    }
    @Test void denseForegroundDoesNotHideFarEnd() {
        for (int n : new int[]{1,40,128,192,193,4096}) {
            int prev=-1;
            for(int i=0;i<Math.min(n,MarkerRange.MAX_RAYS);i++){
                int index=MarkerRange.sample(i,n);
                assertTrue(index>prev && index<n);
                prev=index;
            }
            assertEquals(n-1,prev);
        }
    }
}
