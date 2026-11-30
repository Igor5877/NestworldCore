package dev.nestworld.integrityserver;

import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class TickProfileReport {
    private static final int MAX_TICKS = 20;
    private static final int MAX_FRAMES = 24;
    private static final int MAX_REGION_THREADS = 12;
    private static final int MAX_NODES_PER_THREAD = 100;

    private TickProfileReport() {}

    static void write(Path recording, Path output, Map<String, String> modNames, List<ModDelta> mods) throws IOException {
        var ticks = new ArrayList<Tick>();
        var samples = new ArrayList<Sample>();
        try (var reader = new RecordingFile(recording)) {
            while (reader.hasMoreEvents()) {
                var event = reader.readEvent();
                switch (event.getEventType().getName()) {
                    case ProfileTick.NAME -> ticks.add(new Tick(event.getLong("tick"), event.getStartTime(),
                            event.getEndTime(), event.getThread().getJavaThreadId()));
                    case "jdk.ExecutionSample" -> {
                        var thread = event.<RecordedThread>getValue("sampledThread");
                        if (thread == null || event.getStackTrace() == null) continue;
                        String name = thread.getJavaName();
                        if (name == null) continue;
                        var frames = event.getStackTrace().getFrames().stream()
                                .filter(RecordedFrame::isJavaFrame).limit(MAX_FRAMES)
                                .map(frame -> describe(frame, modNames)).toList();
                        if (!frames.isEmpty()) samples.add(new Sample(event.getStartTime(), thread.getJavaThreadId(), name, frames));
                    }
                    default -> { }
                }
            }
        }

        var html = new StringBuilder("""
                <!doctype html><html lang="uk"><meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Розбір тіків Minecraft</title>
                <style>
                  :root{color-scheme:dark;background:#111923;color:#e6edf3;font:16px/1.55 system-ui}
                  main{max-width:70rem;margin:auto;padding:1.4rem}
                  h1{line-height:1.18} p{max-width:76ch}
                  details{margin:.45rem 0} summary{cursor:pointer;overflow-wrap:anywhere;color:#a6d8ff}
                  summary:focus-visible,a:focus-visible{outline:2px solid #ffcb78;outline-offset:4px}
                  section{border-top:1px solid #3d5061;margin-top:1.1rem;padding-top:.5rem}
                  ul{padding-left:1.2rem} code{overflow-wrap:anywhere;color:#ffda9d}
                  table{width:100%;border-collapse:collapse} th,td{text-align:left;vertical-align:top;padding:.35rem .55rem;border-bottom:1px solid #3d5061}
                  .subtle{color:#b4c4d2} .table{overflow-x:auto}
                </style><main>
                <h1>Розбір тіків Minecraft</h1>
                <p>Тривалість ті́ка виміряно між Forge START і END. Дерева нижче показують стеки JVM,
                зняті приблизно кожні 5 мс. Кількість зразків показує, де потік спостерігався частіше.
                Мілісекунди на окремий метод і кількість його викликів із цих зразків визначити неможливо.</p>
                <p class="subtle">Регіональні потоки наведено за тим самим часовим вікном. Вони можуть працювати паралельно.
                Власник методу визначається за Java-модулем, коли він зіставляється з модом Forge.</p>
                """);
        appendModTimes(html, mods);
        html.append("<h2>Найдовші тіки</h2><p>Виміряно тіків: ").append(ticks.size()).append(". Показано до ")
                .append(MAX_TICKS).append(" найдовших.</p>");
        if (ticks.isEmpty()) html.append("<p>Повних тіків у записі немає.</p>");
        samples.sort(Comparator.comparing(Sample::time));
        var worst = ticks.stream().sorted(Comparator.comparing(Tick::duration).reversed()
                .thenComparingLong(Tick::number)).limit(MAX_TICKS).toList();
        for (int i = 0; i < worst.size(); i++) appendTick(html, worst.get(i), samples, i == 0);
        Files.writeString(output, html.append("</main></html>"));
    }

    private static void appendModTimes(StringBuilder html, List<ModDelta> mods) {
        html.append("<h2>Час по модах за вікно запису</h2>");
        if (mods.isEmpty()) {
            html.append("<p>За це вікно немає даних лічильників NestworldCore.</p>");
            return;
        }
        html.append("<p>Сумарний виміряний час тіків сутностей і блок-сутностей. Час із паралельних потоків додається.</p>")
                .append("<div class=table><table><thead><tr><th>Мод</th><th>Робота</th><th>Час, мс</th><th>Виклики</th></tr></thead><tbody>");
        for (ModDelta mod : mods) {
            html.append("<tr><td>").append(escape(mod.mod())).append("</td><td>")
                    .append(mod.kind().equals("entity") ? "Сутності" : "Блок-сутності").append("</td><td>")
                    .append(String.format(Locale.ROOT, "%.3f", mod.ms())).append("</td><td>").append(mod.count())
                    .append("</td></tr>");
        }
        html.append("</tbody></table></div>");
    }

    private static void appendTick(StringBuilder html, Tick tick, List<Sample> samples, boolean open) {
        html.append("<section><details").append(open ? " open" : "").append("><summary><strong>Тік №")
                .append(tick.number()).append("</strong> · ").append(ms(tick.duration())).append(" мс</summary>");
        var threads = new LinkedHashMap<String, List<Sample>>();
        threads.put("Головний потік", new ArrayList<>());
        for (Sample sample : samples) {
            if (sample.time().isBefore(tick.start())) continue;
            if (!sample.time().isBefore(tick.end())) break;
            if (sample.threadId() == tick.serverThread()) threads.get("Головний потік").add(sample);
            else if (sample.threadName().startsWith("NestWorld-Region")) {
                threads.computeIfAbsent(sample.threadName(), ignored -> new ArrayList<>()).add(sample);
            }
        }
        appendThread(html, tick, "Головний потік", threads.remove("Головний потік"));
        threads.entrySet().stream().sorted(Comparator.<Map.Entry<String, List<Sample>>>comparingInt(
                entry -> entry.getValue().size()).reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(MAX_REGION_THREADS).forEach(entry -> appendThread(html, tick, entry.getKey(), entry.getValue()));
        if (threads.size() > MAX_REGION_THREADS) {
            html.append("<p>Інші регіональні потоки є у файлі JFR.</p>");
        }
        html.append("</details></section>");
    }

    private static void appendThread(StringBuilder html, Tick tick, String thread, List<Sample> samples) {
        html.append("<details open><summary>").append(escape(thread)).append(" · ").append(samples.size())
                .append(" зразків</summary>");
        if (samples.isEmpty()) {
            html.append("<p>У цьому вікні немає зразків JVM для потоку.</p></details>");
            return;
        }
        var owners = new HashMap<String, Integer>();
        Node root = new Node();
        for (Sample sample : samples) {
            owners.merge(sample.frames().get(0).owner(), 1, Integer::sum);
            Node cursor = root;
            for (int i = sample.frames().size() - 1; i >= 0; i--) {
                cursor = cursor.children.computeIfAbsent(sample.frames().get(i), ignored -> new Node());
                cursor.count++;
            }
        }
        html.append("<ul>");
        owners.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey())).limit(10).forEach(owner -> html.append("<li>")
                .append(escape(owner.getKey())).append(" · ").append(owner.getValue()).append(" верхніх кадрів</li>"));
        html.append("</ul><details open><summary>Дерево викликів</summary>");
        appendTree(html, root, new int[]{MAX_NODES_PER_THREAD}, 0);
        html.append("</details><details><summary>Зразки в порядку часу</summary><div class=table>")
                .append("<table><thead><tr><th>Від початку ті́ка, мс</th><th>Метод на вершині стеку</th></tr></thead><tbody>");
        for (Sample sample : samples.stream().limit(100).toList()) {
            Frame leaf = sample.frames().get(0);
            html.append("<tr><td>").append(ms(Duration.between(tick.start(), sample.time())))
                    .append("</td><td><code>").append(escape(leaf.method())).append("</code> · ")
                    .append(escape(leaf.owner())).append("</td></tr>");
        }
        if (samples.size() > 100) html.append("<tr><td colspan=2>Показано перші 100 зразків цього потоку.</td></tr>");
        html.append("</tbody></table></div></details></details>");
    }

    private static void appendTree(StringBuilder html, Node parent, int[] budget, int depth) {
        html.append("<ul>");
        var children = parent.children.entrySet().stream().sorted(Comparator
                .<Map.Entry<Frame, Node>>comparingInt(entry -> entry.getValue().count).reversed()
                .thenComparing(entry -> entry.getKey().method())).toList();
        for (var entry : children) {
            if (budget[0] == 0) {
                html.append("<li>Решта гілок у файлі JFR.</li>");
                break;
            }
            budget[0]--;
            Node child = entry.getValue();
            Frame frame = entry.getKey();
            boolean expandable = !child.children.isEmpty();
            html.append("<li>");
            if (expandable) html.append(depth < 2 ? "<details open><summary>" : "<details><summary>");
            html.append("<code>").append(escape(frame.method())).append("</code> · ")
                    .append(escape(frame.owner())).append(" · ").append(child.count);
            if (expandable) {
                html.append("</summary>");
                appendTree(html, child, budget, depth + 1);
                html.append("</details>");
            }
            html.append("</li>");
        }
        html.append("</ul>");
    }

    private static Frame describe(RecordedFrame frame, Map<String, String> modNames) {
        var method = frame.getMethod();
        var type = method.getType();
        String typeName = type.getName();
        String module = type.hasField("package.module.name") ? type.getString("package.module.name") : null;
        String owner = module == null ? null : modNames.get(module);
        if (owner == null) {
            if (typeName.startsWith("net.minecraft.")) owner = "Minecraft";
            else if (typeName.startsWith("net.nestworld.region.")) owner = "NestworldCore";
            else if (typeName.startsWith("net.minecraftforge.")) owner = "Forge";
            else if (module != null) owner = module;
            else owner = "Мод не визначено";
        }
        return new Frame(typeName + "." + method.getName() + (frame.getLineNumber() > 0 ? ":" + frame.getLineNumber() : ""), owner);
    }

    private static String ms(Duration duration) {
        return String.format(Locale.ROOT, "%.3f", duration.toNanos() / 1_000_000.0);
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private record Tick(long number, Instant start, Instant end, long serverThread) {
        Duration duration() { return Duration.between(start, end); }
    }

    private record Sample(Instant time, long threadId, String threadName, List<Frame> frames) {}
    private record Frame(String method, String owner) {}
    record ModDelta(String mod, String kind, double ms, long count) {}

    private static final class Node {
        private final Map<Frame, Node> children = new HashMap<>();
        private int count;
    }
}
