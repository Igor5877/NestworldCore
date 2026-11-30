package net.nestworld.compat.dimpockets;

/** Plain holder written by the mixin plugin. MUST NOT reference any Minecraft class: the plugin runs before the game
 *  classes may be loaded (loading one early breaks other mods' mixins — MixinTargetAlreadyLoadedException). */
public final class GateState {
    private GateState() {}
    public static volatile String gate = "mixin not applied (mod absent or not the audited build)";
}
