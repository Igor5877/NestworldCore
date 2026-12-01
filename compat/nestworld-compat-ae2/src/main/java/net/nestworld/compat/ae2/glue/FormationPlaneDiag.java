package net.nestworld.compat.ae2.glue;

/** AE2-NETDIAG-001 duck interface on FormationPlanePart: last observed placement outcome (observation only). */
public interface FormationPlaneDiag {
    String nw$diagLastResult();

    String nw$diagLastReason();

    long nw$diagLastResultTick();

    /** Consecutive MODULATE attempts that placed / dropped nothing. */
    int nw$diagNotPlaced();

    /** The item placement strategy's sticky blocked flag, or null when not created yet. */
    Boolean nw$diagBlocked();

    /** PLACE_BLOCK setting: true = place as block, false = drop as item. */
    boolean nw$diagPlaceBlock();
}
