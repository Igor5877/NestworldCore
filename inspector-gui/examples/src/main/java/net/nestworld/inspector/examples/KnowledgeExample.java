package net.nestworld.inspector.examples;

import java.nio.file.Path;
import java.util.List;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.commands.CommandLibrary;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.knowledge.KnowledgePack;
import net.nestworld.inspector.sdk.model.Article;
import net.nestworld.inspector.sdk.model.Result;

/**
 * INS-014 / INS-021 without a GUI: read an article with its blocks, list categories, load an image, keep a local command
 * history without secrets, and validate a pack folder (what a server admin or mod author would check before shipping).
 * {@code ./gradlew :examples:knowledge} or {@code … --args="validate <pack folder>"}.
 */
public final class KnowledgeExample {
    public static void main(String[] args) throws Exception {
        if (args.length == 2 && args[0].equals("validate")) {
            KnowledgePack.Result r = KnowledgePack.loadDirectory(Path.of(args[1]), KnowledgePack.Policy.THIRD_PARTY);
            System.out.println(r.ok() ? "PACK OK: " + r.pack().summary() : "PACK REJECTED:\n  " + String.join("\n  ", r.errors()));
            System.exit(r.ok() ? 0 : 1);
        }
        try (Inspector in = Inspector.create(new DemoProvider(), Runnable::run)) {
            Result<Article> a = in.knowledge().getArticle("core.tps-mspt", "uk_ua").get();
            System.out.println("[knowledge] " + a.value().title() + " (" + a.value().blocks().size() + " blocks, pack " + a.value().packId() + ")");
            for (Article.Block b : a.value().blocks()) {
                if (b instanceof Article.Text t) System.out.println("  text: " + t.markdown().substring(0, Math.min(60, t.markdown().length())) + "…");
                else if (b instanceof Article.Image i) System.out.println("  image " + i.ref().id() + " " + in.knowledge().getImage(i.ref()).get().value().length + " bytes");
                else if (b instanceof Article.Command c) System.out.println("  command (shown, never run): " + c.syntax());
                else if (b instanceof Article.Comparison c) System.out.println("  normal vs problem: " + c.title());
                else System.out.println("  " + b.getClass().getSimpleName());   // unknown future blocks: render nothing / generic
            }
            in.knowledge().getCategories("en_us").get().value().forEach(c -> System.out.println("[category] " + c.id() + " = " + c.title() + " (" + c.articles() + ")"));
            in.knowledge().search("лаг", "en_us").get().value().forEach(s -> System.out.println("[search лаг] " + s.id()));
        }
        CommandLibrary lib = new CommandLibrary(null);   // GUI: pass a Storage backed by a file in its config folder
        for (String line : List.of("/login hunter2", "/nestworld status", "/tp Someone 0 64 0")) {
            System.out.println("[history] " + line + " -> " + lib.record(line, null, null, System.currentTimeMillis()).line());
        }
        System.out.println("[knowledge] RESULT PASS");
    }
}
