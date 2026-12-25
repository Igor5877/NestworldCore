package net.nestworld.inspector.sdk.model;

/**
 * What {@code machines().getTop} returns.
 *
 * @param groupBy   INDIVIDUAL (per machine), TYPE or MOD
 * @param scope     whose machines (INS-023): SELF/TEAM = own/team only, SERVER = all (needs permission)
 * @param modFilter null = all; else only this namespace
 * @param textFilter null = all; else substring of id/type (case-insensitive)
 * @param sort      COST, COUNT, ID
 */
public record MachineQuery(MachineSummary.Kind groupBy, OwnershipScope scope, String modFilter, String textFilter, Sort sort,
                           SortDirection direction, PageRequest page) {
    public enum Sort { COST, COUNT, ID }

    public static MachineQuery topByCost(MachineSummary.Kind groupBy, int limit) {
        return new MachineQuery(groupBy, OwnershipScope.SERVER, null, null, Sort.COST, SortDirection.DESCENDING, PageRequest.first(limit));
    }

    public MachineQuery withPage(PageRequest p) { return new MachineQuery(groupBy, scope, modFilter, textFilter, sort, direction, p); }

    public MachineQuery withScope(OwnershipScope s) { return new MachineQuery(groupBy, s, modFilter, textFilter, sort, direction, page); }
}
