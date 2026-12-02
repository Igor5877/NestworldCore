package net.nestworld.compat.mekanism.foreign;

/** Duck interface: container owners (tiles, networks, multiblock data, transmitters) carry the leaf lock of their containers. */
public interface ForeignLeafHolder {
    FineLocks.Leaf nestworld$leaf();
}
