package net.nestworld.compat.ae2.glue;

import java.util.ArrayList;
import java.util.Collection;

/**
 * 0.10.11 BUSY-SKIP: the pattern providers' {@code sendList} ({@code isBusy() == !sendList.isEmpty()}), unchanged
 * {@link ArrayList} behaviour, exposing its structural modification count. Emptiness can only change through a structural
 * modification (add / remove / clear / removeIf / iterator remove / sub-list ops — all increment {@code modCount}), so an
 * equal version on the same list object proves an unchanged {@code isBusy()} answer.
 */
public final class VersionedSendList<E> extends ArrayList<E> {
    public VersionedSendList(Collection<? extends E> c) {
        super(c);
    }

    public int version() {
        return modCount;
    }
}
