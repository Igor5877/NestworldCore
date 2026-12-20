package net.nestworld.compat.cucumber.core;

import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/** Pure copy of Cucumber 7.0.16's item choice inside a tag (TagMapper.addTagToFile, decompiled lines 154–160). */
public final class TagSelector {
    private TagSelector() {}

    /**
     * Same comparator and the same {@code stream().min(...)} over the tag members in tag order as the original — not a
     * sort, not alphabetical. The comparator is not a total order on purpose; we reproduce it, we do not "fix" it.
     *
     * @param namespace namespace of a member's registry id, or null when the member has no id
     */
    public static <T> T pick(List<T> members, Function<T, String> namespace, List<String> modPriorities, T air) {
        Comparator<T> cmp = (item1, item2) -> {
            String ns1 = namespace.apply(item1);
            int index1 = ns1 != null ? modPriorities.indexOf(ns1) : -1;
            String ns2 = namespace.apply(item2);
            int index2 = ns2 != null ? modPriorities.indexOf(ns2) : -1;
            return index1 > index2 ? 1 : (index1 == -1 ? 0 : -1);
        };
        return members.stream().min(cmp).orElse(air);
    }
}
