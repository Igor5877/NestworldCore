package net.nestworld.compat.ae2.glue;

/** LIST-MEMO: a storage leaf whose listed contents change only together with {@link #nw$listVersion()} (bumped AFTER each change). */
public interface ListVersioned {
    long nw$listVersion();
    /** true when a getAvailableStacks call now would only read (no rebuild / lazy load). */
    boolean nw$lmListable();
    /** identity of the backing structure that is listed (null when none). */
    Object nw$lmIdentity();
}
