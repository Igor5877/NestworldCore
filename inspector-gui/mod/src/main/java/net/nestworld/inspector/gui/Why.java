package net.nestworld.inspector.gui;

import net.nestworld.inspector.gui.ui.Say;
import net.nestworld.inspector.sdk.model.Availability;
import net.nestworld.inspector.sdk.model.InspectorError;

/**
 * Why there is no value: what happened and what can be done. The server's own reason is always kept, because the panel
 * must not invent one.
 *
 * @param again whether asking again by hand makes sense
 */
public record Why(String title, String detail, boolean again) {
    public static Why of(Say say, Availability state, InspectorError e) {
        String said = e == null ? "" : e.message();
        switch (state) {
            case LOADING -> { return new Why(say.t("why.loading"), "", false); }
            case DENIED -> {
                String need = e == null ? null : e.detail().get("need");
                String name = need == null ? "" : say.or("perm." + need, need);
                if ("ownership_unknown".equals(said) || e != null && "ownership_unknown".equals(e.detail().get("serverError")))
                    return new Why(say.t("why.ownership"), say.t("why.ownership.more"), false);
                return new Why(name.isEmpty() ? say.t("why.denied") : say.t("why.denied.for", name), say.t("why.denied.more"), false);
            }
            case UNAVAILABLE -> {
                if (warming(e)) return new Why(say.t("why.warming"), say.t("why.warming.more"), false);
                return new Why(say.t("why.unavailable"), said(say, said), false);
            }
            case DISABLED -> { return new Why(say.t("why.disabled"), said(say, said), false); }
            default -> { }
        }
        if (e == null) return new Why(say.t("why.error"), "", true);
        String key = "why.code." + e.code().name();
        String title = say.or(key, say.t("why.error"));
        // the server's words help only where the code does not say it all
        String more = e.retryable() ? say.t("why.repeat") : said(say, said);
        return new Why(title, more, !e.retryable());
    }

    /** The server has begun to count because it was asked; it has numbers in a moment. */
    public static boolean warming(InspectorError e) { return e != null && e.message() != null && e.message().startsWith("warming"); }

    private static String said(Say say, String s) { return s == null || s.isEmpty() ? say.t("why.silent") : net.nestworld.inspector.gui.logic.Said.of(say, s); }

    /** In one line, for a toast. */
    public String line() { return detail.isEmpty() ? title : title + ". " + detail; }
}
