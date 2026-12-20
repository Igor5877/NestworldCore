package net.nestworld.compat.cucumber.gate;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Plain holder written by the mixin plugin. MUST NOT reference any Minecraft or Cucumber class: the plugin runs before the
 * game classes may be loaded (loading one early breaks other mods' mixins).
 */
public final class GateState {
    private GateState() {}

    /** ACTIVE only when every check passed; INACTIVE otherwise (the mod's own code then runs unchanged). */
    public static volatile String mode = "INACTIVE";
    public static volatile String reason = "mixin plugin not loaded";
    public static volatile boolean active;
    /** mixin simple name -> target class, recorded in postApply (proof that the transformation happened). */
    public static final Map<String, String> APPLIED = new ConcurrentHashMap<>();
    /** mixin simple name -> foreign mixin configs that also target the same class (acceptTargets). */
    public static final Set<String> FOREIGN_TARGETS = ConcurrentHashMap.newKeySet();
    /** intercept name -> "thread @ epochMillis" of its first real call. */
    public static final Map<String, String> FIRST_CALL = new ConcurrentHashMap<>();

    public static void firstCall(String intercept) {
        if (!FIRST_CALL.containsKey(intercept))
            FIRST_CALL.putIfAbsent(intercept, Thread.currentThread().getName() + " @ " + System.currentTimeMillis());
    }
}
