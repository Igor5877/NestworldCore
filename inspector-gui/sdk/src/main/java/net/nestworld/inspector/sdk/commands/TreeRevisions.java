package net.nestworld.inspector.sdk.commands;

/**
 * INS-021 revision rule for synced command trees: a NEW revision only when the visible command set changed (new
 * syntax after an op/de-op, a module registering a command, a /reload that changed the set) or a new session began
 * (join / re-login / server change). A tree re-sent with identical content (e.g. /reload with no change, op level
 * changed but the visible set did not) keeps its revision, so subscribers are not woken for nothing. Not thread-safe
 * (one owner, e.g. the client thread). Since SDK 0.2.0.
 */
public final class TreeRevisions {
    private long revision;
    private String fingerprint;
    private boolean newSession = true;

    /** Marks the start of a new session: the next tree always gets a new revision. */
    public void newSession() { newSession = true; }

    /**
     * @return the tree with its revision set, and whether the revision changed (listeners must be told) — a tree whose
     *         content equals the current one returns the current revision and {@code changed = false}
     */
    public Accepted accept(CommandTree tree) {
        String f = tree.fingerprint();
        boolean changed = newSession || !f.equals(fingerprint);
        if (changed) revision++;
        newSession = false;
        fingerprint = f;
        return new Accepted(tree.withRevision(revision), changed);
    }

    public long revision() { return revision; }

    public record Accepted(CommandTree tree, boolean changed) {}
}
