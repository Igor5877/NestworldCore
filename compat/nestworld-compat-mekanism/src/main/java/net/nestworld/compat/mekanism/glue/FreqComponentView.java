package net.nestworld.compat.mekanism.glue;

/** Added to TileComponentFrequency by MEK-COST-001 (verify mode only). */
public interface FreqComponentView {
    boolean nestworld$frequenciesEmpty();

    /** needsNotify, needsSave and every tracked entry (type, selected frequency identity, valid, removed) */
    String nestworld$observableState();
}
