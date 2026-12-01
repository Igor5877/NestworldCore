package net.nestworld.compat.mekanism.foreign;

/** Duck interface (mixed into TileEntityMekanism, TileEntityTransmitter, MultiblockData): the thread that last ticked it. */
public interface ForeignOwner {
    Thread nestworld$ticker();

    void nestworld$ticker(Thread t);
}
