package net.nestworld.inspector.gui;

import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.sdk.model.Permission;

/** The places of the panel, in the order of the rail. A place the user may not see is not offered. */
public enum Tab {
    OVERVIEW(Icon.PULSE, Permission.VIEW_SELF),
    MAP(Icon.MAP, Permission.VIEW_SELF),
    REGIONS(Icon.REGIONS, Permission.VIEW_SERVER),
    MACHINES(Icon.GEAR, Permission.VIEW_SELF),
    TASKS(Icon.TASKS, Permission.VIEW_EXECUTORS),
    HISTORY(Icon.CLOCK, Permission.VIEW_SERVER),
    DIAGNOSTICS(Icon.LENS, Permission.VIEW_SERVER),
    COMMANDS(Icon.PROMPT, null),
    HELP(Icon.BOOK, null),
    SETTINGS(Icon.SLIDERS, Permission.VIEW_SETTINGS);

    public final Icon icon;
    /** Null: works on any server, also without NestWorld (commands and help come from the client). */
    public final Permission need;

    Tab(Icon icon, Permission need) {
        this.icon = icon;
        this.need = need;
    }

    public String key() { return "tab." + name().toLowerCase(java.util.Locale.ROOT); }
}
