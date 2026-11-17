package net.nestworld.compat.ae2.glue;

/** AE2-COST-001-FAST: read-only {@code /nwcompatae2 cost} counters (+ {@code reset} of the counters only). */
public final class CostCommand {
    private CostCommand() { }

    public static String render() {
        return (Boolean.getBoolean("nestworld.compatAe2.mmRecipeSetCache") ? MmRecipeSetCache.summary()+"\n" : "") + (ListMemo.ON ? ListMemo.summary() + "\n" : "") + SophExtractIndex.summary() + "\nnesting: " + CostMixinPlugin.nestingDetail() + "\n" + MachinesMemo.summary() + "\n" + BeLoopService.summary() + "\n" + NetworkStorageThreadCensus.summary();
    }

    public static String reset() {
        SophExtractIndex.reset();
        if (ListMemo.ON) ListMemo.reset();
        MachinesMemo.reset();
        return "cost counters reset";
    }
}
