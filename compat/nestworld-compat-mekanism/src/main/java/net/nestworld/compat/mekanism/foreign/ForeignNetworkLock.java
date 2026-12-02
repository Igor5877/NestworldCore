package net.nestworld.compat.mekanism.foreign;

/** Duck interface (DynamicNetwork): its L1. Stable for the network object's life; networks are merged/split only under S.write. */
public interface ForeignNetworkLock {
    FineLocks.Leaf nestworld$l1();
}
