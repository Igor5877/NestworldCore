package net.nestworld.compat.mekanism.glue;

/** Added to TileEntityMekanism by MEK-COST-001: true once its frequency component saw track(..). */
public interface FreqTileFlag {
    boolean nestworld$freqTracked();

    void nestworld$markFreqTracked();
}
