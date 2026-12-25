package net.nestworld.inspector.examples;

import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.model.*;

/**
 * Small compiled examples for the main functions (run: {@code ./gradlew :examples:run --args=snippets}).
 * Every call returns a CompletableFuture completed on the client thread; join() here only because this is a console.
 */
public final class Snippets {
    private Snippets() {}

    public static void main(String[] args) {
        try (Inspector in = Inspector.create(new DemoProvider(), Runnable::run)) {
            actionWithConfirmation(in);
            settingsDryRunThenApply(in);
            articleWithImage(in);
            commandSearchAndForm(in);
            errorsAreValues(in);
        }
    }

    /** Preview → show risk/effects → user confirms → execute with the preview's token. */
    static void actionWithConfirmation(Inspector in) {
        Map<String, String> p = Map.of("namespace", "ae2", "op", "add");
        ActionPreview pv = in.actions().preview("core.pin.mod.session", p).join().value();
        System.out.println("[snippet] preview risk=" + pv.risk() + " allowed=" + pv.allowed() + " effects=" + pv.effects());
        if (pv.allowed()) {
            Result<ActionResult> r = in.actions().execute("core.pin.mod.session", p, Confirmation.of(pv)).join();
            System.out.println("[snippet] executed: " + r.value().outcome() + " " + r.value().reason());
        }
    }

    /** Validate (dry run) first, then apply with the revision the user saw. */
    static void settingsDryRunThenApply(Inspector in) {
        SettingsSnapshot s = in.settings().list(null).join().value();
        List<SettingChange> ch = List.of(new SettingChange("autoPinThreshold", "15", s.get("autoPinThreshold").revision()));
        SettingsResult v = in.settings().validate("session", s.revision(), ch).join().value();
        System.out.println("[snippet] validate ok=" + v.ok() + " would be " + v.items().get(0).effective());
        SettingsResult a = in.settings().apply("session", s.revision(), ch).join().value();
        System.out.println("[snippet] apply ok=" + a.ok() + " revision " + s.revision() + " -> " + a.revision());
    }

    /** Article blocks; images are fetched on demand and arrive validated. */
    static void articleWithImage(Inspector in) {
        Article a = in.knowledge().getArticle("demo.tps-drop", "uk_ua").join().value();
        for (Article.Block b : a.blocks()) {
            if (b instanceof Article.Image img) {
                byte[] png = in.knowledge().getImage(img.ref()).join().value();
                System.out.println("[snippet] image " + img.ref().id() + " " + png.length + " bytes " + img.ref().width() + "x" + img.ref().height());
            } else {
                System.out.println("[snippet] block " + b.getClass().getSimpleName());
            }
        }
    }

    /** Catalog search (uk_ua/en_us + synonyms) and the form for one path. */
    static void commandSearchAndForm(Inspector in) {
        for (CommandEntry e : in.commands().search("лаг", "uk_ua", 5).join().value()) {
            System.out.println("[snippet] command " + e.syntax() + " risk=" + e.risk() + " documented=" + (e.doc() != null));
        }
        var f = in.commands().describeForm(List.of("give", "<targets>", "<item>")).join().value();
        System.out.println("[snippet] form fields " + f.nextFields());
    }

    /** Errors are values: check availability, then error code — never exceptions in the GUI path. */
    static void errorsAreValues(Inspector in) {
        Result<RegionDetails> r = in.regions().getDetails(new RegionId("minecraft:overworld", 999)).join();
        System.out.println("[snippet] missing region → " + r.availability() + " " + r.error().code());
    }
}
