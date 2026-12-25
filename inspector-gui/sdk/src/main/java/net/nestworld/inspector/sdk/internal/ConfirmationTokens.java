package net.nestworld.inspector.sdk.internal;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Single-use confirmation tokens bound to (user, action id, parameters), valid for a limited time. Client-side
 * convenience against accidental double execution; the SERVER's own checks (permission per request, requestId
 * replay protection) stay authoritative.
 */
public final class ConfirmationTokens {
    private record Entry(String user, String action, String params, long expires, long binding) {}
    private final java.util.Set<String> used = java.util.Collections.newSetFromMap(new java.util.LinkedHashMap<String, Boolean>(64, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > 1024; }
    });

    private final Map<String, Entry> tokens = new HashMap<>();
    private final SecureRandom rnd = new SecureRandom();
    private final long ttlMillis;

    public ConfirmationTokens(long ttlMillis) { this.ttlMillis = ttlMillis; }

    public synchronized String issue(String user, String action, Map<String, String> params, long now) { return issue(user, action, params, now, 0); }

    /** @param binding e.g. the access revision: a token issued before a permission change is refused as "revoked" */
    public synchronized String issue(String user, String action, Map<String, String> params, long now, long binding) {
        tokens.values().removeIf(e -> e.expires < now);
        byte[] b = new byte[12];
        rnd.nextBytes(b);
        StringBuilder sb = new StringBuilder("c-");
        for (byte x : b) sb.append(String.format("%02x", x));
        tokens.put(sb.toString(), new Entry(user, action, canon(params), now + ttlMillis, binding));
        return sb.toString();
    }

    public long expiry(long now) { return now + ttlMillis; }

    /** True once for a matching, unexpired token; the token is consumed either way when it exists. */
    public synchronized boolean consume(String token, String user, String action, Map<String, String> params, long now) {
        return "ok".equals(check(token, user, action, params, now, 0));
    }

    /**
     * Same rule as the Core's server-side confirmations (protocol v3): consumes the token whatever the outcome.
     *
     * @return ok, missing, unknown, used, expired, mismatch or revoked
     */
    public synchronized String check(String token, String user, String action, Map<String, String> params, long now, long binding) {
        if (token == null || token.isEmpty()) return "missing";
        Entry e = tokens.remove(token);
        if (e == null) return used.contains(token) ? "used" : "unknown";
        used.add(token);
        if (e.expires < now) return "expired";
        if (!e.user.equals(user) || !e.action.equals(action) || !e.params.equals(canon(params))) return "mismatch";
        if (e.binding != binding) return "revoked";
        return "ok";
    }

    private static String canon(Map<String, String> p) { return new TreeMap<>(p).toString(); }
}
