package net.nestworld.inspector.sdk.commands;

import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.model.RiskClass;

/**
 * Documentation of one command (INS-022 metadata schema 1; the same JSON the Core's docs check validates).
 * Third-party metadata uses the same schema; its risk defaults to UNKNOWN and its permission text never lowers what
 * the server enforces.
 *
 * @param id          stable id (e.g. {@code nestworld.status})
 * @param namespace   who documented it (nestworld, or a mod id)
 * @param paths       executable paths it covers, in canonical syntax ({@code nestworld status <dimension> full})
 * @param permission  informational ("op2", "op4", "player")
 * @param since       version introduced
 * @param text        locale (en_us, uk_ua) → texts
 * @param testOnly    exists only on test servers (since SDK 0.2.0)
 * @param gate        what enables a test-only command, in words ("" otherwise) (since SDK 0.2.0)
 * @param secretArguments arguments whose values are never recorded in local history (since SDK 0.2.0)
 * @param actionId    typed action (INS-021 level 3) doing the same as this command, "" when none (since SDK 0.2.0)
 */
public record CommandDoc(String id, String namespace, String category, List<String> paths, RiskClass risk, String permission,
                         String since, List<String> relatedMetrics, List<String> articles, List<String> images,
                         Map<String, Text> text, boolean testOnly, String gate, List<String> secretArguments, String actionId) {
    /** Localised texts. {@code arguments}: argument name → description incl. limits. */
    public record Text(String name, String shortDescription, String longDescription, String whenToUse, Map<String, String> arguments,
                       List<Example> examples, String result, List<String> errors, String sideEffects, String performance,
                       String recovery, String normalValues, String problemValues, List<String> synonyms) {
        public Text {
            arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
            examples = examples == null ? List.of() : List.copyOf(examples);
            errors = errors == null ? List.of() : List.copyOf(errors);
            synonyms = synonyms == null ? List.of() : List.copyOf(synonyms);
        }
    }

    public record Example(String command, String explanation) {}

    /** SDK 0.1.0 constructor (kept for compatibility). */
    public CommandDoc(String id, String namespace, String category, List<String> paths, RiskClass risk, String permission,
                      String since, List<String> relatedMetrics, List<String> articles, List<String> images, Map<String, Text> text) {
        this(id, namespace, category, paths, risk, permission, since, relatedMetrics, articles, images, text, false, "", List.of(), "");
    }

    public CommandDoc {
        gate = gate == null ? "" : gate;
        actionId = actionId == null ? "" : actionId;
        secretArguments = secretArguments == null ? List.of() : List.copyOf(secretArguments);
        paths = List.copyOf(paths);
        relatedMetrics = List.copyOf(relatedMetrics);
        articles = List.copyOf(articles);
        images = List.copyOf(images);
        text = Map.copyOf(text);
    }

    /** Text in the locale, falling back to en_us, then any. */
    public Text text(String locale) {
        Text t = text.get(locale);
        if (t == null) t = text.get("en_us");
        if (t == null && !text.isEmpty()) t = text.values().iterator().next();
        return t;
    }
}
