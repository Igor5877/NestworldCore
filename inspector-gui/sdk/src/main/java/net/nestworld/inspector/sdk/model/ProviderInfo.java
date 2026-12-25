package net.nestworld.inspector.sdk.model;

import java.util.Set;

/**
 * What a provider is.
 *
 * @param kind         DEMO or NETWORK
 * @param demo         true for the DemoProvider — a GUI must show a clear "DEMO" marker
 * @param sdkVersion   SDK version
 * @param serverVersion server Core version when connected ("" otherwise / demo text for demo)
 * @param protocol     negotiated Inspector protocol (0 none)
 * @param capabilities features served now (e.g. settings.apply, near.page)
 */
public record ProviderInfo(Kind kind, boolean demo, String sdkVersion, String serverVersion, int protocol, Set<String> capabilities) {
    public enum Kind { DEMO, NETWORK }

    public ProviderInfo {
        capabilities = Set.copyOf(capabilities);
    }
}
