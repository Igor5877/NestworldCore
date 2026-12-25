package net.nestworld.inspector.gui.logic;

import java.util.List;
import net.nestworld.inspector.gui.ui.Num;
import net.nestworld.inspector.gui.ui.Say;
import net.nestworld.inspector.sdk.model.Health;
import net.nestworld.inspector.sdk.model.Issue;
import net.nestworld.inspector.sdk.model.Measure;

/** The answer to "is the server all right?" in one sentence, made only from what was measured. */
public record Verdict(Health level, String title, String detail) {
    public static final double BUDGET = 50;
    /** The server speaks every second: after this many milliseconds without a word something is wrong. */
    public static final long SILENT = 5000;

    /**
     * @param silent milliseconds since the last value arrived
     * @param issues active findings, or null when they are not known
     */
    public static Verdict of(Say say, Num num, Measure tps, Measure mspt, long silent, List<Issue> issues) {
        if (silent > SILENT) return new Verdict(Health.CRITICAL, say.t("verdict.silent", num.span(silent / 1000)), say.t("verdict.silent.more"));
        if (!tps.isKnown() && !mspt.isKnown()) return new Verdict(Health.UNKNOWN, say.t("verdict.none"), say.t("verdict.none.more"));
        Issue worst = null;
        int bad = 0;
        if (issues != null) for (Issue i : issues) {
            if (i.level() != Health.WARNING && i.level() != Health.CRITICAL) continue;
            bad++;
            if (worst == null || i.level() == Health.CRITICAL && worst.level() != Health.CRITICAL) worst = i;
        }
        boolean over = mspt.isKnown() && mspt.value() > BUDGET, slow = tps.isKnown() && tps.value() < 18;
        if (over || slow) {
            String detail = over ? say.t("verdict.over.more", num.dec(mspt.value() - BUDGET, 1)) : say.t("verdict.slow.more");
            return new Verdict(Health.CRITICAL, tps.isKnown() ? say.t("verdict.slow", num.dec(tps.value(), 1)) : say.t("verdict.over"), detail);
        }
        String spare = mspt.isKnown() ? say.t("verdict.good.more", num.dec(BUDGET - mspt.value(), 1)) : "";
        if (worst != null && worst.level() == Health.CRITICAL)
            return new Verdict(Health.CRITICAL, Names.issue(say, worst), say.t("verdict.still", num.tps(tps)));
        if (mspt.isKnown() && mspt.value() > 40) return new Verdict(Health.WARNING, say.t("verdict.near"), spare);
        String holds = tps.isKnown() && tps.value() < 19.5 ? say.t("verdict.about", num.dec(tps.value(), 1)) : say.t("verdict.good");
        if (bad > 0) return new Verdict(Health.WARNING, holds, say.n("verdict.issues", bad));
        return new Verdict(Health.NORMAL, holds, spare);
    }
}
