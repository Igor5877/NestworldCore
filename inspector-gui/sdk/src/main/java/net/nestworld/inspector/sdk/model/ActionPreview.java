package net.nestworld.inspector.sdk.model;

import java.util.List;
import java.util.Map;

/**
 * What an action would do, computed WITHOUT doing it.
 *
 * @param allowed            whether execution would be accepted for this user now (the server re-checks on execute)
 * @param effects            human-readable effects (English; GUI may show them)
 * @param confirmationToken  required by execute when {@code risk.needsConfirmation()}; bound to user, action id and
 *                           parameters; single use; expires at {@code expiresAtMillis}
 */
public record ActionPreview(String actionId, Map<String, String> parameters, RiskClass risk, boolean allowed, String refusal,
                            List<String> effects, String confirmationToken, long expiresAtMillis) {
    public ActionPreview {
        parameters = Map.copyOf(parameters);
        effects = List.copyOf(effects);
    }
}
