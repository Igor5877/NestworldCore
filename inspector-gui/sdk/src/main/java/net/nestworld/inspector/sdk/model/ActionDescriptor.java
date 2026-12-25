package net.nestworld.inspector.sdk.model;

import java.util.List;

/**
 * A typed operation the source offers (never an arbitrary command string).
 *
 * @param id          stable id, e.g. {@code core.pin.mod.session}
 * @param category    grouping
 * @param parameters  parameter declarations
 * @param permission  permission the server checks
 * @param available   whether THIS user can run it now
 * @param unavailableReason why not (permission, not_supported, …) when !available
 * @param impact      short English description of the effect (translation key = {@code nestworld.action.<id>})
 */
public record ActionDescriptor(String id, String category, List<Parameter> parameters, Permission permission, RiskClass risk,
                               boolean available, String unavailableReason, String impact) {
    public record Parameter(String name, String type, boolean required, String min, String max, List<String> values, String hint) {
        public Parameter {
            values = List.copyOf(values);
        }
    }

    public ActionDescriptor {
        parameters = List.copyOf(parameters);
    }
}
