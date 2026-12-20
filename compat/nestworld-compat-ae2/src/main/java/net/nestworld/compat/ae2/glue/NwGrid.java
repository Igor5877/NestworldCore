package net.nestworld.compat.ae2.glue;

import java.util.concurrent.locks.ReentrantLock;

/** Duck interface added to {@code appeng.me.Grid}: the phase/topology gate P(G) and its staging. */
public interface NwGrid {
    ReentrantLock nw$p();

    /** 0.10.10: topology generation, incremented on every node add / remove (MAIN or topology-gated thread). */
    long nw$topoGen();

    /** > 0 while main runs a Grid.on*Tick phase of this grid (main writes only). */
    int nw$phaseDepth();

    void nw$phaseDepth(int depth);

    GridStaging nw$staging();

    /** AE2-NETDIAG-001 (observation only): name of the thread that last started an outer phase of this grid, and when (ms). */
    String nw$lastPhaseThread();

    long nw$lastPhaseMillis();

    void nw$lastPhase(String thread, long millis);

    /** AE2's level-end service providers of this grid, in call order (APPFLUX-COALESCE quiet check). */
    Object[] nw$levelEndServices();

    /** AE2's level-start service providers of this grid (APPFLUX-COALESCE quiet check of held START phases). */
    Object[] nw$levelStartServices();

    /** TERMINAL-SNAPSHOT: the listing published by the worker at the end of the grid's tick (null: none). */
    Object nw$listSnapshot();

    void nw$listSnapshot(Object snapshot);

    /** TERMINAL-SNAPSHOT: server tick of the last open-terminal listing of this grid (demand for a snapshot). */
    int nw$listDemandTick();

    void nw$listDemandTick(int tick);
}
